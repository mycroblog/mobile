import Foundation
import XCTest

extension XCUIApplication {
    /// nil keeps the persisted accounts across launches. An empty argument explicitly clears them.
    @MainActor func launchInEnglish(accounts: String? = nil) {
        launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        if let accounts { launchArguments += ["-accountsForTesting", accounts] }
        // Override any previous guest selection for this launch only. A normal relaunch restores the saved server.
        if accounts == "" { launchArguments += ["-ChosenServer", "unset"] }
        launch()
    }
}

/// A person with two accounts switches between them, each keeping the post it opened, and signs one out, which leaves
/// nothing of it; an account whose refresh token my refused asks to sign in again, once per launch (#44, ADR-0007 §3,
/// §4, §6). The browser sign-in cannot run on the simulator against the local my, so the accounts are signed in through
/// the app's test seam (`-accountsForTesting`) with tokens of a real authorization (LocalMySignIn): `yuki` and `sam` of
/// the local my's seed. There is one local my, and its issuer is its localhost origin under every address, so both
/// accounts are on that one server.
@MainActor
final class AccountsFlowTests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    /// An account of the local my, with the tokens the test seam signs it in with.
    struct Account {
        let origin: URL
        let username: String
        let tokens: LocalMySignIn.Tokens

        /// How the app shows the account: `@username@host`, with the port of a server at a port that is not the
        /// scheme's default.
        var address: String {
            let isDefaultPort = origin.port == nil || origin.port == (origin.scheme == "http" ? 80 : 443)
            return "@\(username)@\(origin.host() ?? "")" + (isDefaultPort ? "" : ":\(origin.port ?? 0)")
        }

        var seamEntry: String {
            "\(origin.absoluteString) \(tokens.accessToken) \(tokens.refreshToken) \(tokens.clientID)"
        }
    }

    /// `person` signed in to the local my.
    func account(_ person: String) async throws -> Account {
        let tokens = try await LocalMySignIn.shared.tokens(of: person)
        let status = try await LocalMySignIn.shared.verifyStatus(of: tokens.accessToken)
        XCTAssertEqual(status, 200, "the token of \(person) does not work")
        return Account(origin: try LocalMySignIn.origin(), username: person, tokens: tokens)
    }

    func launch(signedInAs accounts: [Account]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchInEnglish(accounts: accounts.map(\.seamEntry).joined(separator: ";"))
        return app
    }

    /// Ends the app as the system does once it is suspended, and launches it again as a person would: no seam.
    func relaunch(_ app: XCUIApplication) {
        XCUIDevice.shared.press(.home)
        _ = app.wait(for: .runningBackgroundSuspended, timeout: 10)
        app.terminate()
        app.launchInEnglish()
    }

    /// Opens the destination `name` from the tab bar, or from More when it does not fit there.
    func openDestination(_ name: String, in app: XCUIApplication) {
        let tab = app.tabBars.buttons[name]
        if tab.waitForExistence(timeout: 3) {
            tab.tap()
            return
        }
        app.tabBars.buttons["More"].tap()
        let back = app.navigationBars.buttons["BackButton"]
        if back.waitForExistence(timeout: 2) { back.tap() }
        let row = app.buttons[name]
        XCTAssertTrue(row.waitForExistence(timeout: 5), "neither the tab bar nor More has \(name)")
        row.tap()
    }

    func row(of account: Account, in app: XCUIApplication) -> XCUIElement {
        app.buttons["switch-to-\(account.address)"]
    }

    /// Returning to Home preserves the other timeline's open thread.
    func openAccounts(in app: XCUIApplication) {
        openDestination("Home", in: app)
        let button = app.buttons["switch-account"]
        XCTAssertTrue(button.waitForExistence(timeout: 15))
        button.tap()
        XCTAssertTrue(app.buttons["Cancel"].waitForExistence(timeout: 5))
    }

    func cancelAccountSwitch(in app: XCUIApplication) {
        let cancel = app.buttons["Cancel"]
        cancel.tap()
        XCTAssertTrue(cancel.waitForNonExistence(timeout: 5))
    }

    func show(_ account: Account, in app: XCUIApplication) {
        openAccounts(in: app)
        let accountRow = row(of: account, in: app)
        XCTAssertTrue(accountRow.waitForExistence(timeout: 10))
        accountRow.tap()
        XCTAssertTrue(accountRow.waitForNonExistence(timeout: 5), "the switcher did not close")
        assertShowing(account, in: app)
    }

    func assertShowing(_ account: Account, in app: XCUIApplication) {
        // The sheet dismisses before the selected account takes effect.
        let selected = NSPredicate(format: "identifier == %@ AND value == %@", "switch-account", account.address)
        XCTAssertTrue(app.buttons.matching(selected).firstMatch.waitForExistence(timeout: 10))
    }

    /// Opens Local and the newest post on it, and returns the thread's navigation bar.
    func openALocalPost(in app: XCUIApplication) -> XCUIElement {
        openDestination("Local", in: app)
        XCTAssertTrue(app.navigationBars["Local"].waitForExistence(timeout: 10), "Local did not open")
        // A post is one element, whose label reads all of it (#41); its top is its author, not a link or a medium.
        let post = app.otherElements.matching(NSPredicate(format: "label CONTAINS %@", "@")).firstMatch
        XCTAssertTrue(post.waitForExistence(timeout: 15), "Local shows no post")
        post.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
        let thread = app.navigationBars["Post"]
        XCTAssertTrue(thread.waitForExistence(timeout: 10), "tapping the post did not open its thread")
        return thread
    }

    func testMediaPostSurvivesLeavingTheAppDuringUpload() async throws {
        let reader = try await account("yuki")
        let app = XCUIApplication()
        for (name, key) in [("sky.png", "TEST_PNG"), ("pattern.mp4", "TEST_MP4")] {
            let file = try XCTUnwrap(
                Bundle(for: AccountsFlowTests.self).url(
                    forResource: name, withExtension: nil, subdirectory: "posting"))
            app.launchEnvironment[key] = try Data(contentsOf: file).base64EncodedString()
        }
        app.launchInEnglish(accounts: reader.seamEntry)
        openDestination("Home", in: app)
        let button = app.buttons["New Post"]
        XCTAssertTrue(button.waitForExistence(timeout: 20))
        button.tap()
        let editor = app.textViews["post-text"]
        XCTAssertTrue(editor.waitForExistence(timeout: 10))
        let marker = "Media post \(UUID().uuidString.prefix(8))"
        editor.tap()
        editor.typeText(marker)
        let send = app.buttons["Post"]
        XCTAssertTrue(send.wait(for: \.isEnabled, toEqual: true, timeout: 10))
        send.tap()
        XCUIDevice.shared.press(.home)
        _ = app.wait(for: .runningBackgroundSuspended, timeout: 10)
        app.activate()
        XCTAssertTrue(editor.waitForNonExistence(timeout: 10), "The media draft was not queued")
        let request = try LocalMySignIn.origin().appending(path: "api/v1/timelines/home")
        var home = URLRequest(url: request)
        home.cachePolicy = .reloadIgnoringLocalCacheData
        home.setValue("Bearer \(reader.tokens.accessToken)", forHTTPHeaderField: "Authorization")
        struct Page: Decodable {
            struct Status: Decodable {
                struct Media: Decodable { let description: String? }
                let id: String
                let content: String
                let mediaAttachments: [Media]
            }
            let items: [Status]
        }
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        // Distinguish a transfer that never finished from an entry missing only on the device.
        var posts: [Page.Status] = []
        let deadline = Date().addingTimeInterval(120)
        repeat {
            let (data, response) = try await LocalMySignIn.session.data(for: home)
            XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
            posts = try decoder.decode(Page.self, from: data).items.filter { $0.content.contains(marker) }
            if !posts.isEmpty { break }
            try await Task.sleep(for: .seconds(2))
        } while Date() < deadline
        guard let published = posts.first else {
            XCTFail(
                "Media not delivered. Unsent: \(app.buttons["Retry"].exists), sending: \(app.staticTexts["Sending…"].exists)"
            )
            return
        }
        XCTAssertEqual(posts.count, 1)
        XCTAssertEqual(published.mediaAttachments.compactMap(\.description), ["sky.png", "pattern.mp4"])
        // The combined accessibility element can inherit a media trait. Match the
        // exact timeline entry independently of the type UIKit assigns it.
        let post = app.descendants(matching: .any).matching(identifier: "timeline-entry-\(published.id)").firstMatch
        guard post.waitForExistence(timeout: 45) else {
            let pending = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Show new posts'")).firstMatch
            let homeVisible = app.navigationBars["Home"].exists
            let actionVisible = app.buttons["react-\(published.id)"].exists
            XCTFail(
                "Published media row missing. Home: \(homeVisible), action: \(actionVisible), waiting: \(pending.exists)"
            )
            return
        }
        XCTAssertTrue(post.label.contains(marker))
    }

    func testSavedDraftPostsToHomeAndAcceptsAReply() async throws {
        let reader = try await account("yuki")
        let app = launch(signedInAs: [reader])
        openDestination("Home", in: app)
        let marker = String(UUID().uuidString.prefix(8))
        let text = "My new post \(marker)"
        let reply = "My reply \(marker)"
        let editor = app.textViews["post-text"]
        func open(_ title: String) {
            let button = app.buttons[title]
            XCTAssertTrue(button.waitForExistence(timeout: 20))
            button.tap()
            XCTAssertTrue(editor.waitForExistence(timeout: 10))
        }
        func publish() {
            let send = app.buttons["Post"]
            XCTAssertTrue(send.wait(for: \.isEnabled, toEqual: true, timeout: 10))
            send.tap()
            XCTAssertTrue(editor.waitForNonExistence(timeout: 10))
        }
        // Query the server before asking accessibility for the new row. Traversing the whole
        // hierarchy while the sheet and the pending row disappear can stall a snapshot.
        func delivered(_ body: String, parent: String? = nil) async throws -> String {
            struct Status: Decodable {
                let id: String
                let content: String
            }
            struct Page: Decodable {
                let items: [Status]?
                let descendants: [Status]?
            }
            let path = parent.map { "statuses/\($0)/context" } ?? "timelines/home"
            var request = URLRequest(url: reader.origin.appending(path: "api/v1/" + path))
            request.setValue("Bearer \(reader.tokens.accessToken)", forHTTPHeaderField: "Authorization")
            for _ in 0..<40 {
                let (data, _) = try await LocalMySignIn.session.data(for: request)
                let page = try JSONDecoder().decode(Page.self, from: data)
                let matches = (page.items ?? page.descendants ?? []).filter { $0.content.contains(body) }
                if let result = matches.first {
                    XCTAssertEqual(matches.count, 1)
                    return result.id
                }
                try await Task.sleep(for: .seconds(1))
            }
            throw LocalMySignIn.Failure("The server did not receive the post in the expected conversation")
        }
        open("New Post")
        editor.tap()
        editor.typeText(text)
        app.buttons["Close"].tap()
        let keep = app.buttons["Save Draft"]
        XCTAssertTrue(keep.waitForExistence(timeout: 10))
        keep.tap()
        XCTAssertTrue(editor.waitForNonExistence(timeout: 10))
        open("New Post")
        XCTAssertEqual(editor.value as? String, text)
        publish()
        let parent = try await delivered(text)
        let post = app.otherElements.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
        XCTAssertTrue(post.waitForExistence(timeout: 45))
        post.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
        XCTAssertTrue(app.navigationBars["Post"].waitForExistence(timeout: 10))
        open("reply-\(parent)")
        editor.tap()
        editor.typeText(reply)
        publish()
        let child = try await delivered(reply, parent: parent)
        let row = app.otherElements["thread-post-\(child)"]
        XCTAssertTrue(row.waitForExistence(timeout: 45))
        XCTAssertTrue(row.label.contains(reply))
    }

    func testNotificationsOpenALiveMentionAndMarkItRead() async throws {
        let reader = try await account("layla")
        let other = try await account("ren")
        let app = launch(signedInAs: [reader])
        openDestination("Notifications", in: app)
        XCTAssertTrue(app.navigationBars["Notifications"].waitForExistence(timeout: 15))
        let marker = "A live mention \(UUID().uuidString.prefix(8))"
        let id = try await LocalMySignIn.changePost(token: other.tokens.accessToken, text: "@layla " + marker)
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", marker)).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 45))
        XCTAssertTrue(row.label.contains("@ren mentioned you"))
        XCTAssertEqual(row.value as? String, "Unread")
        let identifier = row.identifier
        XCTAssertTrue(identifier.hasPrefix("notification-"))
        row.tap()
        XCTAssertTrue(app.navigationBars["Post"].waitForExistence(timeout: 15))
        // The focused post is a heading. Its accessibility element type differs from a reply.
        let post = app.descendants(matching: .any).matching(identifier: "thread-post-\(id)").firstMatch
        XCTAssertTrue(post.waitForExistence(timeout: 20))
        XCTAssertTrue(post.label.contains(marker))
        app.navigationBars.buttons["BackButton"].tap()
        let read = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND value == %@", marker, "Read"))
        XCTAssertTrue(read.firstMatch.waitForExistence(timeout: 20))
        openDestination("Home", in: app)
        app.terminate()
        app.launchEnvironment["TEST_ALERT_ACCOUNT"] = reader.address
        app.launchEnvironment["TEST_ALERT_ID"] = String(identifier.dropFirst("notification-".count))
        app.launchInEnglish()
        XCTAssertTrue(post.waitForExistence(timeout: 30), "a cold start from the alert did not open the post")
        XCTAssertTrue(post.label.contains(marker))
        app.navigationBars.buttons["BackButton"].tap()
        XCTAssertTrue(app.navigationBars["Notifications"].waitForExistence(timeout: 15))
        _ = try await LocalMySignIn.changePost(token: other.tokens.accessToken, id: id)
    }

    func testHomeUpdatesWithoutPullingToRefresh() async throws {
        let reader = try await account("yuki")
        let token = reader.tokens.accessToken
        let marker = String(UUID().uuidString.prefix(8))
        let initial = "Already on Home \(marker)"
        let new = "Arrived on Home \(marker)"
        let edited = "Revised on Home \(marker)"
        let first = try await LocalMySignIn.changePost(token: token, text: initial)
        let app = launch(signedInAs: [reader])
        openDestination("Home", in: app)
        func post(_ text: String) -> XCUIElement {
            app.otherElements.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
        }
        XCTAssertTrue(post(initial).waitForExistence(timeout: 30), "Home did not load the signed-in reader's posts")
        let id = try await LocalMySignIn.changePost(token: token, text: new)
        XCTAssertTrue(post(new).waitForExistence(timeout: 30), "Home did not insert the streamed post")
        _ = try await LocalMySignIn.changePost(token: token, id: id, text: edited)
        XCTAssertTrue(post(edited).waitForExistence(timeout: 30), "Home did not reflect the edit")
        XCTAssertFalse(post(new).exists)
        _ = try await LocalMySignIn.changePost(token: token, id: id)
        XCTAssertTrue(post(edited).waitForNonExistence(timeout: 30), "the deleted post is still on Home")
        XCTAssertTrue(post(initial).exists, "the original post disappeared too")
        _ = try await LocalMySignIn.changePost(token: token, id: first)
    }

    func testTwoAccountsAreSwitchedEachKeepsItsPostAndOneIsSignedOutLeavingNothing() async throws {
        let yuki = try await account("yuki")
        let sam = try await account("sam")
        let app = launch(signedInAs: [yuki, sam])

        // Both accounts are listed, and the window shows the first.
        openAccounts(in: app)
        XCTAssertTrue(row(of: yuki, in: app).waitForExistence(timeout: 15), "The switcher does not list yuki")
        XCTAssertTrue(row(of: sam, in: app).waitForExistence(timeout: 5), "The switcher does not list sam")
        XCTAssertTrue(row(of: yuki, in: app).isSelected, "the window does not show the first account")
        XCTAssertFalse(row(of: sam, in: app).isSelected, "two accounts are checked")
        cancelAccountSwitch(in: app)
        // The local my offers the federated timeline to signed-in accounts only.
        XCTAssertTrue(app.tabBars.buttons["Federated"].exists, "a signed-in account is not offered Federated")

        // Yuki opens a post; sam, shown next, has none open on Local; yuki finds it open again.
        let thread = openALocalPost(in: app)
        show(sam, in: app)
        openDestination("Local", in: app)
        XCTAssertTrue(app.navigationBars["Local"].waitForExistence(timeout: 10), "sam's Local did not open")
        XCTAssertFalse(thread.exists, "sam's Local shows the post yuki opened")
        show(yuki, in: app)
        openDestination("Local", in: app)
        XCTAssertTrue(thread.waitForExistence(timeout: 10), "yuki's Local lost the post yuki opened")

        // Sam is signed out from its row, which asks first.
        openAccounts(in: app)
        let samRow = row(of: sam, in: app)
        XCTAssertTrue(samRow.waitForExistence(timeout: 5))
        // A full swipe could invoke the action directly instead of exposing its button.
        let start = samRow.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5))
        let end = samRow.coordinate(withNormalizedOffset: CGVector(dx: 0.48, dy: 0.5))
        start.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.3)
        let signOut = app.buttons["Sign Out"]
        XCTAssertTrue(signOut.waitForExistence(timeout: 5), "swiping sam's row offers no Sign Out")
        signOut.tap()
        let sheet = app.sheets.buttons["Sign Out"]
        let alert = app.alerts.buttons["Sign Out"]
        XCTAssertTrue(
            sheet.waitForExistence(timeout: 5) || alert.exists,
            "signing sam out is not confirmed: \(app.debugDescription)"
        )
        (sheet.exists ? sheet : alert).tap()
        XCTAssertTrue(samRow.waitForNonExistence(timeout: 15), "sam is still listed after signing out")
        XCTAssertTrue(row(of: yuki, in: app).exists, "yuki left with sam")
        XCTAssertTrue(row(of: yuki, in: app).isSelected)
        cancelAccountSwitch(in: app)
        assertShowing(yuki, in: app)

        // Nothing of sam is left: my no longer takes its token, and a relaunch knows only yuki.
        var status = 0
        for _ in 0..<20 {
            status = try await LocalMySignIn.shared.verifyStatus(of: sam.tokens.accessToken)
            if status == 401 { break }
            try await Task.sleep(for: .milliseconds(500))
        }
        XCTAssertEqual(status, 401, "sam's access token still works after signing out")
        let yukiStatus = try await LocalMySignIn.shared.verifyStatus(of: yuki.tokens.accessToken)
        XCTAssertEqual(yukiStatus, 200, "signing sam out revoked yuki's token")
        relaunch(app)
        openAccounts(in: app)
        XCTAssertTrue(row(of: yuki, in: app).waitForExistence(timeout: 15), "a relaunch lost yuki")
        XCTAssertFalse(row(of: sam, in: app).exists, "a relaunch brought sam back")
    }

    func testAnAccountWhoseRefreshTokenWasRefusedAsksToSignInAgainOncePerLaunch() async throws {
        let yuki = try await account("yuki")
        let app = launch(signedInAs: [yuki])
        openAccounts(in: app)
        XCTAssertTrue(row(of: yuki, in: app).waitForExistence(timeout: 15), "The switcher does not list yuki")

        cancelAccountSwitch(in: app)

        // my refuses the tokens from now on, as after 30 days unused.
        try await LocalMySignIn.shared.revoke(yuki.tokens.refreshToken)
        relaunch(app)

        let alert = app.alerts["Sign In Again"]
        XCTAssertTrue(alert.waitForExistence(timeout: 20), "the expired account does not ask to sign in again")
        XCTAssertTrue(
            alert.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", yuki.address)).firstMatch.exists,
            "the alert does not name the account"
        )
        XCTAssertTrue(
            alert.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "notifications stopped")).firstMatch
                .exists,
            "the alert does not say that notifications stopped"
        )
        XCTAssertTrue(alert.buttons["Sign In"].exists, "the alert offers no Sign In")
        alert.buttons["Not Now"].tap()
        XCTAssertTrue(alert.waitForNonExistence(timeout: 5), "Not Now did not close the alert")

        // The account stays, marked, and the alert does not come back in this launch.
        openAccounts(in: app)
        let yukiRow = row(of: yuki, in: app)
        XCTAssertTrue(yukiRow.waitForExistence(timeout: 5), "the expired account was removed")
        XCTAssertTrue(
            yukiRow.label.contains("sign in again"), "the row does not say to sign in again: \(yukiRow.label)")
        cancelAccountSwitch(in: app)
        openAccounts(in: app)
        XCTAssertTrue(yukiRow.waitForExistence(timeout: 5))
        XCTAssertFalse(app.alerts["Sign In Again"].waitForExistence(timeout: 3), "the alert came back in one launch")
    }
}
