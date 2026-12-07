package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"strings"
	"testing"

	"github.com/KabirSinghBhatia/BitChord/backend/config"
)

func withInviteBrand(t *testing.T, name, pkg, download, lang string, prints []string) {
	t.Helper()
	old := []string{config.InviteAppName, config.InviteAppPackage, config.InviteDownloadURL, config.InviteLang}
	oldPkgs := config.InviteAppPackages
	oldPrints := config.AssetLinksSHA256
	config.InviteAppName, config.InviteAppPackage, config.InviteDownloadURL, config.InviteLang = name, pkg, download, lang
	config.InviteAppPackages = nil
	config.AssetLinksSHA256 = prints
	t.Cleanup(func() {
		config.InviteAppName, config.InviteAppPackage, config.InviteDownloadURL, config.InviteLang = old[0], old[1], old[2], old[3]
		config.InviteAppPackages = oldPkgs
		config.AssetLinksSHA256 = oldPrints
	})
}

func withInvitePackages(t *testing.T, pkgs []string) {
	t.Helper()
	oldPkgs := config.InviteAppPackages
	config.InviteAppPackages = pkgs
	t.Cleanup(func() {
		config.InviteAppPackages = oldPkgs
	})
}

func TestInviteLandingBranded(t *testing.T) {
	ts := setupTestServer()
	defer ts.Close()
	withInviteBrand(t, "Griffin", "com.griffin.music", "https://github.com/Daechil/Griffin/releases", "ko", nil)

	p, err := store.Create()
	if err != nil {
		t.Fatalf("Party creation failed: %v", err)
	}
	res, err := http.Get(ts.URL + "/invite/" + p.Code)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(res.Body)
	page := string(body)
	for _, want := range []string{
		`lang="ko"`, "Griffin에서 참여하기", "방 코드",
		"https://github.com/Daechil/Griffin/releases",
		";package=com.griffin.music;",
		"S.browser_fallback_url=" + url.QueryEscape(ts.URL+"/invite/"+p.Code+"?noapp=1"),
		`id="downloadBtn"`, "Griffin 받기",
	} {
		if !strings.Contains(page, want) {
			t.Errorf("invite page lacks %q", want)
		}
	}
	if strings.Contains(page, "BitChord") || strings.Contains(page, "kushagrasinghx") {
		t.Errorf("branded invite page still names upstream")
	}
	// Nothing happens on load: no auto-launch script, no "not installed" notice.
	if strings.Contains(page, "setTimeout(launch") || strings.Contains(page, "설치되어 있지 않은") {
		t.Errorf("branded invite page acts on its own")
	}
	noApp, _ := http.Get(ts.URL + "/invite/" + p.Code + "?noapp=1")
	back, _ := io.ReadAll(noApp.Body)
	if !strings.Contains(string(back), "설치되어 있지 않은") || !strings.Contains(string(back), `id="downloadBtn"`) {
		t.Errorf("fallback page lacks the notice or the download button")
	}

	missing, _ := http.Get(ts.URL + "/invite/ZZZZZZ")
	gone, _ := io.ReadAll(missing.Body)
	if !strings.Contains(string(gone), "방을 찾을 수 없어요") {
		t.Errorf("not-found page is not in Korean")
	}
}

func TestInviteIntentWithoutPackageIsUnchanged(t *testing.T) {
	withInviteBrand(t, "BitChord", "", "https://example.com", "en", nil)
	got := inviteIntentURI("ABC123", "https://party.example.com")
	want := "intent://party/ABC123?server=https%3A%2F%2Fparty.example.com#Intent;scheme=bitchord;end"
	if got != want {
		t.Errorf("got %s, want %s", got, want)
	}
}

func TestAssetLinks(t *testing.T) {
	ts := setupTestServer()
	defer ts.Close()

	withInviteBrand(t, "Griffin", "", "https://example.com", "ko", []string{"aa:bb"})
	if res, _ := http.Get(ts.URL + "/.well-known/assetlinks.json"); res.StatusCode != http.StatusNotFound {
		t.Errorf("assetlinks without a package: got %d, want 404", res.StatusCode)
	}

	withInviteBrand(t, "Griffin", "com.griffin.music", "https://example.com", "ko", []string{"aa:bb"})
	res, err := http.Get(ts.URL + "/.well-known/assetlinks.json")
	if err != nil || res.StatusCode != http.StatusOK {
		t.Fatalf("assetlinks: %v %v", err, res)
	}
	var got []struct {
		Relation []string `json:"relation"`
		Target   struct {
			Namespace   string   `json:"namespace"`
			PackageName string   `json:"package_name"`
			Prints      []string `json:"sha256_cert_fingerprints"`
		} `json:"target"`
	}
	if err := json.NewDecoder(res.Body).Decode(&got); err != nil || len(got) != 1 {
		t.Fatalf("decode: %v %v", err, got)
	}
	if got[0].Target.PackageName != "com.griffin.music" || got[0].Target.Prints[0] != "AA:BB" ||
		got[0].Relation[0] != "delegate_permission/common.handle_all_urls" {
		t.Errorf("unexpected assetlinks: %+v", got[0])
	}
}


func TestAssetLinksMultiPackage(t *testing.T) {
	ts := setupTestServer()
	defer ts.Close()

	withInviteBrand(t, "Griffin", "com.music.bitchord.ko", "https://example.com", "ko", []string{"aa:bb"})
	withInvitePackages(t, []string{"com.griffin.music", "com.music.bitchord.ko"})

	res, err := http.Get(ts.URL + "/.well-known/assetlinks.json")
	if err != nil || res.StatusCode != http.StatusOK {
		t.Fatalf("assetlinks: %v %v", err, res)
	}
	var got []struct {
		Relation []string `json:"relation"`
		Target   struct {
			Namespace   string   `json:"namespace"`
			PackageName string   `json:"package_name"`
			Prints      []string `json:"sha256_cert_fingerprints"`
		} `json:"target"`
	}
	if err := json.NewDecoder(res.Body).Decode(&got); err != nil {
		t.Fatalf("decode: %v", err)
	}
	if len(got) != 2 {
		t.Fatalf("want 2 statements (deduped), got %d: %+v", len(got), got)
	}
	if got[0].Target.PackageName != "com.griffin.music" || got[1].Target.PackageName != "com.music.bitchord.ko" {
		t.Errorf("unexpected package order: %+v", got)
	}
	if got[0].Target.Prints[0] != "AA:BB" || got[1].Target.Prints[0] != "AA:BB" {
		t.Errorf("unexpected fingerprints: %+v", got)
	}
}

func TestInviteLandingMultiPackageFallback(t *testing.T) {
	ts := setupTestServer()
	defer ts.Close()

	withInviteBrand(t, "Griffin", "", "https://github.com/Daechil/Griffin/releases", "ko", nil)
	withInvitePackages(t, []string{"com.griffin.music", "com.music.bitchord.ko"})

	p, err := store.Create()
	if err != nil {
		t.Fatalf("Party creation failed: %v", err)
	}

	// Step 0: primary package, fallback to ?try=1, no auto-launch script.
	res0, err := http.Get(ts.URL + "/invite/" + p.Code)
	if err != nil {
		t.Fatal(err)
	}
	b0, _ := io.ReadAll(res0.Body)
	p0 := string(b0)
	for _, want := range []string{
		";package=com.griffin.music;",
		"S.browser_fallback_url=" + url.QueryEscape(ts.URL+"/invite/"+p.Code+"?try=1"),
	} {
		if !strings.Contains(p0, want) {
			t.Errorf("step 0 lacks %q", want)
		}
	}
	if strings.Contains(p0, "window.location.replace") || strings.Contains(p0, "이전 버전") {
		t.Errorf("step 0 should wait for tap without auto-launch")
	}

	// Step 1 (?try=1): legacy package, fallback to ?noapp=1, auto-launches once.
	res1, err := http.Get(ts.URL + "/invite/" + p.Code + "?try=1")
	if err != nil {
		t.Fatal(err)
	}
	b1, _ := io.ReadAll(res1.Body)
	p1 := string(b1)
	for _, want := range []string{
		";package=com.music.bitchord.ko;",
		"S.browser_fallback_url=" + url.QueryEscape(ts.URL+"/invite/"+p.Code+"?noapp=1"),
		"이전 버전 Griffin으로 열어요",
		"window.location.replace",
	} {
		if !strings.Contains(p1, want) {
			t.Errorf("step 1 lacks %q", want)
		}
	}

	// Out-of-range ?try=99 clamps safely to step 0 without auto-launch.
	resBad, _ := http.Get(ts.URL + "/invite/" + p.Code + "?try=99")
	bBad, _ := io.ReadAll(resBad.Body)
	if !strings.Contains(string(bBad), ";package=com.griffin.music;") || strings.Contains(string(bBad), "window.location.replace") {
		t.Errorf("invalid try index did not clamp to step 0")
	}

	// Final fallback (?noapp=1): shows not-installed notice, no auto-launch.
	resNoApp, _ := http.Get(ts.URL + "/invite/" + p.Code + "?noapp=1")
	bNoApp, _ := io.ReadAll(resNoApp.Body)
	if !strings.Contains(string(bNoApp), "설치되어 있지 않은") || strings.Contains(string(bNoApp), "window.location.replace") {
		t.Errorf("noapp page invalid")
	}
}


func TestPrivacyPolicy(t *testing.T) {
	ts := setupTestServer()
	defer ts.Close()
	res, err := http.Get(ts.URL + "/privacy")
	if err != nil || res.StatusCode != http.StatusOK {
		t.Fatalf("GET /privacy: %v %v", err, res)
	}
	body, _ := io.ReadAll(res.Body)
	if !strings.Contains(string(body), "drive.appdata") {
		t.Errorf("privacy page missing drive.appdata explanation")
	}
}
