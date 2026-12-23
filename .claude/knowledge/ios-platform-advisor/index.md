# ios-platform-advisor: index

How iOS, iPadOS, iPhone Duo behave.

| File | Holds |
| --- | --- |
| `duo-and-layout.md` | Duo, size classes, windows, scenes, bars, navigation |
| `duo-simulator.md` | Duo simulator: runtimes, hinge, screenshots, store sizes |
| `push.md` | APNs, permission, taps, CryptoKit |
| `extensions.md` | Notification Service and Share Extensions, Keychain sharing, App Intents |
| `background-and-data.md` | Background execution and URLSession, GRDB, SwiftData across processes |
| `cross-process-locks.md` | 0xDEAD10CC, file locks, Keychain across processes |
| `simulator-signing.md` | Simulator entitlements, unsigned builds, Universal Links |
| `auth-and-links.md` | AASA, Universal Links, web auth https callback |
| `auth-session-errors.md` | ASWebAuthenticationSession error codes, SwiftUI WebAuthenticationSession, first-install AASA failure |
| `dialog-anchor-hyphenation.md` | iPad confirmationDialog anchor, Text hyphenation |
| `concurrency-and-build.md` | Swift concurrency, SwiftPM and Xcode pitfalls |
| `scene-restoration.md` | SceneStorage, scene session restoration, Tab accessibility |
| `tabs-launch-plist.md` | TabView and sidebarAdaptable, simctl launch and bootstatus, Info.plist keys |
| `swift-openapi-generator.md` | swift-openapi-generator, runtime, urlsession: versions, CLI, config, 3.1 limits |
| `urlsession-transport.md` | swift-openapi-urlsession 1.4.0: streaming, backpressure, timeouts |
| `layout-check-apis.md` | Idiom, orientation, screen size APIs; alternatives; swift-format |
| `testing-and-tooling.md` | Snapshots, xcresulttool, test flags, ATS |
| `hig-sheets-forms.md` | HIG for sheets, text fields, data entry; SubmitLabel, accessibility announcements |
| `rich-text-and-media.md` | HTML to text, links, inline images, row accessibility, Reduce Motion, video frames |
| `timeline-and-storage.md` | GRDB, DB location, ScrollPosition, refreshable, UserDefaults, privacy manifest |
| `swiftui-text-and-links.md` | Text + deprecation, Text interpolation, AttributedString attributes, baselineOffset, SFSafariViewController |
| `scroll-grdb-api.md` | onScrollGeometryChange, onGeometryChange, GRDB 7.12 API, AsyncImage cache |
| `lazy-stacks.md` | LazyVStack estimates, subview splitting, prefetch, ScrollPosition write-back, scroll performance |
| `split-view-and-media.md` | Split view, zoom and pan, AVKit, audio session |
| `viewer-uikit-audio-hig.md` | UIScrollView zoom, AVPlayerLayer, audio, HIG modality |

## Rules for a line

- `- <what the OS does> -> <what it means for the app> [<source URL>, checked <YYYY-MM-DD>]`. No paragraphs.
- The source is Apple's documentation, HIG, a WWDC or Tech Talk session, release notes, or apple.com. A forum answer
  by an Apple engineer is marked `(Apple forums)`. Widely reported, undocumented facts end with `(undocumented)`.
- A line names the OS or SDK version it holds for when it matters. Recheck a line before relying on it for a newer
  version.
- Every file is at most 4096 bytes (`scripts/kit check`). Near it: merge lines, or split the file by topic and add
  it to the table. Add, merge, or delete lines; never rewrite a file.
| `controls-and-hit-area.md` | HIG control sizes, contentShape, icon scaling |
| `screen-transitions.md` | Tabs, push, swipe back, sheets, Reduce Motion |
| `zoom-transition.md` | Zoom transition, covers, dismissal, sourceID |
| `gestures-and-scrolling.md` | Row gestures, ScrollView, root transaction |
| `menus.md` | Menu and UIMenu: updates while open, HIG |
| `list-separators.md` | List row separator leading edge |
| `emoji-and-color-fonts.md` | Emoji fonts, search, App Review |
| `voice-processing.md` | AEC, AGC, mic modes, routes |
| `background-push.md` | Silent push |
| `store-metadata.md` | App Store Connect fields, screenshots, deliver |
| `app-review.md` | Guidelines for UGC, accounts, purchases |
| `privacy-export.md` | Privacy manifest, App Privacy, encryption |
| `localization.md` | Catalogs, bundles |
| `readable-width.md` | List width, fold |
| `urlprotocol-and-shots.md` | URLProtocol, simulator files, shot tests |
