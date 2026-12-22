import Domain
import Foundation
import Testing

struct LanguageNamesTests {
    @Test func aNewPostTakesTheChosenLanguageOrTheFirstOfTheDevice() {
        #expect(LanguageNames.forNewPosts("fr", device: ["ja-JP"]) == "fr")
        #expect(LanguageNames.forNewPosts("de", "fr", device: ["ja-JP"]) == "de")
        for none in [nil, "", " ", "und", "UND"] {
            #expect(LanguageNames.forNewPosts(none, device: ["ja-JP", "en-US"]) == "ja")
            #expect(LanguageNames.forNewPosts(none, "fr", device: ["ja-JP"]) == "fr")
        }
    }

    @Test(arguments: [
        ("ja-JP", "ja"), ("en_GB", "en"), ("zh-Hans-CN", "zh-Hans"), ("zh-Hant-TW", "zh-Hant"),
        ("zh-TW", "zh-Hant"), ("zh-HK", "zh-Hant"), ("zh-CN", "zh-Hans"),
        ("he-IL", "he"), ("iw-IL", "he"), ("id-ID", "id"), ("in-ID", "id"),
    ])
    func theLanguageOfTheDeviceIsTheTagThatPostsUse(identifier: String, tag: String) {
        #expect(LanguageNames.forNewPosts(nil, device: [identifier]) == tag)
    }

    @Test(arguments: ["", "  ", "und", "UND", "mul", "und-Latn", "mul_JP"])
    func aTagThatNamesNoLanguageIsSaidInWords(tag: String) {
        #expect(LanguageNames.name(of: tag) == "Unknown language")
        #expect(LanguageNames.name(of: tag, in: Locale(identifier: "en")) == "Unknown language")
        #expect(LanguageNames.tag(for: tag) == nil)
    }

    @Test func aLanguageIsNamedAndTheListHasNoTagWithoutOne() {
        #expect(LanguageNames.name(of: "ja", in: Locale(identifier: "en")) == "Japanese")
        #expect(LanguageNames.all.allSatisfy(LanguageNames.isKnown))
    }

    @Test func storedDefaultsAndDraftsWithoutALanguageTakeThatOfTheDevice() throws {
        let device = LanguageNames.forNewPosts(nil)
        for none in ["", "und"] {
            let stored = try JSONDecoder().decode(
                PostingDefaults.self,
                from: JSONEncoder().encode(PostingDefaults(visibility: .public, language: none)))
            var draft = PostDraft()
            draft.language = none
            #expect(draft.shownLanguage(stored) == device)
            #expect(draft.shownLanguage(PostingDefaults(visibility: .public, language: "fr")) == "fr")
            #expect(draft.language == none)
            draft.apply(stored)
            #expect(draft.language == device)
        }
    }

    @Test func anEditedArticleKeepsHavingNoLanguage() {
        var draft = PostDraft()
        draft.editingArticleID = "article"
        draft.language = "und"
        let defaults = PostingDefaults(visibility: .public, language: "fr")
        #expect(draft.shownLanguage(defaults) == nil)
        draft.settleLanguage(defaults)
        #expect(draft.language == "und")
        draft.language = "de"
        draft.settleLanguage(defaults)
        #expect(draft.language == "de")
    }

    @Test func theRoomPostTakesTheLanguageOfOtherNewPosts() {
        var account = SignedInAccount(
            origin: URL(string: "https://example.org")!, accountID: "1", username: "yuki", displayName: "Yuki")
        #expect(RoomOptions(startedBy: account).postLanguage == LanguageNames.forNewPosts(nil))
        account.postingDefaults = PostingDefaults(visibility: .public, language: "fr")
        #expect(RoomOptions(startedBy: account).postLanguage == "fr")
    }

    @Test func aFilterByLanguageLetsPostsWithoutOnePass() {
        let options = DisplayOptions(languages: ["ja"])
        for none in [nil, "", "und"] { #expect(options.accepts(none)) }
        #expect(options.accepts("ja"))
        #expect(!options.accepts("en"))
    }
}
