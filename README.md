# mycroblog mobile

Native iOS and Android clients for [mycroblog](https://github.com/mycroblog/my), a microblog for the fediverse.

The iOS app lives under `app/ios` and the Android app under `app/and`. Design decisions are in
[docs/adr/](docs/adr/). [CONTRIBUTING.md](CONTRIBUTING.md) says what to install and how to run the checks.

## Mobile sign-in links

Clients can register the `mycroblog` scheme and accept the same text in a server address field. This lets a reader
paste a link into a chosen client even when the operating system opens a different app.

- `mycroblog://social.example/login` proposes the server `https://social.example`.
- `mycroblog://alice@social.example:8443/login` also suggests the local username `alice`.

Encode the plain URI in the QR code. Use an ASCII DNS name, an optional port from 1 to 65535 without leading zeros,
and an optional username of 1 to 30 ASCII letters, digits or underscores. Omit passwords, tokens, escapes, query
strings and fragments. Emit `/login`. The [shared test cases](shared/fixtures/login-link/cases.json) cover parsing
and rejection in both clients.

Show the HTTPS origin before connecting. After confirmation, offer a matching local account or start the client's
normal browser sign-in with its own registered callback. Never grant access based on a link.

## License

The code is licensed under the [Apache License 2.0](LICENSE). The mycroblog name, logos, and app icons are not
covered by this license.

The [iOS app icon](app/ios/App/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon.png) and
[Android launcher mark](app/and/app/src/main/res/drawable/launcher_mark.xml) use
[mycroblog’s maskable icon](https://github.com/mycroblog/my/blob/8d921aa54a7e549db975189a679b2569f7732823/web/brand/icon-maskable.svg)
by mycroblog, licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The iOS asset is an opaque PNG.
The Android adaptive icon separates the background from the vector artwork and adds the launcher inset.
The alternate icons and their previews use the six color variants by mycroblog from the
[theme catalog](https://themes.mycroblog.dev/) under the same license. They use the square maskable artwork
with each theme’s original fills. The operating system applies the corner mask. The image license grants
no trademark rights.
