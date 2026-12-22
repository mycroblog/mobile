import XCTest

extension AccountsFlowTests {
    func testToolbarSwitchesAccountsWithoutLeavingHome() async throws {
        let first = try await account("yuki")
        let second = try await account("sam")
        let app = launch(signedInAs: [first, second])
        openDestination("Home", in: app)
        assertShowing(first, in: app)
        app.buttons["switch-account"].tap()
        let selected = row(of: first, in: app)
        XCTAssertTrue(selected.waitForExistence(timeout: 5))
        XCTAssertTrue(selected.isSelected)
        XCTAssertTrue(app.buttons["Add Account or Server"].exists)
        XCTAssertFalse(app.buttons["Manage Accounts"].exists)
        let active = row(of: second, in: app)
        active.tap()
        XCTAssertTrue(selected.waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 10))
        assertShowing(second, in: app)
        app.buttons["switch-account"].tap()
        XCTAssertTrue(active.waitForExistence(timeout: 5))
        XCTAssertTrue(active.isSelected)
        XCTAssertFalse(selected.isSelected)
        cancelAccountSwitch(in: app)
        assertShowing(second, in: app)

        app.buttons["switch-account"].tap()
        let addAccount = app.buttons["Add Account or Server"]
        XCTAssertTrue(addAccount.waitForExistence(timeout: 5))
        addAccount.tap()
        let scan = app.buttons["Scan QR Code"]
        XCTAssertTrue(scan.waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        XCTAssertTrue(scan.waitForNonExistence(timeout: 5))
        assertShowing(second, in: app)
    }

    func testProfileSettingsBelongToTheSelectedAccountAndStayOutOfAppSettings() async throws {
        let first = try await account("yuki")
        let second = try await account("sam")
        let app = launch(signedInAs: [first, second])
        openDestination("Home", in: app)
        MoreFlowTests.openAppSettings(in: app)
        MoreFlowTests.assertAppSettings(in: app)
        XCTAssertTrue(app.buttons["customize-navigation"].exists)
        app.buttons["Done"].tap()
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 5))

        for (current, other) in [(first, second), (second, first)] {
            if current.address == second.address { show(second, in: app) }
            openDestination("Profile", in: app)
            let settings = app.buttons["Account Settings"]
            XCTAssertTrue(settings.waitForExistence(timeout: 10))
            settings.tap()
            let title = app.navigationBars["Account Settings"]
            XCTAssertTrue(title.waitForExistence(timeout: 5))
            XCTAssertTrue(app.staticTexts[current.address].waitForExistence(timeout: 5))
            XCTAssertFalse(app.staticTexts[other.address].exists)
            XCTAssertTrue(app.buttons["Writing"].exists)
            XCTAssertFalse(app.buttons["customize-navigation"].exists)
            XCTAssertFalse(app.buttons["switch-account"].exists)
            XCTAssertFalse(row(of: other, in: app).exists)
            title.buttons["BackButton"].tap()
            XCTAssertTrue(settings.waitForExistence(timeout: 5))
        }
    }
}
