# Contributing

## Iterate on Linux or WSL2

Install Git, jq, the GitHub CLI and asdf. Install the versions in `.tool-versions` except XcodeGen.
Install the SDK in `~/Android/Sdk` or set `ANDROID_HOME` to its path. Install the build packages with its CLI.

```bash
"${ANDROID_HOME:-$HOME/Android/Sdk}/cmdline-tools/latest/bin/sdkmanager" "platforms;android-37.2" "build-tools;37.0.0" platform-tools
scripts/kit quick
```

On Linux, `scripts/kit quick` tests the model and timeline and compiles settings. On macOS it builds the
Features package. Neither path starts my, boots a device, generates a client or records a passing PR check.
On Linux the Gradle daemon stays warm between edits. Run `./gradlew --stop` in `app/and` to release its memory.
For offline previews, open TimelineScreen.swift in Xcode or TimelineSamples.kt in Android Studio.
Both use in-memory posts, loading, empty and error states.

`scripts/kit check` runs the affected checks for this host. The merge queue verifies iOS on macOS and runs
the device tests. The Android build and JVM tests share a Gradle invocation. The Android emulator image, emulator
and KVM are needed only for Android UI flows on Linux.

### Change the client API

Builds use the committed Swift and Kotlin clients. To adopt another endpoint add its operation ID in
`scripts/check/api-scope.mjs`. Run `task api:generate` with Swift 6.2 or later, Bun and the pinned JDK and commit
both clients. The scope includes the referenced components of the unmodified OpenAPI document. The merge queue
compares each committed client with fresh output when its generator inputs or generated files change.
`task check` is the explicit full check on a Mac.

## Set up a Mac

For local iOS verification use macOS on Apple silicon. Each step below is what `task check` asks for when it is missing.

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

The first start builds my including its web client. Only the binary is cached by commit, OS and architecture.
Every new server starts with a fresh database. `MY_PORT` changes its port from 8790.

To sign in through the browser on the iOS Simulator, run a second local my over HTTPS: the browser of a sign-in sends
my's Secure cookies over HTTPS alone. It needs [mkcert](https://github.com/FiloSottile/mkcert) (`brew install mkcert`),
which makes the certificate of `my.localhost` once.

```bash
scripts/my.sh up-https    # https://my.localhost:8791 (MY_HTTPS_PORT), with the same scenario
scripts/my.sh down-https
```

While it runs, the simulators that `scripts/drive ios start` and the iOS tests boot trust its certificate, so start it
first. It runs beside the first one, which the tests keep using.

## Distribute an internal beta

Run **Beta** from GitHub Actions on `main`. Select `ios` or `android` and give a positive build number greater
than the last upload for the platform, and a destination:

- `firebase` sends an Ad Hoc IPA or a signed APK to the group `internal` of Firebase App Distribution.
- `store` sends the build to TestFlight internal testing or Google Play's internal track.
- `none` uploads nothing. iOS verifies signing and discards the IPA when the runner exits. Android saves the signed
  AAB as a seven-day artifact for manual Play setup.

The workflow has no push or pull request trigger. Set the deployment branch of each GitHub environment to `main`.

Use environment secrets for the table below. Encode each file using `openssl base64 -A -in FILE` for a name
ending in `_BASE64`. Keep the original files outside the repository. For a local build, replace that suffix
with `_PATH` and supply the absolute file path. Passwords, IDs and the key alias are plain values.

| Environment | Needed for a signed file | Additional secrets for `store` |
| --- | --- | --- |
| `beta-ios` | `IOS_DISTRIBUTION_P12_BASE64`, `IOS_DISTRIBUTION_PASSWORD`, `IOS_APP_PROFILE_BASE64`, `IOS_SHARE_PROFILE_BASE64`, `IOS_NOTIFICATION_PROFILE_BASE64` | `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_BASE64` |
| `beta-android` | `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEY_ALIAS`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_PASSWORD` | `PLAY_SERVICE_ACCOUNT_BASE64` |

- **Firebase** takes no key: the workflow logs in with the OIDC token of GitHub Actions. Both environments have the
  variables `FIREBASE_APP_ID`, `FIREBASE_WORKLOAD_IDENTITY_PROVIDER` and `FIREBASE_SERVICE_ACCOUNT`; mycroblog/infra
  manages the last two. iOS signs with the certificate of `beta-ios` and the Ad Hoc profiles of the same three
  identifiers, in `IOS_ADHOC_APP_PROFILE_BASE64`, `IOS_ADHOC_SHARE_PROFILE_BASE64` and
  `IOS_ADHOC_NOTIFICATION_PROFILE_BASE64`. A new device needs new profiles and a new build. Android signs with the
  keystore of `beta-android`, whose certificate must be in assetlinks.json for sign-in.
- **TestFlight** uses an Apple Distribution certificate with its private key in a password-protected P12.
  Create App Store profiles for `dev.mycroblog.app`, `dev.mycroblog.app.share` and
  `dev.mycroblog.app.notification-service`, respectively. All three use `group.dev.mycroblog.app`.
  Enable Associated Domains for the app. Create its record in App Store Connect and configure an internal group
  with automatic distribution. Supply a team API key (.p8) for uploads. The lane ends with the upload:
  Apple processes the build afterwards, and tells a refusal by mail. App Store Connect shows the state and any export
  compliance question.
- **Google Play** uses the upload keystore. Keep it for subsequent versions. Create the Play Console entry for
  `dev.mycroblog.app`, set up Play App Signing, upload the first signed AAB manually and configure internal
  testers. Grant the service account access to testing releases and use its JSON key for later uploads.
  Compare the **Play app signing certificate** SHA-256 with
  [assetlinks.json](https://mobile.mycroblog.dev/.well-known/assetlinks.json) before testing sign-in.
  Include the Play fingerprint alongside existing fingerprints if it differs.

The login files on `mobile.mycroblog.dev` come from `site/`, independent of the push relay (ADR-0004 §4).
The default beta works without the relay. To enable remote alerts after deploying it, set the `beta-ios`
environment variable `IOS_BETA_PUSH=true` and include production APNs in the app profile. Android uses
`app/and/app/src/main/res/values/firebase_local.xml` when present. The workflow builds without Firebase
configuration. Local Android push testing needs that file and an FCM-enabled relay.

For a local build use Ruby 3.4.2 and the platform toolchain described above. Outputs go to `.tmp/beta/`.
Use `beta` in place of `package_beta` only for an actual upload. The lanes `firebase` upload too, and read the path of a
Google credential from `FIREBASE_CREDENTIALS_PATH`.

```bash
bundle install
bundle exec ruby fastlane/test_beta.rb
BETA_BUILD_NUMBER=2 bundle exec fastlane android package_beta
BETA_BUILD_NUMBER=2 bundle exec fastlane ios package_beta
```
