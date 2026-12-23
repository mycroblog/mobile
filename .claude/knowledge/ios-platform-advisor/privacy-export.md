# Privacy manifest, App Privacy, export compliance

- "Collect" = sent off device and accessible longer than servicing the request; third-party partners are vendors whose code is in the app [https://developer.apple.com/app-store/app-privacy-details/, checked 2026-12-23]
- Required reasons: UserDefaults CA92.1 (own) / 1C8F.1 (App Group); file timestamps C617.1 (includes contentModificationDateKey); systemUptime 35F9.1 [https://developer.apple.com/documentation/bundleresources/describing-use-of-required-reason-api, checked 2026-12-23]
- livekit webrtc-xcframework 150.7871.10 ships its own manifest (SystemBootTime 35F9.1, 8FFB.1; FileTimestamp C617.1; no data); GRDB 7.12.0 ships an empty one [the release zip and GRDB/PrivacyInfo.xcprivacy, checked 2026-12-23]
- Standard algorithms not from Apple's OS (e.g. bundled BoringSSL) need only the French declaration, and only if distributed in France; proprietary ones need CCATS too [https://developer.apple.com/help/app-store-connect/reference/app-information/export-compliance-documentation-for-encryption/, checked 2026-12-23]
- ITSAppUsesNonExemptEncryption = NO if only encryption exempt from documentation upload; else YES, upload, add the given code; US self-classification report may apply [https://developer.apple.com/documentation/security/complying-with-encryption-export-regulations, checked 2026-12-23]
