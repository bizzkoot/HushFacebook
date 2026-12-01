# AGENTS.md — Fork Maintenance & Custom Features Guide

## 1. Repository & Git Remote Rules (CRITICAL)

- **`origin`** (`https://github.com/SysAdminDoc/Hushfacebook.git`) is the **upstream repository (read-only)**.
  - **NEVER** push to `origin` or open PRs/issues on `SysAdminDoc/Hushfacebook` unless explicitly instructed by the user.
- **`fork`** (`https://github.com/bizzkoot/HushFacebook.git`) is **our fork**.
  - All commits, pushes (`git push fork main`), tags, and GitHub Releases (`gh release ... -R bizzkoot/HushFacebook`) must target `fork` (`bizzkoot/HushFacebook`).
- **Syncing with upstream**:
  - Fetch upstream with `git fetch origin`, merge `origin/main` into `main` (preserving custom fork changes and fork-specific URLs in `patches-bundle.json` and `README.md`), re-verify builds/tests, then push to `fork main` and update the GitHub Release if needed.

---

## 2. Build, Test & Release Workflow

### Gradle Prerequisites (macOS / Local)
- `app.morphe:morphe-patcher` requires GitHub Packages authentication (`gpr.user` / `gpr.key` in `~/.gradle/gradle.properties`, or `GITHUB_ACTOR` / `GITHUB_TOKEN` env vars).
- The `app.morphe.patches` 2.1.0 settings plugin does `providers.gradleProperty("gpr.user").orElse(System.getenv("GITHUB_ACTOR"))`, and `orElse(null)` throws `Cannot set a fallback for a provider using a null value` before configuration starts. Both env vars must therefore be **set** (any value), even when the credentials come from `~/.gradle/gradle.properties`:
  ```zsh
  GITHUB_ACTOR=local GITHUB_TOKEN=local ./gradlew ... --dependency-verification=lenient
  ```
- On macOS, pass `--dependency-verification=lenient` so `aapt2-*-osx.jar` passes Gradle's dependency verification.
- Extension unit tests (`:extensions:facebook:testDebugUnitTest`) need **Java 21**: Robolectric builds an Android SDK 37 sandbox and throws `Failed to create a Robolectric sandbox: Android SDK 37 requires Java 21` on Java 17. Patch tests (`:patches:test`) run fine on 17.

### Common Commands
- **Compile & run patch tests**:
  ```zsh
  ./gradlew :patches:compileKotlin :patches:test --dependency-verification=lenient
  ```
- **Run targeted extension unit tests**:
  ```zsh
  ./gradlew :extensions:facebook:testDebugUnitTest --dependency-verification=lenient \
    --tests "*AskBeforeLike*" --tests "*PostLongPressTest" \
    --tests "*SwitchLabelsTest" --tests "*PatchFamilyTest" --tests "*SettingsBackupTest"
  ```
- **Build the Android Morphe patches bundle** (MUST use `buildAndroid`, NOT `assemble`!):
  ```zsh
  ./gradlew :patches:buildAndroid --dependency-verification=lenient
  ```
  - Output bundle: `patches/build/release/patches-<version>.mpp` (contains `classes.dex` + `extensions/*.mpe`).
  - Do **not** upload `patches/build/libs/patches-<version>.mpp` for Morphe Manager — that is a plain JVM `.jar` without `classes.dex` and Morphe Manager will report 0 patches.
- **Run patch fixture tests against the real vendor APKs** (they skip unless `HUSHFACEBOOK_FIXTURE_DIR` is set):
  ```zsh
  HUSHFACEBOOK_FIXTURE_DIR=/path/to/fixtures \
    ./gradlew :patches:test --dependency-verification=lenient --tests "*AskBeforeLikeFixtureTest*"
  ```
  - The tests pick files with `it.name.contains("-$version-")`, so a bundle has to be named `<name>-<version>-<abi>.apkm` (e.g. `facebook-588.0.0.42.55-arm64-v8a.apkm`). An APKMirror download named `..._588.0.0.42.55-...apkm` matches only after a symlink/copy under that name.

### Fork Release & "Add to Morphe"
- Morphe source link for this fork:
  `https://morphe.software/add-source?github=bizzkoot%2FHushFacebook`
- Keep `download_url` in `patches-bundle.json` and the release/source links in `README.md` pointing to `bizzkoot/HushFacebook`.
- Upload these assets to the matching tag on `bizzkoot/HushFacebook`:
  - `patches/build/release/patches-<version>.mpp`
  - `patches-bundle.json`
  - `patches-list.json`
- Rebuilding the bundle for a version that is already released (a fix without a version bump) keeps the tag and replaces its assets, so Morphe Manager's existing source link serves the new bundle:
  ```zsh
  gh release upload v<version> patches/build/release/patches-<version>.mpp \
    patches-bundle.json patches-list.json -R bizzkoot/HushFacebook --clobber
  ```
  - Bump `version` in `gradle.properties` and the tag instead when the release notes or the patch list change.

---

## 3. Custom Fork Features & Brief History

### Direct Like on Click & Configurable Long-Press Timeout
Implemented across commits `fc688b0d4`, `21c04db04`, `65cea675d`, `181672d7c`, `364a1faf9`, `b4b2b7c42`, `31fdde4da`, and `c96851d56` (targeting Facebook `588.0.0.42.55`), with the reaction-count lookup fixed afterwards (see below).

- **Settings (`Settings.java`)**:
  - `DIRECT_LIKE_ON_CLICK` (`BooleanSetting`, key `hushfacebook_direct_like_on_click`, default `false`): When enabled, tapping the Like button or reaction count likes/unlikes directly without opening confirmation or the reactors sheet.
  - `LIKE_LONG_PRESS_TIMEOUT` (`IntegerSetting`, key `hushfacebook_like_long_press_timeout`, default `3000` ms): Configurable hold duration before opening the reaction tray from the Like button.
- **Count-Text Tap Redirect (`AskBeforeLike.java`, `AskBeforeLikePatch.kt`, `PostLongPress.java`)**:
  - `AskBeforeLikePatch.redirectReactorsClick()` locates the count callback by the reactions marker's class name, `REACTORS_CLICK_MARKER = "FeedbackHeaderViewListener"`: the static `(Ljava/lang/Object;)Ljava/lang/Object;` method holding it (`LX/0W7A;->A0G` on 588, `regs=21, ins=1`). 588 keeps only the marker's class name in the code — the full trace `FeedbackHeaderViewListener.onFeedbackReactorsSentenceClickedOverrideVC` is in no `const-string`, so looking the handler up by it silently found nothing and the patch skipped the injection. The injection puts `invoke-static/range` on `method.parameterRegister(0)` to call `AskBeforeLike.redirectReactorsClick(Object)`. Covered by `AskBeforeLikeFixtureTest`'s `reaction count tap is redirected first`.
  - `AskBeforeLike.redirectReactorsClick(Object)` tries extracting a `View` from the argument via `viewOf(...)` and falls back to `PostLongPress.lastTappedLikeButton()` (needed because `LX/0W7A;->A0G` receives the `LX/0W7A` lambda instance rather than `ClickEvent`), then calls `performClick()` on `footer.get(0)` and returns `true` so `"story_feedback_flyout"` is not opened.
  - `AskBeforeLike.hold()` skips confirmation for post-like kinds (`POST_FOOTER`, `POST_PLUGIN`, `POST_TOUCH`, `POST_CLICK`) when `DIRECT_LIKE_ON_CLICK` is enabled.
  - The redirect's `PostLongPress.lastTappedLikeButton()` fallback reads the tap point that `PostLongPress.touch(...)` records, and that injection belongs to the **`Open comments with a gesture`** patch. A build that leaves that patch out makes the count tap do nothing (the tap goes through to Facebook, so the reactors sheet opens as before).
- **Like Long-Press Handling (`PostLongPress.java`)**:
  - Supports standalone `DIRECT_LIKE_ON_CLICK` activation in `touch()` and `fire()`.
  - Isolates `LIKE_LONG_PRESS_TIMEOUT` via `activeTimeout` only when `isOnLikeButton(...)` (`footer.get(0)`) is true, leaving `ViewConfiguration.getLongPressTimeout()` untouched for all other `PostLongPress` gestures.
  - Bypasses `ON_FOOTER` and `ON_BUTTON` early returns when holding the Like button so `ReactionHold.start(...)` opens the reaction tray.
- **Settings UI, Registries & Tests**:
  - `FeedPages.java`: Toggle for `DIRECT_LIKE_ON_CLICK` and `LikeTimeoutRow` (`200`–`10000` ms) under `PatchFamily.ASK_BEFORE_LIKE`.
  - `ValueRows.java` & `HushfacebookPreferenceFragment.java`: `LikeTimeoutRow`, `likeTimeoutRow(...)`, `likeTimeoutSummary(...)`.
  - `SwitchLabels.java`, `PatchFamily.java`, `SettingsBackup.java`, `SettingsBackupTest.java`: Label, `ASK_BEFORE_LIKE` family membership, backup allowlist (`DIRECT_LIKE_ON_CLICK`), and `VALUES_STAY_OUT` entry (`hushfacebook_like_long_press_timeout`).
