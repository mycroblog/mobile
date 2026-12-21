import XCTest

@MainActor
final class MoreFlowTests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    func testSettingsOpensBesideAccountSwitcher() throws {
        let app = XCUIApplication()
        // The flow needs no account: forget those an earlier run left in the Keychain.
        app.launchInEnglish(accounts: "")
        let address = try XCTUnwrap(ProcessInfo.processInfo.environment["MY_URL"])
        PublicTimelineFlowTests.chooseServer(try XCTUnwrap(URL(string: address)), in: app)

        let settings = app.buttons["app-settings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 5))
        settings.tap()

        Self.assertAppSettings(in: app)
        XCTAssertFalse(app.buttons["customize-navigation"].exists)
    }

    static func assertAppSettings(in app: XCUIApplication) {
        XCTAssertTrue(app.navigationBars["App Settings"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["App Settings"].exists)
        for label in ["Appearance", "Motion"] {
            let control = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", label))
            XCTAssertTrue(control.firstMatch.exists, "App Settings is missing \(label)")
        }
        for button in [
            "switch-account", "Add Account", "Change Server", "Choose a Server", "Sign Out", "Account Settings",
            "Server Information", "About This Server", "Manage Accounts", "Writing",
        ] {
            XCTAssertFalse(app.buttons[button].exists, "unexpected control in App Settings: \(button)")
        }
        let account = NSPredicate(
            format: "identifier BEGINSWITH 'switch-to-' OR identifier BEGINSWITH 'settings-account-'")
        XCTAssertFalse(app.buttons.matching(account).firstMatch.exists)
        XCTAssertFalse(app.staticTexts["Server Information"].exists)
    }
}
