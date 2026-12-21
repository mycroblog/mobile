import Domain
import Testing

struct ServerProfileTests {
    @Test func onlyPublicWebLinksCanBeOpenedFromTheProfile() {
        let terms = "https://server.example/terms"
        #expect(ServerProfile.webURL(terms)?.absoluteString == terms)
        for url in ["mycroblog://other.example/login", "file:///terms", "https://name@server.example", "/terms"] {
            #expect(ServerProfile.webURL(url) == nil)
        }
    }

    @Test func paymentSettingsDoNotCreateADirectoryEntry() {
        let metadata = ServerNavigation(
            bar: [], menu: [], voiceEnabled: false, supporters: .off, plansEnabled: true, tipsEnabled: true)
        #expect(metadata.supporterSections(signedIn: false).isEmpty)
        #expect(metadata.supporterSections(signedIn: true).isEmpty)
    }
}
