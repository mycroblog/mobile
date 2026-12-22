import Domain
import Foundation
import Testing

@MainActor
struct ShareInputTests {
    private func account(_ host: String) -> SignedInAccount {
        SignedInAccount(
            origin: URL(string: "https://\(host)")!, accountID: "1", username: "yuki", displayName: "Yuki")
    }

    @Test func sharingAcrossServersRequiresAnExplicitChoice() throws {
        let first = account("a.example")
        let second = account("b.example")
        var input = ShareInput(accounts: [first, second])
        #expect(throws: ShareInput.Failure.unsupported) { try input.add(text: "Bad\0data") }
        try input.add(text: "Shared text")
        #expect(input.account == nil)
        #expect(!input.canPost)
        input.accountID = second.id
        #expect(input.canPost)
        #expect(input.account == second)
        input.accountID = "unknown"
        #expect(!input.canPost)
    }

    @Test func switchingAccountsAppliesOnlyThatServersDefaults() throws {
        var first = account("a.example")
        first.postingDefaults = PostingDefaults(visibility: .public, language: "fr")
        var second = account("b.example")
        second.postingDefaults = PostingDefaults(visibility: .private, language: "de", requireDescription: true)
        var input = ShareInput(accounts: [first, second])
        input.accountID = first.id
        try input.add(text: "https://a.example/share?text=example")
        #expect(input.sharedLink?.text == "example")
        #expect(input.draft.language == "fr")
        input.accountID = second.id
        #expect(input.sharedLink == nil)
        #expect(input.draft.language == "de")
        #expect(input.draft.visibility == .private)
        input.draft.media = [DraftMedia(id: "file", name: "photo.jpg", mimeType: "image/jpeg")]
        #expect(!input.canPost)
        input.draft.media[0].description = "A photo"
        #expect(input.canPost)
    }

    @Test func aSharedPostTakesTheLanguageOfTheDeviceUntilOneIsChosen() {
        let device = LanguageNames.forNewPosts(nil)
        var first = account("a.example")
        first.postingDefaults = PostingDefaults(visibility: .public, language: "und")
        var second = account("b.example")
        second.postingDefaults = PostingDefaults(visibility: .public, language: "fr")
        #expect(ShareInput(accounts: [account("c.example")]).draft.language == device)
        var input = ShareInput(accounts: [first, second])
        #expect(input.draft.language == device)
        input.accountID = first.id
        #expect(input.draft.language == device)
        input.accountID = second.id
        #expect(input.draft.language == "fr")
        input.draft.language = "de"
        input.accountID = first.id
        #expect(input.draft.language == "de")
    }

    @Test func aPhotoNeedsNoCaptionButAnActiveAccount() throws {
        var expired = account("a.example")
        expired.needsSignIn = true
        let active = account("b.example")
        var input = ShareInput(accounts: [expired, active])
        #expect(input.account == active)
        let photo = DraftMedia(id: "copy", name: "file.JPG", mimeType: "image/jpeg")
        input.draft.media = [photo]
        try input.add(text: "   \n")
        #expect(input.canPost)
        input.draft.media = []
        #expect(input.obstacle == .empty)
        input.draft.media = [photo]
        input.draft.media = Array(repeating: photo, count: 5)
        #expect(!input.canPost)
        #expect(ShareInput(accounts: [expired]).account == nil)
    }

    @Test func whatKeepsAPostFromBeingSentIsNamed() throws {
        var writer = account("a.example")
        writer.postingDefaults = PostingDefaults(visibility: .public, limit: 10)
        var input = ShareInput(accounts: [writer, account("b.example")])
        try input.add(text: "0123456")
        #expect(input.obstacle == .account && input.remaining == nil)
        input.accountID = writer.id
        #expect(input.obstacle == nil && input.remaining == 3)
        input.draft.spoilerText = "1234"
        #expect(input.obstacle == .tooLong && input.remaining == -1)
        input.draft.spoilerText = ""
        input.draft.visibility = .direct
        #expect(input.obstacle == .recipient)
        input.draft.text = "@aki hey"
        #expect(input.obstacle == nil)
    }

    @Test func linksArePlainTextAndAppearOnce() throws {
        var input = ShareInput(accounts: [account("example.org")])
        let link = URL(string: "https://example.org/a?q=1#part")!
        try input.add(text: "A link\n\(link.absoluteString)")
        try input.add(link: link)
        try input.add(link: URL(string: "http://localhost:8791/b")!)
        #expect(input.draft.text == "A link\nhttps://example.org/a?q=1#part\nhttp://localhost:8791/b")
        #expect(input.canPost)
    }

    @Test(arguments: ["file:///private/file.jpg", "custom:send", "https://user:pw@my.example", "https:/broken"])
    func aURLAttachmentCannotSupplyAFileOrCredentials(_ address: String) {
        var input = ShareInput(accounts: [account("example.org")])
        #expect(throws: ShareInput.Failure.self) { try input.add(link: URL(string: address)!) }
        #expect(input.draft.text.isEmpty)
    }

    @Test func theStagingBudgetCoversAllFilesAndCannotOverflow() throws {
        let limit = 512 * 1024 * 1024
        let first = try ShareInput.totalBytes(staged: 0, adding: 300 * 1024 * 1024)
        #expect(try ShareInput.totalBytes(staged: first, adding: limit - first) == limit)
        #expect(throws: ShareInput.Failure.tooLarge) {
            try ShareInput.totalBytes(staged: first, adding: limit - first + 1)
        }
        #expect(throws: ShareInput.Failure.tooLarge) { try ShareInput.totalBytes(staged: first, adding: Int.max) }
        #expect(throws: ShareInput.Failure.unsupported) { try ShareInput.totalBytes(staged: 0, adding: 0) }
    }

    @Test func mediaTypesAreLimitedToUploadFormats() throws {
        #expect(try ShareInput.mimeType(forFileExtension: "JPEG") == "image/jpeg")
        #expect(try ShareInput.mimeType(forFileExtension: "m4a") == "audio/mp4")
        #expect(try ShareInput.mimeType(forFileExtension: "MOV") == "video/quicktime")
        #expect(throws: ShareInput.Failure.self) { try ShareInput.mimeType(forFileExtension: "pdf") }
    }
}
