# Griffin — Agent Instructions

## Overview & Tech Stack
- Unofficial Korean fork of BitChord (upstream 1.10.1), shipped as **Griffin** (formerly BitChord KO).
- Kotlin + Jetpack Compose + Kotlin Multiplatform (`:shared`, `:sharedUi`) targeting Android (`:app`, `:tv`, `:wearos`).
- Active development happens on `ko-1.10.1`. `applicationId` is `com.griffin.music` (dev flavor `com.griffin.music.dev`), while Kotlin packages and namespace remain `com.music.bitchord`.

## Project Layout
- `app/`: Android app (`src/main/res/values{,-ko}/strings_ko.xml` for KO copy, `src/brand/res` for Griffin brand overrides).
- `shared/`, `sharedUi/`: Shared KMP data/sources/lyrics core and shared Compose player/browse UI.
- `tools/`: `ko_strings.py`, `ko_brand.py`, `griffin_icon.py`, `griffin_icon_variants.py`.
- `.github/workflows/`: `korean-build.yml` (APK release), `ko-release-notes.yml`, `lyrics-check.yml` (live CI probes; public logs).
- `CHANGELOG.md`: Korean SemVer release notes driving CI version/release text.

## Commands
- **Unit tests (Windows)**: `.\gradlew.bat :app:testDevDebugUnitTest :shared:jvmTest :sharedUi:jvmTest --offline` (POSIX: `./gradlew ... --offline`)
- **KO strings**: `python3 tools/ko_strings.py add new.json` (`[[name, english, korean], ...]`), `python3 tools/ko_strings.py check-upstream <ref>`
- **Branding & icons**: `python3 tools/ko_brand.py`, `tools/griffin_icon.py` (`--raster`), `tools/griffin_icon_variants.py`

## Talking with the Owner & Releases
- Reply in Korean, 해요체. Plans are welcome before larger work.
- **Never push or build without an explicit `"빌드해"`.** Beta build = push `ko-1.10.1` to `beta` (pre-release `v2.X.Y-beta.N`); `main` is stable (code changes on `main` trigger a stable build `v2.X.Y`, while `**.md`-only pushes skip the app build). Report results and ask after a build finishes.
- **Versions & notes**: SemVer since `2.0.0`, read from the newest `CHANGELOG.md` heading (`## v2.X.Y[-beta.N] · date`; `### ` sections become in-app update-window pages). Workflow fails fast if the heading mismatches the branch or is already released.
- Unreleased headings fold into the next release via `.github/scripts/ko_release_notes.py`; stable entries sum up prior betas. Run number stays build number (`versionCode = upstreamCode * 1000 + run`, shown as `"빌드 N"`). Pre-2.0.0 tags: `v1.10.1-ko.<run>[-beta]`. Releases carry `Griffin-<ver>-arm64.apk`.

## Conventions & Pitfalls
- **Strings**: Put KO strings in `app/src/main/res/values{,-ko}/strings_ko.xml`, never upstream `strings.xml`. Maintain 1:1 EN/KO parity with zero collisions (`KoStringsTest`). Korean copy must use 해요체 (`KoreanToneTest` fails on `~합니다`/`~습니다`/`~습니까`/`~하십시오`).
- **Branding & art**: Brand overrides belong in `app/src/brand/res`; run `python3 tools/ko_brand.py` after upstream merges (`BrandStringsTest` enforces Griffin naming while keeping BitChord for upstream services). Do not hand-edit generated icon assets.
- **`MainActivity.kt` JVM size limit**: `BitChordApp` is at the JVM method-size limit—even inline list helpers (`filter`, `indexOfFirst`) break the build. Extract logic into helper objects. If "Method too large" appears after changing only `:shared`, clear `app/build/kotlin` and `app/build/tmp/kotlin-classes` and recompile.

## Verification, Safety & Workflow
- **Verification**: `:app:testDevDebugUnitTest :shared:jvmTest :sharedUi:jvmTest --offline` must pass with 0 failures (`KoreanToneTest`, `KoStringsTest`, `BrandStringsTest` included).
- **Safety**: Never log or print API keys, secrets, signing keys, or lyrics; keep keys out of exports/backups; put nothing private in CI inputs; never ask for secrets in chat.
- **Efficiency**: Read only needed line ranges, batch commands, and monitor CI with one background command rather than repeated polling.
