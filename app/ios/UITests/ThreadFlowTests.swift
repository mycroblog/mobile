import Foundation
import XCTest

/// A reader who has not signed in opens a post with replies from the Local timeline of the local my, sees its thread,
/// opens a medium of the post full screen, pages to the next one when the post has several, closes it, and goes back
/// to the timeline (#43). The local my of `task ios:test-flow` is named in MY_URL; its seed has a local post with
/// replies, one of them a reply to a reply, and an image.
@MainActor
final class ThreadFlowTests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    /// A post of the local timeline as my gives it: its content as plain text, its replies, and its media's
    /// descriptions.
    struct Post {
        let id: String
        let text: String
        let replies: Int
        let media: [String]
    }

    func myURL() throws -> URL {
        let value = try XCTUnwrap(
            ProcessInfo.processInfo.environment["MY_URL"],
            "MY_URL is not set: run these tests with task ios:test-flow, which starts a local my and passes its URL"
        )
        return try XCTUnwrap(URL(string: value))
    }

    /// The posts of the local timeline of the local my, newest first.
    func localPosts() async throws -> [Post] {
        let url = try myURL().appending(path: "api/v1/timelines/local").appending(queryItems: [
            URLQueryItem(name: "limit", value: "40")
        ])
        let (data, _) = try await URLSession.shared.data(from: url)
        let page = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        let items = try XCTUnwrap(page["items"] as? [[String: Any]])
        return items.map { item in
            let post = item["reblog"] as? [String: Any] ?? item
            let media = post["media_attachments"] as? [[String: Any]] ?? []
            return Post(
                id: item["id"] as? String ?? "",
                text: PublicTimelineFlowTests.plainText(post["content"] as? String ?? ""),
                replies: post["replies_count"] as? Int ?? 0,
                media: media.map { $0["description"] as? String ?? "" }
            )
        }
    }

    func element(containing text: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    /// Chooses the local my as the server, from Home before a server is chosen, else from Settings.
    func chooseTheLocalMy(in app: XCUIApplication) throws {
        let choose = app.buttons["Choose a Server"]
        if choose.waitForExistence(timeout: 5) {
            choose.tap()
        } else {
            openDestination("Settings", in: app)
            let change = app.buttons["Change Server"]
            XCTAssertTrue(change.waitForExistence(timeout: 5), "Settings has no Change Server")
            change.tap()
        }
        let address = app.textFields.firstMatch
        XCTAssertTrue(address.waitForExistence(timeout: 5), "the server screen has no address field")
        address.tap()
        address.typeText(try myURL().absoluteString)
        app.buttons["Look up"].tap()
        let read = app.buttons["Read This Server"]
        XCTAssertTrue(read.waitForExistence(timeout: 15), "the local my was not found")
        read.tap()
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

    /// Closes what an earlier run left open over the Local timeline: a medium full screen, and the posts pushed on it.
    func returnToTheTimeline(in app: XCUIApplication) {
        let close = app.buttons["Close"]
        if close.waitForExistence(timeout: 2) { close.tap() }
        for _ in 0..<5 where app.navigationBars["Post"].waitForExistence(timeout: 2) {
            app.navigationBars["Post"].buttons["BackButton"].tap()
        }
    }

    /// Scrolls the timeline until `element` shows in the upper part of the screen, clear of the tab bar.
    func scroll(to element: XCUIElement, in app: XCUIApplication, swipes: Int = 12) -> Bool {
        for _ in 0..<swipes {
            if element.exists && element.isHittable && element.frame.minY < app.frame.height * 0.6 { return true }
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35))
            from.press(forDuration: 0.1, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.3)
        }
        return element.exists && element.isHittable
    }

    func testRotationBackFromAPostKeepsItsTimelineRowVisible() async throws {
        let posts = try await localPosts()
        let wanted = try XCTUnwrap(posts.first { $0.media.count >= 3 })
        let app = XCUIApplication()
        app.launchArguments = ["-accountsForTesting", ""]
        app.launch()
        try chooseTheLocalMy(in: app)
        openDestination("Local", in: app)
        returnToTheTimeline(in: app)
        let device = XCUIDevice.shared
        defer { device.orientation = .portrait }
        device.orientation = .landscapeLeft
        let entries = app.descendants(matching: .any)
        let newest = try XCTUnwrap(posts.first)
        let first = entries.matching(identifier: "timeline-entry-\(newest.id)").firstMatch
        for _ in 0..<10 where !first.waitForExistence(timeout: 2) { app.swipeDown() }
        let post = entries.matching(identifier: "timeline-entry-\(wanted.id)").firstMatch
        XCTAssertTrue(scroll(to: post, in: app))
        post.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
        let thread = app.navigationBars["Post"]
        XCTAssertTrue(thread.waitForExistence(timeout: 15))
        device.orientation = .portrait
        thread.buttons["BackButton"].tap()
        XCTAssertTrue(app.navigationBars["Local"].waitForExistence(timeout: 10))
        XCTAssertTrue(post.wait(for: \.isHittable, toEqual: true, timeout: 10), "Back lost the opened timeline row")
    }

    func testOpenAPostWithRepliesItsThreadAndItsMedium() async throws {
        let posts = try await localPosts()
        let newest = try XCTUnwrap(posts.first, "the local timeline of the local my is empty")
        let wanted = try XCTUnwrap(
            posts.first { $0.replies > 0 && !$0.media.isEmpty } ?? posts.first { $0.replies > 0 },
            "no post of the local timeline of the local my has replies"
        )
        let app = XCUIApplication()
        // The flow reads without an account: forget those an earlier run left in the Keychain.
        app.launchArguments = ["-accountsForTesting", ""]
        app.launch()

        try chooseTheLocalMy(in: app)
        openDestination("Local", in: app)
        returnToTheTimeline(in: app)
        XCTAssertTrue(app.navigationBars["Local"].waitForExistence(timeout: 10), "Local did not open")
        // The timeline comes back where an earlier run left it: go up to the newest post, then down to the one wanted.
        let newestPost = element(containing: PublicTimelineFlowTests.start(of: newest.text), in: app)
        for _ in 0..<10 where !newestPost.waitForExistence(timeout: 3) {
            app.swipeDown()
        }
        // The first word alone: the plain text of a hashtag's HTML splits it where the post's label does not.
        let start = String(wanted.text.split(separator: " ").first?.prefix(24) ?? "")
        // A post is one element, whose label reads all of it (#41).
        let post = app.otherElements.matching(NSPredicate(format: "label CONTAINS %@", start)).firstMatch
        XCTAssertTrue(scroll(to: post, in: app), "the Local timeline does not show the post \"\(wanted.text)\"")

        // The top of the post is its author, not a link or a medium.
        post.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()

        let thread = app.navigationBars["Post"]
        XCTAssertTrue(thread.waitForExistence(timeout: 10), "tapping the post did not open its thread")
        let reply = app.descendants(matching: .any)
            .matching(NSPredicate(format: "value == %@", "Reply, level 1")).firstMatch
        XCTAssertTrue(reply.waitForExistence(timeout: 15), "the thread shows no reply to the post")
        XCTAssertTrue(element(containing: start, in: app).exists, "the thread does not show the post")

        if let description = wanted.media.first {
            let medium = app.buttons["Image: \(description)"].firstMatch
            XCTAssertTrue(medium.waitForExistence(timeout: 5), "the post in the thread has no image \"\(description)\"")
            medium.tap()

            let close = app.buttons["Close"]
            XCTAssertTrue(close.waitForExistence(timeout: 5), "the medium did not open full screen")
            if !description.isEmpty {
                XCTAssertTrue(
                    element(containing: description, in: app).waitForExistence(timeout: 5),
                    "the full-screen medium does not show its description"
                )
            }
            if wanted.media.count > 1 {
                let count = wanted.media.count
                XCTAssertTrue(element(containing: "page 1 of \(count)", in: app).exists, "the viewer is not on page 1")
                app.swipeLeft()
                XCTAssertTrue(
                    element(containing: "page 2 of \(count)", in: app).waitForExistence(timeout: 5),
                    "a swipe did not page to the next medium"
                )
            }
            close.tap()
            XCTAssertTrue(close.waitForNonExistence(timeout: 5), "Close did not close the medium")
            XCTAssertTrue(thread.exists, "closing the medium left the thread")
        } else {
            print("the post with replies of the local my has no media: opening one is not covered")
        }

        thread.buttons["BackButton"].tap()
        XCTAssertTrue(app.navigationBars["Local"].waitForExistence(timeout: 5), "going back did not return to Local")
        XCTAssertTrue(thread.waitForNonExistence(timeout: 5), "the thread stayed after going back")
    }
}
