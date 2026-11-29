// The test seam of the UI-flow tests, in debug builds only: a sign-in through the browser cannot run on CI, so a test
// hands the app the tokens it got from the local my, and the app keeps them as a signed-in account exactly as a
// sign-in would.
#if DEBUG
    import AppData
    import Features
    import Foundation

    enum TestSeam {
        /// The launch argument `-accountsForTesting "<entry>[;<entry>...]"`, each entry
        /// `<origin> <access token> <refresh token> [<client_id>]`: every account here is forgotten, without telling
        /// its server, and these are signed in, in order. An empty value leaves no account.
        static let argument = "accountsForTesting"

        static func apply(to session: ReaderSession, accounts: AccountManager) async {
            guard let value = UserDefaults.standard.string(forKey: argument) else { return }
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
                    await session.signedIn(account)
                } catch {
                    print("accountsForTesting: could not sign in to \(origin): \(error)")
                }
            }
        }
    }
#endif
