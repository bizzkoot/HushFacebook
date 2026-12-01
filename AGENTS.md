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
Implemented across commits `fc688b0d4`, `21c04db04`, `65cea675d`, `181672d7c`, `364a1faf9`, `b4b2b7c42`, `31fdde4da` and `c96851d56` (targeting Facebook `588.0.0.42.55`). The reaction-count redirect was then reworked over releases `0.26.0.1` to `0.26.0.4` from device reports; `0.26.0.4` (`c293abd1e`) is the build verified on a phone, whose diagnostic report counted `reaction count tap liked the post` twice and `reaction count hold opened the reactors list` twice.

- **Settings (`Settings.java`)**:
  - `DIRECT_LIKE_ON_CLICK` (`BooleanSetting`, key `hushfacebook_direct_like_on_click`, default `false`): When enabled, tapping the Like button or reaction count likes/unlikes directly without opening confirmation or the reactors sheet.
  - `LIKE_LONG_PRESS_TIMEOUT` (`IntegerSetting`, key `hushfacebook_like_long_press_timeout`, default `3000` ms): Configurable hold duration before opening the reaction tray from the Like button.
- **Count-Text Tap Redirect (`AskBeforeLike.java`, `AskBeforeLikePatch.kt`, `PostLongPress.java`)** — what the reaction count under a post does while `DIRECT_LIKE_ON_CLICK` is on, device-verified on 0.26.0.4:
  - **Tap the numbers** likes/unlikes the post and opens nothing. Facebook answers that press with a sheet of its own (on 588 a comment sheet was logged ~0.1 s before the like), so holding the count's handler is not enough: `PostLongPress.touch(...)` spots the press in `ACTION_DOWN` (the footer's `footer[1]`, the only footer button whose screen-reader name holds a digit, e.g. "923 reactions"), clicks `footer.get(0)` — Like — on the lift, and turns the lift into `ACTION_CANCEL`, so Facebook never dispatches the click that opened its sheet. A post with no reactions reads `Like | Comment | Share`, so `footer[1]` has no digit and a Comment tap is left alone.
  - **Hold the numbers** opens the **reactors list** (who reacted) — the same sheet the numbers' own tap opens. That is *not* the reaction picker: a hold on the Like button keeps Facebook's own emoji tray, untouched. `PostLongPress.fire()` clicks `footer.get(1)` itself, marks `countListAt`, and swallows the rest of the gesture (`countHeld`); `AskBeforeLike.redirect(...)` sees `PostLongPress.countListJustNow()` and returns `false` for that one click, so Facebook opens the list instead of it being turned into a like. The swipe/lift of that gesture is spent, not handed to Like (`ReactionHold.forward`).
  - **Do not synthesise the picker for the count.** A tray Facebook opens mid-press belongs to that press and closes the moment it ends, so a `performLongClick` on Like opened during a count hold only flashed; opening it on the lift stays up but is the wrong sheet. That path was tried in 0.26.0.2/0.26.0.3 and removed.
  - **Both count handlers are hooked as a fallback** for surfaces without the touch hook. 588 draws the count two ways: the count **button** (`LX/0CFT.render` wires its `onClick` to the `LX/0W7A` lambda, arm `$t = 20`) lands in `LX/0W7A;->A0G`, a static `(Ljava/lang/Object;)Ljava/lang/Object;` method (`regs=21, ins=1`) holding `REACTORS_CLICK_MARKER = "FeedbackHeaderViewListener"` and the full trace `FeedbackHeaderViewListener.onFeedbackReactorsSentenceClickedOverrideVC`; it receives the lambda, not a click event. The count drawn as **text in the footer's summary line** lands in `LX/0W7k;->A0A(View, LX/0W7k, String)`, static void, holding the same marker and `"reactions"` (it dispatches the comments and shares parts too, so only `"reactions"` redirects). Both are found with `methodsHolding(REACTORS_CLICK_MARKER)` plus their shape, and `AskBeforeLikeFixtureTest`'s `reaction count tap is redirected first` proves both are found and hooked on the real 588 bundle.
  - `AskBeforeLike.redirect(...)` resolves the Like button from the tapped view (`PostLongPress.rowOf` → `likeButton`, else `PostLongPress.likeButtonAbove`, which climbs to the first ancestor with a 3-button footer line), falls back to `PostLongPress.lastTappedLikeButton()` (the touch hook's tap point), `performClick()`s it and returns `true` so `"story_feedback_flyout"` never opens. `PostLongPress.countLikedJustNow()` keeps the hooks from liking a second time when the touch hook already did.
  - **The diagnostics tell the three apart:** the report counts `reaction count tap liked the post` and `reaction count hold opened the reactors list` (both under Ask before a like), plus `reaction count: no Like button found` and `reaction count: Like took no click`. With Debug logging on it also logs the tapped view, its row, the row's footer line and the view it acted on, through `PostLongPress.report(...)`: class, size, screen place, whether clickable, and the words a screen reader gets. A report after a wrong tap shows exactly which control was taken for what.
  - **Recorded from the device** (588, arm64): the footer line reads `Like button, pressed…` at `footer[0]`, `923 reactions` at `footer[1]`, then `Comment`, `16 comments`, `Share button…`, `15 shares`, `Save post`, `Reacted: Like, change reaction`. The count host is ~116x116 px; a hold on it also means `holdingLike` covers `footer[1]` when it counts.
  - `AskBeforeLike.hold()` skips confirmation for post-like kinds (`POST_FOOTER`, `POST_PLUGIN`, `POST_TOUCH`, `POST_CLICK`) when `DIRECT_LIKE_ON_CLICK` is enabled.
  - The `lastTappedLikeButton()` fallback reads the tap point that `PostLongPress.touch(...)` records, and that injection belongs to the **`Open comments with a gesture`** patch: a build that leaves that patch out loses the whole count redirect, since the touch hook is the reliable path.
- **Like Long-Press Handling (`PostLongPress.java`)**:
  - Supports standalone `DIRECT_LIKE_ON_CLICK` activation in `touch()` and `fire()`.
  - Isolates `LIKE_LONG_PRESS_TIMEOUT` via `activeTimeout` only when `isOnLikeButton(...)` (`footer.get(0)`) is true, leaving `ViewConfiguration.getLongPressTimeout()` untouched for all other `PostLongPress` gestures.
  - Bypasses `ON_FOOTER` and `ON_BUTTON` early returns when holding the Like button so `ReactionHold.start(...)` opens the reaction tray. A hold on the reaction count never reaches `ReactionHold`: it returns earlier and opens the reactors list (see Count-Text Tap Redirect above).
- **Settings UI, Registries & Tests**:
  - `FeedPages.java`: Toggle for `DIRECT_LIKE_ON_CLICK` and `LikeTimeoutRow` (`200`–`10000` ms) under `PatchFamily.ASK_BEFORE_LIKE`.
  - `ValueRows.java` & `HushfacebookPreferenceFragment.java`: `LikeTimeoutRow`, `likeTimeoutRow(...)`, `likeTimeoutSummary(...)`.
  - `SwitchLabels.java`, `PatchFamily.java`, `SettingsBackup.java`, `SettingsBackupTest.java`: Label, `ASK_BEFORE_LIKE` family membership, backup allowlist (`DIRECT_LIKE_ON_CLICK`), and `VALUES_STAY_OUT` entry (`hushfacebook_like_long_press_timeout`).
