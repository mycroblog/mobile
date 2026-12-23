# Localization

- Text with a nil bundle looks up the main bundle, also from packages [https://developer.apple.com/documentation/swiftui/text/init(_:tablename:bundle:comment:), checked 2026-12-23]
- String Catalogs are JSON, compile to .strings/.stringsdict (no deployment target change), hold plural variants; InfoPlist.xcstrings is per target [https://developer.apple.com/videos/play/wwdc2023/10155/, checked 2026-12-23]
- Extraction is per target; manually managed entries are never updated or removed by Xcode: package strings in an app catalog must be manual [same session, checked 2026-12-23]
