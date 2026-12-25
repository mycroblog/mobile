import XCTest

/// The compact layout of the lists of posts (#246): a row without its row of actions, which a swipe brings out, on the
/// local my. The choice is one of the device, so each flow launches the app with it (`-display.compactPosts`) and
/// leaves what the device keeps alone, except the one that changes it in the display settings.
extension AccountsFlowTests {
    private static let trailing = ["reply", "boost", "favourite", "react"]
    private static let leading = ["quote", "bookmark", "share", "more"]

    /// Launches the app in English with the compact layout on or off for this launch only.
    private func launch(compact: Bool, accounts: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = [
            "-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-accountsForTesting", accounts,
            "-display.compactPosts", compact ? "YES" : "NO",
        ]
        if accounts.isEmpty { app.launchArguments += ["-ChosenServer", "unset"] }
        app.launch()
        return app
    }

    private func row(_ id: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: "timeline-entry-\(id)").firstMatch
    }

    private func action(_ name: String, of id: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons["swipe-\(name)-\(id)"]
    }

    /// Whether the actions `names` of the post `id` are out, and those of the other side are not.
    private func assertOut(
        _ names: [String], of id: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line
    ) {
        for name in names {
            XCTAssertTrue(
                action(name, of: id, in: app).waitForExistence(timeout: 5), "\(name) of \(id) is not out", file: file,
                line: line)
        }
        for name in Self.trailing + Self.leading where !names.contains(name) {
            XCTAssertFalse(action(name, of: id, in: app).exists, "\(name) of \(id) is out", file: file, line: line)
        }
    }

    private func assertBack(_ id: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        for name in Self.trailing + Self.leading {
            XCTAssertTrue(
                action(name, of: id, in: app).waitForNonExistence(timeout: 5), "\(name) of \(id) stayed out",
                file: file, line: line)
        }
    }

    /// The post whose text is `text`, while it says `mark` beside its time: a post is one element that reads all of it.
    private func post(_ text: String, saying mark: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", text, mark)).firstMatch
    }

    func testACompactRowBringsItsActionsOutWithASwipeAndGoesBack() async throws {
        let reader = try await account("yuki")
        let token = reader.tokens.accessToken
        let text = "Compact first \(UUID())"
        let first = try await LocalMySignIn.changePost(token: token, text: text)
        let second = try await LocalMySignIn.changePost(token: token, text: "Compact second \(UUID())")
        let app = launch(compact: true, accounts: reader.seamEntry)
        openDestination("Home", in: app)
        let firstRow = row(first, in: app)
        let secondRow = row(second, in: app)
        XCTAssertTrue(firstRow.waitForExistence(timeout: 20))
        XCTAssertTrue(secondRow.waitForExistence(timeout: 20))

        // A compact row has no row of actions, and nothing is out before a swipe.
        for id in [first, second] {
            for control in ["reply", "react", "more"] {
                XCTAssertFalse(app.buttons["\(control)-\(id)"].exists, "\(control)-\(id) is in a compact row")
            }
            for name in Self.trailing + Self.leading { XCTAssertFalse(action(name, of: id, in: app).exists) }
        }

        XCTAssertFalse(post(text, saying: "Favourited", in: app).exists)
        XCTAssertFalse(post(text, saying: "Bookmarked", in: app).exists)

        // A swipe to the left brings out the four actions behind the trailing edge; another row sends them back.
        secondRow.swipeLeft()
        assertOut(Self.trailing, of: second, in: app)
        firstRow.swipeLeft()
        assertOut(Self.trailing, of: first, in: app)
        assertBack(second, in: app)

        // An action does what its button does, the row goes back, and the post says what the reader did.
        action("favourite", of: first, in: app).tap()
        assertBack(first, in: app)
        XCTAssertTrue(post(text, saying: "Favourited", in: app).waitForExistence(timeout: 15))
        firstRow.swipeLeft()
        assertOut(Self.trailing, of: first, in: app)
        action("favourite", of: first, in: app).tap()
        assertBack(first, in: app)
        XCTAssertTrue(post(text, saying: "Favourited", in: app).waitForNonExistence(timeout: 15))

        // A swipe to the right brings out the four behind the leading edge.
        firstRow.swipeRight()
        assertOut(Self.leading, of: first, in: app)
        action("bookmark", of: first, in: app).tap()
        assertBack(first, in: app)
        XCTAssertTrue(post(text, saying: "Bookmarked", in: app).waitForExistence(timeout: 15))

        // More opens the menu of the row of actions.
        firstRow.swipeRight()
        assertOut(Self.leading, of: first, in: app)
        action("more", of: first, in: app).tap()
        let copy = app.buttons["Copy Link"]
        XCTAssertTrue(copy.waitForExistence(timeout: 5), "More did not open the menu of the post")
        XCTAssertTrue(app.buttons["View Profile"].exists)
        copy.tap()
        XCTAssertTrue(copy.waitForNonExistence(timeout: 5))
        assertBack(first, in: app)

        // A tap on another post sends the row back and opens nothing.
        firstRow.swipeLeft()
        assertOut(Self.trailing, of: first, in: app)
        secondRow.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
        assertBack(first, in: app)
        XCTAssertFalse(app.navigationBars["Post"].exists, "the tap that sent a row back opened a post")

        // Scrolling the list sends the row back.
        firstRow.swipeLeft()
        assertOut(Self.trailing, of: first, in: app)
        let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7))
        from.press(
            forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)),
            withVelocity: .slow, thenHoldForDuration: 0.3)
        assertBack(first, in: app)

        _ = try await LocalMySignIn.changePost(token: token, id: first)
        _ = try await LocalMySignIn.changePost(token: token, id: second)
    }

    func testALongPressOpensTheMenuAndTheOpenedPostKeepsItsRowOfActions() async throws {
        let reader = try await account("yuki")
        let token = reader.tokens.accessToken
        let id = try await LocalMySignIn.changePost(token: token, text: "Compact press \(UUID())")
        let app = launch(compact: true, accounts: reader.seamEntry)
        openDestination("Home", in: app)
        let post = row(id, in: app)
        XCTAssertTrue(post.waitForExistence(timeout: 20))
        XCTAssertFalse(app.buttons["more-\(id)"].exists)

        post.press(forDuration: 1)
        let copy = app.buttons["Copy Link"]
        XCTAssertTrue(copy.waitForExistence(timeout: 5), "a long press did not open the menu of the post")
        XCTAssertTrue(app.buttons["View Profile"].exists)
        copy.tap()
        XCTAssertTrue(copy.waitForNonExistence(timeout: 5))
        XCTAssertFalse(app.navigationBars["Post"].exists, "the long press opened the post")

        // The post opened in its thread has its row of actions, and no actions behind its edges.
        post.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
        XCTAssertTrue(app.navigationBars["Post"].waitForExistence(timeout: 10))
        for control in ["reply", "react", "more"] {
            XCTAssertTrue(app.buttons["\(control)-\(id)"].waitForExistence(timeout: 10), "\(control) of the post")
        }
        app.descendants(matching: .any).matching(identifier: "thread-post-\(id)").firstMatch.swipeLeft()
        XCTAssertFalse(action("reply", of: id, in: app).waitForExistence(timeout: 2))
        XCTAssertTrue(app.navigationBars["Post"].exists)

        _ = try await LocalMySignIn.changePost(token: token, id: id)
    }

    func testWithoutTheChoiceARowHasItsRowOfActionsAndNoSwipe() async throws {
        let reader = try await account("yuki")
        let token = reader.tokens.accessToken
        let id = try await LocalMySignIn.changePost(token: token, text: "Not compact \(UUID())")
        let app = launch(compact: false, accounts: reader.seamEntry)
        openDestination("Home", in: app)
        let post = row(id, in: app)
        XCTAssertTrue(post.waitForExistence(timeout: 20))
        for control in ["reply", "react", "more"] {
            XCTAssertTrue(app.buttons["\(control)-\(id)"].waitForExistence(timeout: 10), "\(control) of the row")
        }
        post.swipeLeft()
        XCTAssertFalse(action("reply", of: id, in: app).waitForExistence(timeout: 2))
        post.swipeRight()
        XCTAssertFalse(action("quote", of: id, in: app).waitForExistence(timeout: 2))
        XCTAssertTrue(app.navigationBars["Home"].exists)

        _ = try await LocalMySignIn.changePost(token: token, id: id)
    }

    func testSignedOutACompactRowHasNoSwipeAndNoMenu() async throws {
        let origin = try LocalMySignIn.origin()
        let url = origin.appending(path: "api/v1/timelines/local").appending(queryItems: [
            URLQueryItem(name: "limit", value: "1")
        ])
        let (data, _) = try await URLSession.shared.data(from: url)
        let page = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        let newest = try XCTUnwrap((page["items"] as? [[String: Any]])?.first, "the local timeline is empty")
        let entry = try XCTUnwrap(newest["id"] as? String)
        let id = (newest["reblog"] as? [String: Any])?["id"] as? String ?? entry

        let app = launch(compact: true, accounts: "")
        PublicTimelineFlowTests.chooseServer(origin, in: app)
        let post = row(entry, in: app)
        for _ in 0..<10 where !post.waitForExistence(timeout: 3) { app.swipeDown() }
        XCTAssertTrue(post.exists, "Local does not show its newest post")

        post.swipeLeft()
        XCTAssertFalse(action("reply", of: id, in: app).waitForExistence(timeout: 2))
        post.swipeRight()
        XCTAssertFalse(action("quote", of: id, in: app).waitForExistence(timeout: 2))
        post.press(forDuration: 1)
        XCTAssertFalse(app.buttons["View Profile"].waitForExistence(timeout: 2), "a menu opened without an account")
        XCTAssertFalse(app.buttons["Copy Link"].exists)
    }

    /// Sets the choice that the device keeps, in the display settings, and closes them.
    private static func keepCompact(_ wanted: Bool, in app: XCUIApplication) {
        MoreFlowTests.openAppSettings(in: app)
        XCTAssertTrue(app.navigationBars["App Settings"].waitForExistence(timeout: 5))
        let toggle = app.switches["compact-posts"]
        for _ in 0..<5 where !toggle.waitForExistence(timeout: 2) { app.swipeUp() }
        XCTAssertTrue(toggle.exists, "the display settings have no switch of the compact layout")
        if (toggle.value as? String == "1") != wanted {
            // A tap in the middle of the row of a form is one on its title: the switch itself is inside.
            let inner = toggle.switches.firstMatch
            if inner.exists {
                inner.tap()
            } else {
                toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap()
            }
        }
        let value = NSPredicate(format: "value == %@", wanted ? "1" : "0")
        XCTAssertTrue(
            app.switches.matching(identifier: "compact-posts").matching(value).firstMatch.waitForExistence(timeout: 5),
            "the switch of the compact layout did not change")
        app.buttons["Done"].tap()
        XCTAssertTrue(toggle.waitForNonExistence(timeout: 5))
    }

    func testTheChoiceOfTheDisplaySettingsShowsAtOnceAndSurvivesARestart() async throws {
        let reader = try await account("yuki")
        let token = reader.tokens.accessToken
        let id = try await LocalMySignIn.changePost(token: token, text: "Compact kept \(UUID())")
        let app = launch(signedInAs: [reader])
        // A failure on the way would leave the choice on, and every other flow reads what the device keeps.
        addTeardownBlock { @MainActor in
            let app = XCUIApplication()
            app.launchInEnglish()
            if app.buttons["switch-account"].waitForExistence(timeout: 15) { Self.keepCompact(false, in: app) }
        }
        openDestination("Home", in: app)
        // Whatever an earlier run left: the present layout is where a device starts.
        Self.keepCompact(false, in: app)
        let post = row(id, in: app)
        let more = app.buttons["more-\(id)"]
        XCTAssertTrue(post.waitForExistence(timeout: 20))
        XCTAssertTrue(more.waitForExistence(timeout: 10))

        Self.keepCompact(true, in: app)
        XCTAssertTrue(more.waitForNonExistence(timeout: 5), "the open list did not follow the choice")
        XCTAssertTrue(post.exists)

        relaunch(app)
        openDestination("Home", in: app)
        XCTAssertTrue(post.waitForExistence(timeout: 20))
        XCTAssertFalse(more.exists, "the choice did not survive a restart")
        post.swipeLeft()
        XCTAssertTrue(action("reply", of: id, in: app).waitForExistence(timeout: 5))

        Self.keepCompact(false, in: app)
        XCTAssertTrue(more.waitForExistence(timeout: 10), "the open list did not follow the choice")
        _ = try await LocalMySignIn.changePost(token: token, id: id)
    }
}
