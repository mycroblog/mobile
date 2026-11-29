# Contributing

## Set up a Mac

The checks run on macOS on Apple silicon. Each step below is what `task check` asks for when it is missing.

1. Install Xcode at the version in [.xcode-version](.xcode-version), the latest released Xcode
   ([ADR-0009](docs/adr/0009-ios-ui-structure.md) §7), from the App Store or
   [developer.apple.com](https://developer.apple.com/download/applications/). Open it once to install its
   components, then select it:

   ```bash
   sudo xcode-select -s /Applications/Xcode.app
   ```

2. Install [Homebrew](https://brew.sh), then [asdf](https://asdf-vm.com), the GitHub CLI and jq:

   ```bash
   brew install asdf gh jq
   ```

   Put asdf's shims first on `PATH`, as [asdf's guide](https://asdf-vm.com/guide/getting-started.html) says for
   your shell, so that the versions of [.tool-versions](.tool-versions) win over other installs.

3. Install the tools of [.tool-versions](.tool-versions) from the repository's root:

   ```bash
   cut -d' ' -f1 .tool-versions | xargs -n1 asdf plugin add
   ```

   ```bash
   asdf install
   ```

   Among them is [XcodeGen](https://github.com/yonaskolb/XcodeGen), which generates the iOS app's Xcode project
   from `app/ios/project.yml`; the generated project is not committed. Run `task ios:generate` to make it, then open
   `app/ios/Mycroblog.xcodeproj`.

4. Install [Android Studio](https://developer.android.com/studio), which puts the Android SDK at
   `~/Library/Android/sdk`, and in its SDK Manager install "Android SDK Command-line Tools (latest)" from the SDK
   Tools tab. Set `ANDROID_HOME` to the SDK
   in your shell's profile (the checks also find it there when it is unset):

   ```bash
   export ANDROID_HOME="$HOME/Library/Android/sdk"
   ```

   Then install the SDK packages that the app is built with and the emulator image that the checks launch it on:

   ```bash
   "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-37.2" "build-tools;37.0.0" \
     platform-tools emulator "system-images;android-37.0;google_apis_playstore;arm64-v8a"
   ```

   The checks create the emulators they need (`drive-phone` and `drive-tablet`) from that image.

5. Sign in to GitHub for `scripts/kit`:

   ```bash
   gh auth login
   ```

## Run the checks

```bash
task check
```

It runs every check, each area in parallel, and names each one that fails with what to do. When they pass, it runs the
iOS tests on one simulator. `task --list` lists the checks of each area, such as `task docs:check`.
`scripts/kit check` runs only the areas that the branch changes from `origin/main` reach ([ADR-0012](docs/adr/0012-work-resources.md)
§3).

On this Mac, one compile (xcodebuild, Gradle) and one booted simulator or emulator run at a time, across every check and
`scripts/drive` ([ADR-0012](docs/adr/0012-work-resources.md) §2): a check waits for its seat, and says who holds it.
`scripts/check/slot.sh status` shows the seats and every booted device.

## Run the tests

The tests have three layers ([ADR-0006](docs/adr/0006-verification-harness.md) §1). The expected data that both apps
must agree on is under [shared/fixtures](shared/fixtures/README.md); the unit tests of both read it from there.

| Layer | What it pins | iOS | Android |
| --- | --- | --- | --- |
| Unit | logic, and the shared fixtures | Swift Testing, `APITests`, `DomainTests` and `FeaturesUnitTests` under `app/ios/Packages/*/Tests` | JUnit on the JVM, `app/and/<module>/src/test` |
| Integration | the exchange with a local my | XCTest, `app/ios/Packages/API/Tests/APIIntegrationTests` | JUnit on the JVM, `app/and/core/{api,data}/src/integrationTest` |
| UI flow | a main flow through the running app | XCUITest, `app/ios/UITests` | Compose UI tests on `drive-phone`, `app/and/app/src/androidTest` |

`task ios:test` and `task android:test` run the first two layers, and `task check` runs both. The UI-flow layer is
slower, so it runs in a task of its own: `task check:flow` runs it for both apps (`task ios:test-flow`,
`task android:test-flow`). Whatever runs on a simulator or emulator takes the device seat.

The push relay under `relay/` (ADR-0005) has the first two layers: unit tests in `relay/test`, against fake APNs and
FCM, and integration tests in `relay/integration`, where the local my sends its Web Push through the relay.
`task relay:test` runs both with Bun.

### A local my

The integration tests talk to my's demo server, with its fakes and seeded scenario (my ADR-0015), which
`task my:up` starts from a checkout of [mycroblog/my](https://github.com/mycroblog/my) at the commit of
`shared/api/my-commit` and `task my:down` stops. The tasks that need it start it, and later runs reuse it. It needs:

- my checked out next to this repository, as `../my`, or `MY` set to a checkout of it.
- Go and bun at the versions of my's `.tool-versions`: run `asdf install` in `.tmp/my`, the worktree of my that
  `task my:up` makes, when it says one is missing.

The first start builds my and takes about two minutes. `MY_PORT` changes its port from 8790.

To sign in through the browser on the iOS Simulator, run a second local my over HTTPS: the browser of a sign-in sends
my's Secure cookies over HTTPS alone. It needs [mkcert](https://github.com/FiloSottile/mkcert) (`brew install mkcert`),
which makes the certificate of `my.localhost` once.

```bash
scripts/my.sh up-https    # https://my.localhost:8791 (MY_HTTPS_PORT), with the same scenario
scripts/my.sh down-https
```

While it runs, the simulators that `scripts/drive ios start` and the iOS tests boot trust its certificate, so start it
first. It runs beside the first one, which the tests keep using.
