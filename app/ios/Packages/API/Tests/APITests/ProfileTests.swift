import API
import Domain
import Foundation
import Testing

struct ProfileTests {
    @Test func multipartEncodesOnePurposeAndAnOpaqueImage() throws {
        let data = Data([0, 1, 255, 0])
        let body = try APIClient.accountImageBody(data, mime: "image/jpeg", purpose: "header", boundary: "fixed")
        let text = String(decoding: body, as: UTF8.self)
        #expect(text.contains("name=\"purpose\"\r\n\r\nheader\r\n--fixed"))
        #expect(text.contains("Content-Type: image/jpeg\r\n\r\n"))
        #expect(body.contains(data))
        #expect(text.hasSuffix("\r\n--fixed--\r\n"))
        #expect(throws: TimelineLoadError.self) {
            try APIClient.accountImageBody(data, mime: "image/jpeg\r\n", purpose: "avatar", boundary: "fixed")
        }
    }

    @Test func partialChangePreservesFeedInheritanceAndUnchangedImages() {
        let original = ProfileDraft()
        var draft = original
        draft.indexable = true
        let request = draft.request(original)
        #expect(request.indexable == true)
        #expect(request.feedEnabled == nil)
        #expect(request.avatarMediaId == nil)
        #expect(request.fields == nil)
        draft.feed = false
        #expect(draft.request(original).feedEnabled == false)
    }

    @Test func replacementsAndLimits() {
        var original = ProfileDraft()
        original.domains = "example.org"
        original.fields = [.init("Website", "https://example.org")]
        var draft = ProfileDraft()
        #expect(draft.request(original).fields?.isEmpty == true)
        #expect(draft.request(original).attributionDomains == [])
        draft.domains = " example.org \n\n other.example "
        #expect(draft.websites == ["example.org", "other.example"])
        draft.name = String(repeating: "🌈", count: 30)
        #expect(draft.valid)
        draft.name += "X"
        #expect(!draft.valid)
        draft.name = ""
        draft.fields = Array(repeating: .init(), count: 5)
        #expect(!draft.valid)
    }
}
