# ios-platform-advisor: index

How iOS, iPadOS and iPhone Duo behave here. Read this, then the files of the question.

| File | Holds |
| --- | --- |
| `duo-and-layout.md` | Duo, size classes, windows, scenes, bars, navigation |
| `push.md` | APNs registration, permission, notification taps, multiple windows and CryptoKit |
| `extensions.md` | Notification Service and Share Extensions, Keychain sharing, App Intents |
| `background-and-data.md` | Background execution and URLSession, GRDB, SwiftData across processes |
| `cross-process-locks.md` | 0xDEAD10CC, file locks and NSFileCoordinator across app and extensions, Keychain atomicity and sharing |
| `simulator-signing.md` | Simulator entitlements, unsigned builds, Universal Links |
| `auth-and-links.md` | Associated domains, AASA, Universal Links, ASWebAuthenticationSession https callback |
| `auth-session-errors.md` | ASWebAuthenticationSession error codes, SwiftUI WebAuthenticationSession, first-install AASA failure |
| `dialog-anchor-hyphenation.md` | confirmationDialog on iPad (popover, anchor), Text hyphenation controls |
| `concurrency-and-build.md` | Swift concurrency defaults, SwiftUI isolation, SwiftPM and Xcode pitfalls |
| `scene-restoration.md` | SceneStorage and scene session restoration, Tab accessibility |
| `tabs-launch-plist.md` | TabView and sidebarAdaptable, simctl launch and bootstatus, Info.plist keys |
| `swift-openapi-generator.md` | swift-openapi-generator, runtime, urlsession: versions, CLI, config, 3.1 limits |
| `urlsession-transport.md` | swift-openapi-urlsession 1.4.0: streaming vs buffered, suspend/resume backpressure, timeouts |
| `layout-check-apis.md` | APIs revealing idiom, orientation, screen size; allowed alternatives; swift-format |
| `testing-and-tooling.md` | swift-snapshot-testing, xcresulttool attachments, xcodebuild test flags and TEST_RUNNER_, ATS and localhost |
| `hig-sheets-forms.md` | HIG for sheets, text fields, data entry; SubmitLabel, accessibility announcements |
| `rich-text-and-media.md` | HTML to text, links, inline images, row accessibility, Reduce Motion, video frames |
| `timeline-and-storage.md` | GRDB version and observation, DB location, ScrollPosition, refreshable, UserDefaults, privacy manifest |
| `swiftui-text-and-links.md` | Text + deprecation, Text interpolation, AttributedString attributes, baselineOffset, SFSafariViewController |
| `scroll-grdb-api.md` | onScrollGeometryChange, onGeometryChange, GRDB 7.12 API signatures, AsyncImage caching |
| `lazy-stacks.md` | LazyVStack estimates, subview splitting, prefetch, ScrollPosition write-back, scroll performance |
| `split-view-and-media.md` | NavigationSplitView collapse, zoom and pan, AVKit playback, audio session, refreshable |
| `viewer-uikit-audio-hig.md` | UIScrollView zoom, AVPlayerLayer, audio session categories, scrollPosition, HIG modality and Reduce Motion |

## Rules for a line

- `- <what the OS does> -> <what it means for the app> [<source URL>, checked <YYYY-MM-DD>]`. No paragraphs.
- The source is Apple's documentation, HIG, a WWDC or Tech Talk session, release notes, or apple.com. A forum answer
  by an Apple engineer is marked `(Apple forums)`. Widely reported but undocumented facts end with `(undocumented)`.
- A line names the OS or SDK version it holds for when it matters. Recheck a line before relying on it for a newer
  version.
- Every file is at most 4096 bytes (`scripts/kit check`). Near it: merge lines, or split the file by topic and add
  it to the table. Add, merge, or delete lines; never rewrite a file.
| `controls-and-hit-area.md` | HIG control sizes and spacing, enlarging a hit area with contentShape, icon scaling |
| `screen-transitions.md` | Tabs, push, swipe back, sheet dismissal, Reduce Motion |
| `zoom-transition.md` | Zoom transition: covers and sheets, dismissal gestures, sourceID, namespace |
| `gestures-and-scrolling.md` | Row gestures and ScrollView, UIGestureRecognizerRepresentable, root transaction |
| `menus.md` | Menu and UIMenu: updates while open, HIG |
| `list-separators.md` | List row separator leading edge |
