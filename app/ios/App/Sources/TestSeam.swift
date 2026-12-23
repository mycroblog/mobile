// The test seam of the UI-flow tests, in debug builds only: a sign-in through the browser cannot run on CI, so a test
// hands the app the tokens it got from the local my, and the app keeps them as a signed-in account exactly as a
// sign-in would.
#if DEBUG
    import AppData
    import Domain
    import Features
    import Foundation

    enum TestSeam {
        /// The launch argument `-accountsForTesting "<entry>[;<entry>...]"`, each entry
        /// `<origin> <access token> <refresh token> [<client_id>]`: every account here is forgotten, without telling
        /// its server, and these are signed in, in order. An empty value leaves no account.
        static let argument = "accountsForTesting"

        // The simulator has an empty photo library. Stage real files, leaving publication to the Post button.
        private static func prepareMedia(in context: ReaderContext, outbox: PostingQueue) async throws {
            var draft = PostDraft()
            draft.visibility = .unlisted
            for (name, type, key) in [("sky.png", "image/png", "TEST_PNG"), ("pattern.mp4", "video/mp4", "TEST_MP4")] {
                guard let encoded = ProcessInfo.processInfo.environment[key],
                    let data = Data(base64Encoded: encoded)
                else { throw CocoaError(.fileReadCorruptFile) }
                let file = FileManager.default.temporaryDirectory.appending(component: name)
                try data.write(to: file)
                defer { try? FileManager.default.removeItem(at: file) }
                var media = try await outbox.stage(file, mimeType: type, in: context)
                media.description = name
                draft.media.append(media)
            }
            try outbox.save(draft, in: context)
        }

        static func apply(to session: ReaderSession, accounts: AccountManager, outbox: PostingQueue?) async {
            // A cold start from an alert uses the accounts persisted by the preceding launch.
            let environment = ProcessInfo.processInfo.environment
            if let address = environment["TEST_ALERT_ACCOUNT"], let id = environment["TEST_ALERT_ID"],
                let account = session.accounts.first(where: { $0.address == address })
            {
                session.openNotification(in: account.context, id: id)
                return
            }
            guard let value = UserDefaults.standard.string(forKey: argument) else { return }
            session.startScreen = RecordedMy.startScreen
            await accounts.forgetAllForTesting()
            for entry in value.split(separator: ";") {
                let fields = entry.split(separator: " ").map(String.init)
                guard fields.count >= 3, let origin = URL(string: fields[0]) else {
                    print("accountsForTesting: skipped an entry that is not <origin> <access> <refresh> [<client_id>]")
                    continue
                }
                do {
                    let account = try await accounts.signIn(
                        to: origin, accessToken: fields[1], refreshToken: fields[2],
                        clientID: fields.count > 3 ? fields[3] : nil)
                    if let outbox, ProcessInfo.processInfo.environment["TEST_PNG"] != nil {
                        try await prepareMedia(in: account.context, outbox: outbox)
                    }
                    await session.signedIn(account)
                } catch {
                    if RecordedMy.isPlaying { fatalError("The recording does not sign in: \(error)") }
                    print("accountsForTesting: could not sign in to \(origin): \(error)")
                }
            }
        }
    }
#endif
