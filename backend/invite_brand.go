package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strings"

	"github.com/KabirSinghBhatia/BitChord/backend/config"
)

// inviteTexts is the wording of the web invite page, per JAM_INVITE_LANG.
type inviteTexts struct {
	Lang, Title, Badge, Heading, Opening, CodeLabel, JoinButton string
	NotOpened, NoApp, DownloadLink                              string
	InactiveBadge, NotFound, NotFoundBody, NotFoundHint         string
	DownloadButton, TapHint, NoAppNotice, TryNextNotice         string
}

func inviteTextsFor(lang, app string) inviteTexts {
	if lang == "ko" {
		return inviteTexts{
			Lang:           "ko",
			Title:          app + " 함께 듣기",
			Badge:          "함께 듣기 • %d명 참여 중",
			Heading:        "함께 들어요",
			Opening:        app + "으로 같은 음악을 실시간으로 함께 들어요.",
			CodeLabel:      "방 코드",
			JoinButton:     app + "에서 참여하기",
			NotOpened:      "자동으로 열리지 않으면 위 버튼을 눌러 주세요.",
			NoApp:          app + "이 없으신가요?",
			DownloadLink:   "여기서 받을 수 있어요",
			InactiveBadge:  "끝난 방",
			NotFound:       "방을 찾을 수 없어요",
			NotFoundBody:   "이 방은 끝났거나 이 서버에 없어요.",
			NotFoundHint:   "방장에게 새 초대 링크를 받아 주세요.",
			DownloadButton: app + " 받기",
			TapHint:        app + "이 있으면 참여 버튼을 누를 때 바로 열려요.",
			NoAppNotice:    app + "이 설치되어 있지 않은 것 같아요. 아래 버튼으로 받은 뒤 다시 참여해 주세요.",
			TryNextNotice:  "이전 버전 " + app + "으로 열어요. 자동으로 열리지 않으면 위 버튼을 눌러 주세요.",
		}
	}
	return inviteTexts{
		Lang:           "en",
		Title:          app + " Listen Together",
		Badge:          "Listen Together • %d in party",
		Heading:        "Join the Music Party",
		Opening:        "Listen to the same music in real time with " + app + ".",
		CodeLabel:      "Party Code",
		JoinButton:     "Join Party in " + app,
		NotOpened:      "Didn’t open automatically? Tap the button above.",
		NoApp:          "Don't have " + app + " yet?",
		DownloadLink:   "Download it here",
		InactiveBadge:  "Party Inactive",
		NotFound:       "Party Not Found",
		NotFoundBody:   "This party code has expired or does not exist on this server.",
		NotFoundHint:   "Please ask the host for a new invite link or check your server configuration.",
		DownloadButton: "Get " + app,
		TapHint:        "With " + app + " installed, the join button opens it.",
		NoAppNotice:    app + " doesn't seem to be installed. Get it below, then join again.",
		TryNextNotice:  "Trying previous " + app + ". Tap the button above if it didn’t open.",
	}
}

func currentInviteTexts() inviteTexts {
	return inviteTextsFor(config.InviteLang, config.InviteAppName)
}

// inviteAppPackages returns the deduplicated list of configured Android package
// names in priority order: JAM_APP_PACKAGES first, then JAM_APP_PACKAGE if not
// already present.
func inviteAppPackages() []string {
	seen := make(map[string]struct{}, len(config.InviteAppPackages)+1)
	out := make([]string, 0, len(config.InviteAppPackages)+1)
	add := func(raw string) {
		p := strings.TrimSpace(raw)
		if p == "" {
			return
		}
		if _, dup := seen[p]; dup {
			return
		}
		seen[p] = struct{}{}
		out = append(out, p)
	}
	for _, p := range config.InviteAppPackages {
		add(p)
	}
	add(config.InviteAppPackage)
	return out
}

// inviteIntentURI opens the party in the primary configured app (step 0).
func inviteIntentURI(code, origin string) string {
	return inviteIntentURIForStep(code, origin, 0)
}

// inviteIntentURIForStep opens the party in the step-th configured package.
// When multiple packages are configured (e.g. during a package-id migration),
// each step falls back to ?try=<step+1> so older installs still open, and the
// final step falls back to ?noapp=1 instead of the Play Store.
func inviteIntentURIForStep(code, origin string, step int) string {
	pkgs := inviteAppPackages()
	extra := ""
	if len(pkgs) > 0 {
		if step < 0 || step >= len(pkgs) {
			step = 0
		}
		// Without this package, chain to the next configured package or show the
		// not-installed notice; never redirect to the Play Store automatically.
		var back string
		if step+1 < len(pkgs) {
			back = fmt.Sprintf("%s/invite/%s?try=%d", origin, url.PathEscape(code), step+1)
		} else {
			back = origin + "/invite/" + url.PathEscape(code) + "?noapp=1"
		}
		extra = ";package=" + pkgs[step] + ";S.browser_fallback_url=" + url.QueryEscape(back)
	}
	return fmt.Sprintf("intent://party/%s?server=%s#Intent;scheme=bitchord%s;end",
		url.PathEscape(code), url.QueryEscape(origin), extra)
}

// handleAssetLinks lets Android verify that this host's /invite links belong to
// all configured packages (JAM_APP_PACKAGES / JAM_APP_PACKAGE), so a tap opens
// whichever installed package matches. Fingerprints are public.
func handleAssetLinks(w http.ResponseWriter, r *http.Request) {
	pkgs := inviteAppPackages()
	if len(pkgs) == 0 || len(config.AssetLinksSHA256) == 0 {
		http.NotFound(w, r)
		return
	}
	prints := make([]string, 0, len(config.AssetLinksSHA256))
	for _, p := range config.AssetLinksSHA256 {
		prints = append(prints, strings.ToUpper(p))
	}
	body := make([]map[string]any, 0, len(pkgs))
	for _, pkg := range pkgs {
		body = append(body, map[string]any{
			"relation": []string{"delegate_permission/common.handle_all_urls"},
			"target": map[string]any{
				"namespace":                "android_app",
				"package_name":             pkg,
				"sha256_cert_fingerprints": prints,
			},
		})
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "public, max-age=3600")
	_ = json.NewEncoder(w).Encode(body)
}
