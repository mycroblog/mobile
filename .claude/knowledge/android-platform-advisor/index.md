# android-platform-advisor: index

How Android and Jetpack behave for this app. Read this file, then the files of the question.

| File | Holds |
| --- | --- |
| `architecture-and-navigation.md` | Architecture, Navigation 3, adaptive, predictive back, state |
| `entry-points.md` | Shares, Direct Share, App Links, notifications, actions, badges |
| `background-and-push.md` | WorkManager, foreground services, user-initiated transfers, FCM |
| `fcm-delivery.md` | FCM priority, ttl, collapse keys, AndroidConfigV2 |
| `auth-app-links.md` | assetlinks.json, App Links, Auth Tab, Custom Tabs for OAuth |
| `auth-testing-and-storage.md` | Auth Tab result codes, Play images and Chrome, adb reverse, UI Automator on web content, security-crypto deprecation |
| `auth-tab-api.md` | AuthTabIntent 1.10.0, launchMode, dialogs |
| `keystore-and-backup.md` | Keystore AES-GCM, StrongBox, AtomicFile, dataExtractionRules exclusion |
| `data-and-di.md` | Room, Paging, Hilt, DI |
| `build-and-versions.md` | Versions, compileSdk DSL |
| `call-audio.md` | Call routes, AEC/NS, M3 settings UI |
| `adaptive-and-system-ui.md` | NavigationSuiteScaffold, predictive back, edge-to-edge |
| `nav-rail-and-bar.md` | NavigationRail, NavigationBarItem |
| `test-layers.md` | Robolectric SDK support, Roborazzi setup and output dirs, dynamic color under Robolectric |
| `test-instrumented-jvm.md` | androidTest, Compose, Hilt, androidx.test, Ktor JVM, Gradle Test inputs |
| `lint-and-format.md` | ktlint CLI and Gradle, Android Lint DSL, lint on JVM modules |
| `layout-by-window.md` | Window size classes, lint checks on orientation and screen size, containerSize |
| `network-and-text-input.md` | Ktor engines and timeouts, cleartext config, INTERNET, state-based TextField, UI state saving |
| `local-network.md` | ACCESS_LOCAL_NETWORK |
| `ui-automation.md` | UiAutomation windows, Compose a11y node info, runner shell commands |
| `text-and-media.md` | HTML text, links, inline emoji, premeasure |
| `text-scale.md` | In-app font scale |
| `lists-and-prefs.md` | LazyColumn keys and position saving, PullToRefreshBox, DataStore |
| `ime-and-focus.md` | windowSoftInputMode, IME insets, extract UI, hiding the keyboard |
| `room3-and-sqlite.md` | Room 3 plugin, builders, SQLite drivers, bundled on JVM, write transactions |
| `bidi-and-talkback.md` | BidiFormatter, TextDirection, which nodes TalkBack focuses |
| `images-links-motion.md` | Coil 3 artifacts and GIF, Custom Tabs and package visibility, Remove animations |
| `list-detail-nav3.md` | ListDetailSceneStrategy, entry state, shared elements |
| `list-item-touch-target.md` | M3 ListItem trailing slot, minimum interactive size |
| `swipe-reveal.md` | Swipe rows |
| `emoji-fonts.md` | emoji2, bundled font, emojipicker, color fonts |
| `touch-targets.md` | Controls under 48dp: hit expansion, parent gestures, accessibility bounds, M3 button minimums |
| `media-viewer-media3.md` | transformable zoom, immersive bars, Media3 Compose player, audio focus, repeat |
| `screen-transitions.md` | M3 transition patterns, motion springs, Navigation 3 transition specs, reduced motion |
| `entry-lifecycle-nav3.md` | Nav3 entry lifecycle, disposal |
| `robolectric-rendering.md`, `screenshot-test-app.md` | JVM screenshots: render, Hilt, waits |

## Rules for a line

- `- <what the OS or library does> -> <what it means for the app> [<source URL>, checked <YYYY-MM-DD>]`. No paragraphs.
- The source is developer.android.com, a Jetpack release note, m3.material.io, firebase.google.com or the Firebase blog, dagger.dev, the
  Android Developers Blog, or AndroidX source. Secondary sources are not lines.
- A line names the Android, target SDK or library version it holds for when it matters.
- Every file is at most 4096 bytes (`scripts/kit check`). Near it: merge lines, or split the file by topic and add
  it to the table. Add, merge, or delete lines; never rewrite a file.
| `localization.md` | Resource qualifiers, localeFilters, language splits, plurals |
| `store-release.md` | Screenshots, demo mode, data disclosure, developer verification |
