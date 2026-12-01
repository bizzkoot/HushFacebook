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
- **Always bump the version for a fix.** Re-uploading a rebuilt bundle under the version Manager already has does not reach anyone: it keeps the bundle it cached, and a repatch silently builds from the old one (the diagnostic report's `source=clean:<commit>` names what was really used). Bump `version` in `gradle.properties`, `patches-list.json` (`v<version>`), `patches-bundle.json` (`version` and `download_url`), the CHANGELOG heading and the README badge together.
  - A fourth part works: the patcher's `compareVersions` compares numeric parts over the longer side and pads the shorter with 0, so `0.26.0.1` is newer than `0.26.0` and Manager offers it. `-beta`/`-dev`/`-rc`/`-alpha`/`-preview` suffixes are read as pre-releases, so they rank *older* than the release they follow and are only offered to sources with the pre-release toggle on.
  - Every part must be a number: `helper/build.gradle.kts` parses the version into ints for the helper's version code. `tools/release_text.py` still insists on `X.Y.Z`, so a four-part version has to be bumped by hand until that tooling learns it.
- Replacing an existing tag's assets is only for a broken upload, not for a fix:
  ```zsh
  gh release upload v<version> patches/build/release/patches-<version>.mpp \
    patches-bundle.json patches-list.json -R bizzkoot/HushFacebook --clobber
  ```

---

## 3. Custom Fork Features & Brief History

### Direct Like on Click & Configurable Long-Press Timeout
Implemented across commits `fc688b0d4`, `21c04db04`, `65cea675d`, `181672d7c`, `364a1faf9`, `b4b2b7c42`, `31fdde4da`, and `c96851d56` (targeting Facebook `588.0.0.42.55`), with the reaction-count redirect extended afterwards (see below).

- **Settings (`Settings.java`)**:
  - `DIRECT_LIKE_ON_CLICK` (`BooleanSetting`, key `hushfacebook_direct_like_on_click`, default `false`): When enabled, tapping the Like button or reaction count likes/unlikes directly without opening confirmation or the reactors sheet.
  - `LIKE_LONG_PRESS_TIMEOUT` (`IntegerSetting`, key `hushfacebook_like_long_press_timeout`, default `3000` ms): Configurable hold duration before opening the reaction tray from the Like button.
- **Count-Text Tap Redirect (`AskBeforeLike.java`, `AskBeforeLikePatch.kt`, `PostLongPress.java`)** — 588 draws the count two ways, and each has its own handler:
  - The count **button** (`LX/0CFT.render` wires its `onClick` to the `LX/0W7A` lambda, arm `$t = 20`) lands in `LX/0W7A;->A0G`, a static `(Ljava/lang/Object;)Ljava/lang/Object;` method (`regs=21, ins=1`) holding both `REACTORS_CLICK_MARKER = "FeedbackHeaderViewListener"` and the full trace `FeedbackHeaderViewListener.onFeedbackReactorsSentenceClickedOverrideVC`. It receives the lambda, not the click event. `redirectReactorsClick()` hooks it with `invoke-static/range` on `method.parameterRegister(0)`, calling `AskBeforeLike.redirectReactorsClick(Object)`.
  - The count drawn as **text in the footer's summary line** lands in `LX/0W7k;->A0A(View, LX/0W7k, String)`, static void, holding the same marker and `"reactions"`, which it dispatches the comments and shares parts through too. `redirectReactorsCount()` hooks it with `invoke-static { p0, p2 }` and only the `"reactions"` part redirects.
  - Every handler is found with `methodsHolding(REACTORS_CLICK_MARKER)` plus its shape; the marker name is what survives Redex outlining, and `AskBeforeLikeFixtureTest`'s `reaction count tap is redirected first` proves both are found and hooked on the real 588 bundle.
  - `AskBeforeLike.redirect(...)` resolves the post's Like button from the tapped view (`PostLongPress.rowOf` → `likeButton`, else `PostLongPress.likeButtonAbove`, which climbs to the first ancestor with a 3-button footer line), falls back to `PostLongPress.lastTappedLikeButton()`, `performClick()`s it and returns `true` so `"story_feedback_flyout"` never opens. The diagnostic report counts `reaction count liked the post`, `reaction count: no Like button found` and `reaction count: Like took no click`. With Debug logging on it also logs the tapped view, its row, the row's footer line and the view it clicked through `PostLongPress.report(...)` (class, size, place, clickable, screen-reader words), so a report after a tap shows exactly which control was taken for Like.
  - `AskBeforeLike.hold()` skips confirmation for post-like kinds (`POST_FOOTER`, `POST_PLUGIN`, `POST_TOUCH`, `POST_CLICK`) when `DIRECT_LIKE_ON_CLICK` is enabled.
  - The redirect's `PostLongPress.lastTappedLikeButton()` fallback reads the tap point that `PostLongPress.touch(...)` records, and that injection belongs to the **`Open comments with a gesture`** patch. A build that leaves that patch out leaves that fallback empty; the tapped-view path still works when the handler passes a view.
  - The reliable path is the touch hook, because 588's footer keeps opening a sheet of its own on that press even when the count's handler is held: on the press's lift, `PostLongPress.touch(...)` clicks `footer.get(0)` and turns the lift into a cancel, so Facebook never dispatches the click that opened the comment sheet or the reactors list. It only does so when `footer.get(1)` is the count, told by a digit in its screen-reader name ("923 reactions"), so a post with no reactions (footer `Like | Comment | Share`) leaves a Comment tap alone. Both redirect hooks stay as the fallback for surfaces without the touch hook, and `PostLongPress.countLikedJustNow()` keeps them from liking a second time.
  - A hold on the count opens the **reactors list** (who reacted), not the emoji tray: that list is what the count's own tap opens, so `PostLongPress.fire()` clicks `footer.get(1)` itself, marks `countListAt`, and swallows the rest of the gesture. `AskBeforeLike.redirect(...)` sees `countListJustNow()` and returns `false` for that one click, letting Facebook open the list instead of liking. A hold on Like keeps Facebook's own emoji tray, untouched.
  - Do not synthesise the tray for the count: a tray Facebook opens mid-press belongs to that press and closes as it ends (a `performLongClick` on the lift leaves it up but is the wrong sheet).
  - Recorded from a device report on 588: the footer line reads `Like button, pressed…` (`footer[0]`), `923 reactions` (`footer[1]`, the count), `Comment`, `16 comments`, `Share button…`, `15 shares`, `Save post`, `Reacted: Like, change reaction`. A hold on the count now opens the reaction tray too (`holdingLike` covers `footer[1]` when it counts).
- **Like Long-Press Handling (`PostLongPress.java`)**:
  - Supports standalone `DIRECT_LIKE_ON_CLICK` activation in `touch()` and `fire()`.
  - Isolates `LIKE_LONG_PRESS_TIMEOUT` via `activeTimeout` only when `isOnLikeButton(...)` (`footer.get(0)`) is true, leaving `ViewConfiguration.getLongPressTimeout()` untouched for all other `PostLongPress` gestures.
  - Bypasses `ON_FOOTER` and `ON_BUTTON` early returns when holding the Like button so `ReactionHold.start(...)` opens the reaction tray.
- **Settings UI, Registries & Tests**:
  - `FeedPages.java`: Toggle for `DIRECT_LIKE_ON_CLICK` and `LikeTimeoutRow` (`200`–`10000` ms) under `PatchFamily.ASK_BEFORE_LIKE`.
  - `ValueRows.java` & `HushfacebookPreferenceFragment.java`: `LikeTimeoutRow`, `likeTimeoutRow(...)`, `likeTimeoutSummary(...)`.
  - `SwitchLabels.java`, `PatchFamily.java`, `SettingsBackup.java`, `SettingsBackupTest.java`: Label, `ASK_BEFORE_LIKE` family membership, backup allowlist (`DIRECT_LIKE_ON_CLICK`), and `VALUES_STAY_OUT` entry (`hushfacebook_like_long_press_timeout`).
