# kotlin-test-developer: decisions

- An Android library has no `JvmTestSuite`: its integration tests sit in `src/integrationTest/kotlin`, added to the
  `test` source set, excluded from the unit-test tasks and run by an `integrationTest` task on the debug unit-test
  classpath, as `:core:data` does (#11, 2026-11-27).
- In a Gradle build script, look up an AGP task (`testDebugUnitTest`) inside the configuration block of the task that
  needs it, not at the top level: AGP registers it after the script runs (#11, 2026-11-27).
- A test relaunches the app's preferences with `ReaderPreferences` of the `:core:data` tests: `cancelAndJoin` of the
  scope its DataStore was created with, then a new DataStore on the same file, since one file takes one active
  DataStore (#42, 2026-11-28).
- There is no screenshot layer (ADR-0006 §1, removed in 6b16a06); a done-when asking for screenshot tests goes back to
  the caller as a conflict, not as a new layer (#41, #42, 2026-11-28).
- A UI flow that reaches the local my at 10.0.2.2 grants ACCESS_LOCAL_NETWORK with
  `uiAutomation.grantRuntimePermission` first: the system dialog is outside Compose; on a phone, Local opens from
  "More" (#42, 2026-11-28).
- A UI flow finds a post of a lazy list with `performScrollToNode` once the list has posts, never by waiting for its
  text: the list composes only the posts near its restored reading position (#43, 2026-11-29).
- A UI flow does not assume Home offers to choose a server: the app's data outlives one test, and on drive-phone one
  run, so it chooses the local my only when Home offers it (#43, 2026-11-29).
- The server's content in a UI flow is matched by its text with the tags removed, not replaced by spaces: a mention
  `@<span>yuki</span>` shows as `@yuki` (#43, 2026-11-29).
- Tokens without a browser come from `HeadlessMy` (`:core:data` integration tests, app androidTest): one
  X-Forwarded-For per run, each person signed in once per run, then a consent per code; Android uses layla, ren and
  the CIMD client. A flow polls my once a second, never with `waitUntil`: its 429s hit the app's requests too (#44,
  2026-11-29).
- On my, revoking an access token ends its refresh token, and a used refresh token is accepted again: a 401 that a
  refresh fixes is made by replacing the access token in the test's vault (#44, 2026-11-29).
- A handle in a formatted UI string is wrapped in U+2066..U+2069: match with the marks removed (#44, 2026-11-29).
- A row that takes its model from `hiltViewModel()` (a `FeedPost` with actions, `InlineActions`) is not composed on
  the JVM: it asks the activity for Hilt whatever `LocalViewModelStoreOwner` holds. Compose `PostItem` with the
  `internal` `Actions` and `postSwipe(model =)` of `:core:social` and a `SocialViewModel` made by hand (#246,
  2026-12-25).
- `FeedPane` and `PublicTimelineRoute` on the JVM draw rows without actions (no `LocalReaderActions`): they show a
  list as a signed-out reader has it, under a display setting given by `LocalDeviceDisplay` (#246, 2026-12-25).
- A tap sent to the screen under an open `DropdownMenu` does not close it and reaches the row below: close a menu by
  choosing an item, or read its items from the `menu` slot of `Actions` (#246, 2026-12-25).
- A drag that no one takes ends as a click on a clickable: show that a row has no swipe by the nodes that are
  absent, not by `onOpen` (#246, 2026-12-25).
