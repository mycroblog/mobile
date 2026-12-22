import XCTest

extension AccountsFlowTests {
    func testJapaneseComposerIsReachableAtTheBottomOfHome() async throws {
        let reader = try await account("yuki")
        let app = XCUIApplication()
        app.launchArguments = [
            "-AppleLanguages", "(ja)", "-AppleLocale", "ja_JP", "-accountsForTesting", reader.seamEntry,
        ]
        app.launch()
        let home = app.tabBars.buttons["ホーム"]
        XCTAssertTrue(home.waitForExistence(timeout: 15))
        home.tap()
        let compose = app.buttons["新規投稿"]
        XCTAssertTrue(compose.waitForExistence(timeout: 10))
        XCTAssertGreaterThan(compose.frame.midY, app.frame.midY)
        compose.tap()
        let editor = app.textViews["post-text"]
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        XCTAssertEqual(editor.label, "投稿本文")
        XCTAssertEqual(app.buttons["post-options"].label, "投稿オプション")
    }

    func testQuoteFromHomeKeepsTheSourceInTheComposer() async throws {
        let reader = try await account("yuki")
        let source = "Quote on Home \(UUID())"
        let id = try await LocalMySignIn.changePost(token: reader.tokens.accessToken, text: source)
        let app = launch(signedInAs: [reader])
        openDestination("Home", in: app)
        let more = app.buttons["more-\(id)"]
        XCTAssertTrue(more.waitForExistence(timeout: 20))
        more.tap()
        let quote = app.buttons["quote-\(id)"]
        XCTAssertTrue(quote.waitForExistence(timeout: 5))
        quote.tap()
        XCTAssertTrue(app.navigationBars["Quote Post"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.textViews["post-text"].exists)
        let card = app.descendants(matching: .any)["composer-source"]
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        XCTAssertTrue(card.label.contains(source))
        _ = try await LocalMySignIn.changePost(token: reader.tokens.accessToken, id: id)
    }

    func testReactAndUndoOnHomeWithoutOpeningThePost() async throws {
        let reader = try await account("yuki")
        let id = try await LocalMySignIn.changePost(token: reader.tokens.accessToken, text: "React on Home \(UUID())")
        let app = launch(signedInAs: [reader])
        openDestination("Home", in: app)
        let react = app.buttons["react-\(id)"]
        XCTAssertTrue(react.waitForExistence(timeout: 20))
        react.tap()
        let emoji = app.descendants(matching: .any)["quick-reaction-👍"]
        XCTAssertTrue(emoji.waitForExistence(timeout: 5))
        emoji.tap()
        let reaction = app.buttons["reaction-\(id)-👍"]
        XCTAssertTrue(reaction.waitForExistence(timeout: 15))
        XCTAssertTrue(reaction.isSelected)
        XCTAssertTrue(reaction.wait(for: \.isHittable, toEqual: true, timeout: 5))
        reaction.tap()
        XCTAssertTrue(reaction.waitForNonExistence(timeout: 15))
        XCTAssertTrue(app.navigationBars["Home"].exists)
        XCTAssertFalse(app.navigationBars["Post"].exists)
        _ = try await LocalMySignIn.changePost(token: reader.tokens.accessToken, id: id)
    }
}
