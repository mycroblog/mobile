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

## Change the texts of the apps

The apps speak English, Japanese, German, French, Spanish, Brazilian Portuguese and Chinese in both scripts. A change
to a text changes every language in the same pull request, with the words of [shared/glossary](shared/glossary/).

- Android: `res/values/` holds the English text and `res/values-*/` the others. Android Lint fails for a missing one.
- iOS: the English text is the key of `app/ios/App/Resources/<language>.lproj/Localizable.strings`. A text that counts
  goes to `Localizable.stringsdict` instead, in the languages that have plurals.
  `node --test scripts/check/ios-strings.test.mjs` fails for a missing text, value or plural form.
- When one English word has two meanings, give the iOS text a key of its own, such as `post.title`, with the English
  text in `en.lproj`. Android already has a name for each text.

A new language needs the files above, a line in `locales_config.xml` of the Android app, a glossary, the page of
`site/` and the texts of the listings in `fastlane/metadata/`.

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
`scripts/kit check` runs only the checks that the working tree changes ([ADR-0012](docs/adr/0012-work-resources.md)
§3): a check runs when the files it reads, with those of what it depends on, differ from `origin/main` and from every
run that passed on this Mac, in any worktree. It says which checks have nothing new to check.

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

The [Relay workflow](.github/workflows/relay.yml) deploys its Worker from `main`. The Worker answers
only `mobile.mycroblog.dev/push/*`. Nothing starts it but a person:

```bash
gh workflow run relay.yml --repo mycroblog/mobile --ref main
```

It makes the database when there is none, applies the migrations, deploys the code together with its keys, and asks the
deployed relay whether it takes registrations for both platforms. A migration runs before the code that needs it, so the
code of the previous deploy must work with it too.

The GitHub environment `relay` has the secret `CLOUDFLARE_API_TOKEN` and the variables `CLOUDFLARE_ACCOUNT_ID` and
`FIREBASE_WORKLOAD_IDENTITY_PROVIDER`. The token may edit Workers and D1 in the account, and the Worker routes of the
zone `mycroblog.dev`. The workflow reads the keys from Secret Manager, in the Google Cloud project `mycroblog`:

| Secret | Value |
| --- | --- |
| `mobile-apns-key` | the APNs key, the .p8 file as it is |
| `mobile-apns-key-id` | its key ID |
| `mobile-fcm-service-account` | the JSON key of the service account `push-relay` |

[mycroblog/infra](https://github.com/mycroblog/infra/tree/main/app/mobile) manages all of them. To replace a key, add a
version and run the workflow. `bunx wrangler tail mobile-relay` shows what APNs and FCM refuse, and why.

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

- `both` builds iOS once and sends the same build, under one number, to Firebase and to TestFlight. When one upload
  fails, the other still goes through and the run fails: run the failed destination alone with the same number.
- `firebase` sends an Ad Hoc IPA or a signed APK to the group `internal` of Firebase App Distribution.
- `store` sends the build to TestFlight internal testing or Google Play's internal track.
- `external` reaches the people whose application was accepted (below). For Android it builds an APK for the groups
  `internal` and `external` of Firebase. For iOS it builds nothing: give the number of a build that TestFlight has, and
  it goes to the group `External`. Apple reviews the first build of each version before the testers get it. The lane fills
  in the test information from the listing, and the contact and sign-in of the review.
- `none` uploads nothing. iOS verifies signing and discards the IPA when the runner exits. Android saves the signed
  AAB as a seven-day artifact for manual Play setup.

The workflow has no push or pull request trigger. Set the deployment branch of each GitHub environment to `main`.

The workflow reads the signing files from Secret Manager, in the Google Cloud project `mycroblog`. It logs in with the
OIDC token of GitHub Actions, and each GitHub environment may read only its own secrets.
[mycroblog/infra](https://github.com/mycroblog/infra/blob/main/service/gcp/mobile-secrets.tf) manages the secrets and
who reads them. A run takes the latest version, so adding a version replaces a value. Add a file as it is, not encoded,
and keep the original files outside the repository:

```bash
gcloud secrets versions add mobile-ios-distribution-p12 --project=mycroblog --data-file=FILE
```

A lane on your own machine reads them from there too, with `gcloud` and an account that may read them, and opens the login
when there is none. To use another value, set the variable below: the absolute path of the file for a name ending in
`_PATH`, and the value itself for the others.

| Environment | Secret | Variable of a local build |
| --- | --- | --- |
| `beta-ios` | `mobile-ios-distribution-p12` | `IOS_DISTRIBUTION_P12_PATH` |
| `beta-ios` | `mobile-ios-distribution-password` | `IOS_DISTRIBUTION_PASSWORD` |
| `beta-ios` | `mobile-ios-{adhoc,appstore}-app-profile` | `IOS_{ADHOC,APPSTORE}_APP_PROFILE_PATH` |
| `beta-ios` | `mobile-ios-{adhoc,appstore}-share-profile` | `IOS_{ADHOC,APPSTORE}_SHARE_PROFILE_PATH` |
| `beta-ios` | `mobile-ios-{adhoc,appstore}-notification-profile` | `IOS_{ADHOC,APPSTORE}_NOTIFICATION_PROFILE_PATH` |
| `beta-ios`, only for `store` and `both` | `mobile-asc-key` | `ASC_KEY_PATH` |
| `beta-ios`, only for `store` and `both` | `mobile-asc-key-id` | `ASC_KEY_ID` |
| `beta-ios`, only for `store` and `both` | `mobile-asc-issuer-id` | `ASC_ISSUER_ID` |
| `beta-ios`, only for `external` | `mobile-ios-review-{first-name,last-name,phone,password}` | `IOS_REVIEW_{FIRST_NAME,LAST_NAME,PHONE,PASSWORD}` |
| `beta-android` | `mobile-android-keystore` | `ANDROID_KEYSTORE_PATH` |
| `beta-android` | `mobile-android-key-alias` | `ANDROID_KEY_ALIAS` |
| `beta-android` | `mobile-android-store-password` | `ANDROID_STORE_PASSWORD` |
| `beta-android` | `mobile-android-key-password` | `ANDROID_KEY_PASSWORD` |

The key of the service account for Google Play does not exist until the app is set up in the Play Console. The workflow
reads it, only for `store`, from the secret `PLAY_SERVICE_ACCOUNT_BASE64` of `beta-android` in GitHub, made with
`openssl base64 -A -in FILE`. A local build reads `PLAY_SERVICE_ACCOUNT_PATH`.

- **Firebase** takes no key: the workflow logs in with the same OIDC token. Both environments have the variables
  `FIREBASE_APP_ID`, `FIREBASE_WORKLOAD_IDENTITY_PROVIDER` and `FIREBASE_SERVICE_ACCOUNT`; mycroblog/infra manages the
  last two. The provider is also the one of the login to Secret Manager, for every destination. iOS signs a
  build for Firebase with the Ad Hoc profiles, and any other with those of the App Store. A new device needs new profiles, which
  `scripts/ios-devices` makes (below), and a new build. The certificate of the Android keystore must be in assetlinks.json for sign-in.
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

An iPhone or iPad installs a build from Firebase only when the Ad Hoc profiles name it. Firebase tells the UDID of a
tester's device by mail and in its console. This registers the device, makes new profiles and adds them to Secret
Manager; run **Beta** with a new build number afterwards:

```bash
scripts/ios-devices list
scripts/ios-devices add "NAME" UDID
```

It needs no Mac, only Node.js and `gcloud`, logged in with an account that may read and add the secrets of `mycroblog`
(`CLOUDSDK_CORE_ACCOUNT` picks another account than the active one). The App Store Connect key in Secret Manager must
be a team key whose role may manage certificates and profiles; `--key AuthKey_ID.p8` before the command uses another
key of the team from a file. A UDID identifies a person's device: keep it out of
issues, pull requests and commits.

`scripts/ios-devices renew-store` does the same for the App Store profiles, which TestFlight builds use. Run it after
the app ID gets another capability, because a profile keeps the ones it was made with, and before the profiles expire
after a year. Profiles that were made by hand stay at Apple until someone deletes them.

### People who apply to test

People apply on [mobile.mycroblog.dev/beta](https://mobile.mycroblog.dev/beta) (`site/beta.mjs`). The team accepts or rejects them on
<https://testers.mycroblog.dev> (`testers/`), which invites those it accepts
([ADR-0014](docs/adr/0014-beta-testers.md)). To take someone off the list of testers, remove them in App Store Connect or in the
Firebase console.

Set it up once, in this order:

1. Apply `app/mobile` and `service/gcp` of [mycroblog/infra](https://github.com/mycroblog/infra/tree/main/app/mobile). They make the
   database, the login of the page with Cloudflare Access, the service account and the places for the keys. Its manual says how to
   make the keys and the group `external` of Firebase.
2. Put the address of the Zero Trust team and the output `testers_access_aud` in `ACCESS_TEAM` and `ACCESS_AUD` of
   `testers/wrangler.jsonc`.
3. Put the contact and the sign-in for Apple's review in Secret Manager ([docs/store-release.md](docs/store-release.md)). The group `External` of
   TestFlight exists.

The Site workflow (below) deploys the page together with the site.

### The site

The login files on `mobile.mycroblog.dev` and the page that introduces the apps come from `site/`, independent of the push
relay (ADR-0004 §4). The page shows a store as coming soon until its listing is public: then set its address in
`STORES` of `site/page.mjs`. The texts are in `site/texts.mjs`. The
[Site workflow](.github/workflows/site.yml) deploys it from `main`, after the page of the testers and the migrations of the database
that both use. It takes the keys of that page from Secret Manager, so run it after a change of a key too:

```bash
gh workflow run site.yml --repo mycroblog/mobile --ref main
```

The default beta works without the relay. To enable remote alerts after deploying it, set the `beta-ios`
environment variable `IOS_BETA_PUSH=true` and include production APNs in the app profile.

Android reads its Firebase settings from `app/and/app/src/main/res/values/firebase_local.xml`, which Git ignores. The
workflow writes it from the variable `FIREBASE_LOCAL_XML` of `beta-android`, and stops without it. The values are those
that every APK holds, so they are no secret. [mycroblog/infra](https://github.com/mycroblog/infra/tree/main/app/mobile)
gives the file:

```bash
tofu output -raw firebase_local_xml > ../../../mobile/app/and/app/src/main/res/values/firebase_local.xml
gh variable set FIREBASE_LOCAL_XML --repo mycroblog/mobile --env beta-android < FILE
```

A local build without the file works, without push. Testing push locally needs the file and an FCM-enabled relay.

For a local build use Ruby 3.4.2 and the platform toolchain described above. Outputs go to `.tmp/beta/`.
Use `beta` in place of `package_beta` only for an actual upload. The lanes `firebase` and `both` upload too, and read the path of a
Google credential from `FIREBASE_CREDENTIALS_PATH`.

```bash
bundle install
bundle exec ruby fastlane/test_beta.rb
BETA_BUILD_NUMBER=2 bundle exec fastlane android package_beta
BETA_BUILD_NUMBER=2 bundle exec fastlane ios package_beta
```

## Publish in the stores

The texts of the listings, the commands and the answers for the consoles are in
[docs/store-release.md](docs/store-release.md) (Japanese).
