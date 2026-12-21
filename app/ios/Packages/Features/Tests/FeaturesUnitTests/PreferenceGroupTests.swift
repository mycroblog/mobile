import Domain
import Testing

@testable import Features

@MainActor
struct PreferenceGroupTests {
    @Test func publishingRowsBelongToOnePurpose() {
        let targets = [
            "reply", "announce", "quote", "visibility", "language", "languages", "alt", "insert", "cards", "zone",
            "locale",
        ]
        #expect(targets.filter { PreferenceGroup.group(for: $0) == .reading } == ["languages", "insert", "cards"])
        #expect(targets.filter { PreferenceGroup.group(for: $0) == .language } == ["zone", "locale"])
        let writing = targets.filter { PreferenceGroup.group(for: $0) == .writing }
        #expect(writing.filter { PreferenceGroup.isInteraction($0) } == ["reply", "announce", "quote"])
        #expect(writing.filter { !PreferenceGroup.isInteraction($0) } == ["visibility", "language", "alt"])
    }

    @Test func fixedAndDestructiveActionsCannotBeToggled() {
        let fixed = AccountItem("Delivery", "On", "security/email")
        let invitation = AccountItem("Invite", "Active", "123", [.revoke])
        #expect(fixed.switchValue == nil)
        #expect(invitation.switchAction == nil)
        #expect(fixed.change(to: false) == nil)
        #expect(invitation.change(to: false) == nil)
    }

    @Test func unchangedControlsDoNotSendWrites() {
        let show = AccountItem("Show", "Off", "insert", [.enable])
        let hide = AccountItem("Badge", "", "role", [.hide])
        #expect(show.switchValue == false)
        #expect(show.change(to: false) == nil)
        #expect(show.change(to: true) == .enable)
        #expect(hide.switchValue == true)
        #expect(hide.change(to: true) == nil)
        #expect(hide.change(to: false) == .hide)
    }

    @Test func serverContentDoesNotBecomeAStringKey() {
        let account = AccountItem("Reading", "Public", "visibility")
        #expect(account.labelKey(in: .badges) == nil)
        #expect(account.labelKey(in: .supporters) == nil)
        #expect(account.labelKey(in: .publishing) == "Default visibility")
        let server = AccountItem("Terms")
        #expect(server.labelKey(in: .about) == nil)
        #expect(
            AccountItem("Terms", "https://one.example/terms", "https://one.example/terms").labelKey(in: .about)
                == "Terms")
        #expect(AccountItem("x", "", "follow_request/email").labelKey(in: .delivery) == "Follow requests")
        #expect(account.choiceKeys("unknown") == nil)
    }

    @Test func interactionPickerRetainsApprovalAndRawValues() {
        let value = "followers · approve everyone"
        let choice = AccountItem("Replies", value, "reply", [.choose], choices: [value])
        #expect(choice.choiceKeys(value) == ["Followers", "Everyone"])
        #expect(choice.choices == [value])
    }
}
