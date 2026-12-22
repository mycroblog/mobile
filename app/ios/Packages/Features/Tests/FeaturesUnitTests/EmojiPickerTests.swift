import Domain
import Foundation
import Observation
import Testing

@testable import Features

/// The picker with every emoji of Unicode and thousands of a server's.
@MainActor @Suite(.serialized) struct EmojiPickerTests {
    nonisolated static let file = URL(filePath: #filePath)
        .deletingLastPathComponent()  // EmojiPickerTests.swift
        .deletingLastPathComponent()  // FeaturesUnitTests
        .deletingLastPathComponent()  // Tests
        .deletingLastPathComponent()  // Features
        .deletingLastPathComponent()  // Packages
        .deletingLastPathComponent()  // ios
        .deletingLastPathComponent()  // app
        .appending(path: "shared/emoji/emoji.json")

    static func library(japanese: Bool = true) throws -> EmojiLibrary {
        try EmojiLibrary(json: Data(contentsOf: file), japanese: japanese)
    }

    private struct Source: ServerEmojiSource {
        var items: [ComposerEmoji] = []
        func composerEmojis() async throws -> [ComposerEmoji] {
            if items.isEmpty { throw TimelineLoadError.unreachable }
            return items
        }
    }

    private static func emoji(_ name: String, _ aliases: [String] = [], in category: String? = nil) -> ComposerEmoji {
        ComposerEmoji(
            shortcode: name, aliases: aliases, category: category,
            image: URL(string: "https://example.org/\(name).gif"),
            staticImage: URL(string: "https://example.org/\(name).png"))
    }

    private static let many = (0..<5000).map { emoji("blob_\($0)", ["ブロブ\($0)", "party"], in: "Set \($0 / 500)") }

    private static func defaults() -> UserDefaults { UserDefaults(suiteName: "emoji-\(UUID())")! }

    // MARK: The data and its search

    @Test func theLibraryHoldsEveryGroupWithNamesInTheLanguageOfTheApp() throws {
        let japanese = try Self.library()
        #expect(japanese.groups.count == 9)
        #expect(japanese.emoji.count == 1923)
        #expect(japanese.groups.allSatisfy { EmojiCategory.group($0.id).title != "Flags" || $0.id == "flags" })
        let wave = try #require(japanese.place(of: "👋🏽"))
        #expect(japanese.emoji[wave].glyph == "👋")
        #expect(japanese.emoji[wave].name == "手を振る")
        #expect(try Self.library(japanese: false).emoji[wave].name == "waving hand")
    }

    @Test(arguments: [
        ("ネコ", "ねこ"), ("ﾈｺ", "ねこ"), ("ＣＡＴ", "cat"), ("ガ", "が"), ("ｶﾞ", "が"), ("👍🏽", "👍"), ("❤️", "❤"),
        (" :blob_Cat: ", "blob_cat"), ("::", ""),
    ])
    func aSearchPassesOverWidthCaseKanaAndTone(typed: String, folded: String) {
        #expect(EmojiIndex.query(typed) == folded)
    }

    @Test func wholeNamesComeFirstThenBeginningsThenTheRest() {
        let index = EmojiIndex([
            .init(names: ["concat"], keywords: []), .init(names: ["dog"], keywords: ["big cat", "cats"]),
            .init(names: ["cat face"], keywords: ["cat"]), .init(names: ["x", "cat"], keywords: []),
            .init(names: ["bird"], keywords: []),
        ])
        #expect(index.matches("cat") == [.name: [3], .beginningOfName: [2], .beginningOfKeyword: [1], .inside: [0]])
        #expect(index.matches("").isEmpty)
        #expect(EmojiIndex([]).matches("cat").isEmpty)
    }

    @Test func aMatchNeverSpansTwoNames() {
        let index = EmojiIndex([.init(names: ["ab", "cd"], keywords: ["ef"]), .init(names: ["gh"], keywords: [])])
        for query in ["bc", "de", "fg"] { #expect(index.matches(query).isEmpty) }
    }

    @Test func bothLanguagesFindAnEmojiWhateverTheAppSpeaks() async throws {
        let library = try Self.library(japanese: false)
        for query in ["りんご", "リンゴ", "red apple", "🍎"] {
            let refs = await EmojiPickerModel.results(for: EmojiIndex.query(query), in: library, and: .empty)
            let first = try #require(refs.first, "\(query)")
            guard case .unicode(let place) = first else { return #expect(Bool(false)) }
            #expect(["🍎", "🍏"].contains(library.emoji[place].glyph), "\(query)")
        }
    }

    @Test func theServersEmojiComeFirstWithinARank() async throws {
        let library = try Self.library(japanese: false)
        let book = ServerEmojiBook([Self.emoji("my_dog"), Self.emoji("dog"), Self.emoji("dogs")])
        let refs = await EmojiPickerModel.results(for: "dog", in: library, and: book)
        let dog = try #require(library.place(of: "🐕"))
        #expect(refs.first == .server(1))
        let unicode = try #require(refs.firstIndex(of: .unicode(dog)))
        #expect(unicode < refs.firstIndex(of: .server(2))!)
        #expect(refs.firstIndex(of: .server(2))! < refs.firstIndex(of: .server(0))!)
    }

    /// The limits are far above what it takes, for a busy machine and code that is not optimized.
    @Test func thousandsOfEmojiAreReadAndSearchedInTime() async throws {
        let clock = ContinuousClock()
        var library: EmojiLibrary?
        let reading = try clock.measure { library = try Self.library() }
        var book = ServerEmojiBook.empty
        let sorting = clock.measure { book = ServerEmojiBook(Self.many) }
        var longest = Duration.zero
        for query in ["a", "e", "ねこ", "blob_4", "party", "nothing like it", "顔"] {
            let start = clock.now
            _ = await EmojiPickerModel.results(for: query, in: library, and: book)
            longest = max(longest, clock.now - start)
        }
        print("emoji: read \(reading), server's 5,000 \(sorting), longest search \(longest)")
        #expect(reading < .seconds(5))
        #expect(sorting < .seconds(5))
        #expect(longest < .milliseconds(300))
    }

    // MARK: Frequently used

    @Test func aNewChoiceCountsMoreThanAnOldOne() {
        let start = Date(timeIntervalSince1970: 0)
        var uses = EmojiUses()
        for _ in 0..<3 { uses.add("🍎", at: start) }
        uses.add("🍊", at: start.addingTimeInterval(EmojiUses.halfLife))
        #expect(uses.ranked(at: start.addingTimeInterval(EmojiUses.halfLife)) == ["🍎", "🍊"])
        uses.add(":blob:", at: start.addingTimeInterval(2 * EmojiUses.halfLife))
        #expect(uses.ranked(at: start.addingTimeInterval(2 * EmojiUses.halfLife)) == [":blob:", "🍎", "🍊"])
    }

    @Test func theFrequentlyUsedAreKeptByAccountAndForgotten() {
        let defaults = Self.defaults()
        let mine = FrequentEmoji(key: "me", defaults: defaults)
        #expect(mine.values().isEmpty)
        mine.add("🍎")
        for number in 0..<150 { mine.add("\(number)") }
        #expect(mine.values().count == 32)
        #expect(FrequentEmoji(key: "me", defaults: defaults).values() == mine.values())
        #expect(FrequentEmoji(key: "you", defaults: defaults).values().isEmpty)
        mine.forget()
        #expect(FrequentEmoji(key: "me", defaults: defaults).values().isEmpty)
    }

    // MARK: The model

    private func opened(_ source: Source, _ frequent: FrequentEmoji? = nil) async throws -> EmojiPickerModel {
        let library = try Self.library(japanese: false)
        let model = EmojiPickerModel(
            catalog: EmojiCatalog(frequent: frequent ?? FrequentEmoji(key: nil)), announce: { _ in })
        await model.open(from: source, library: Task { library })
        return model
    }

    @Test func theSectionsAreTheUsedTheServersAndThoseOfUnicode() async throws {
        let model = try await opened(
            Source(items: [
                Self.emoji("z", in: "B"), Self.emoji("y", in: "A"), Self.emoji("x"), Self.emoji("w", in: ""),
            ]))
        #expect(
            model.page.sections.prefix(5).map(\.title) == [
                "Frequently Used", "Server Emoji", "A", "B", "Smileys & Emotion",
            ])
        #expect(model.page.sections[1].refs == [.server(2), .server(3)])
        #expect(model.page.sections.count == 13)
        #expect(model.categories.count == 11)
        #expect(model.page.sections[0].refs.count == 8)
    }

    @Test func aServerWithoutEmojiHasNoSection() async throws {
        let catalog = EmojiCatalog()
        let library = try Self.library()
        struct None: ServerEmojiSource { func composerEmojis() async throws -> [ComposerEmoji] { [] } }
        let model = EmojiPickerModel(catalog: catalog, announce: { _ in })
        await model.open(from: None(), library: Task { library })
        #expect(!model.categories.contains(.server))
        #expect(model.categories.count == 10)
    }

    @Test func aFailureLeavesTheRestAndCanBeTriedAgain() async throws {
        let model = try await opened(Source())
        #expect(model.page.sections[1].failed)
        #expect(model.page.sections.count == 11)
        await model.load(from: Source(items: [Self.emoji("x")]))
        #expect(!model.page.sections[1].failed)
        #expect(model.page.sections[1].refs == [.server(0)])
    }

    @Test func theFrequentlyUsedKeepTheirOrderWhileThePickerIsOpen() async throws {
        let frequent = FrequentEmoji(key: nil)
        frequent.add("🍎")
        frequent.add(":x:")
        frequent.add(":gone:")
        let source = Source(items: [Self.emoji("x")])
        let model = try await opened(source, frequent)
        let shown = model.page.sections[0].refs
        let glyphs = shown.map { model.face($0, in: model.page.sections[0], tone: .none).identifier }
        #expect(
            glyphs == [":x:", "🍎", "👍", "❤️", "😂", "🎉", "🙏", "🔥"].map { "quick-reaction-" + $0 },
            "The usual ones fill the row behind those that were chosen")
        #expect(model.choose(shown[1]) == "🍎")
        #expect(model.page.sections[0].refs == shown)
        #expect(frequent.values().first == "🍎")
    }

    @Test func aToneChangesWhatIsShownAndInsertedButNotWhatIsCounted() async throws {
        let frequent = FrequentEmoji(key: nil)
        let model = try await opened(Source(), frequent)
        model.tone = .medium
        let section = model.page.sections[0]
        let thumb = section.refs[0]
        let face = model.face(thumb, in: section, tone: model.tone)
        #expect(face.picture == .glyph("👍🏽"))
        #expect(face.identifier == "quick-reaction-👍")
        #expect(model.choose(thumb) == "👍🏽")
        #expect(model.tones(of: thumb).map(\.glyph) == ["👍", "👍🏻", "👍🏼", "👍🏽", "👍🏾", "👍🏿"])
        #expect(model.choose(thumb, tone: .dark) == "👍🏿")
        #expect(model.tone == .medium)
        #expect(model.tones(of: section.refs[1]).isEmpty)
        #expect(frequent.values() == ["👍"])
    }

    @Test func onlyEmojiWithTonesAreDrawnAgainForAnotherTone() async throws {
        let model = try await opened(Source(items: Self.many))
        let face = { (section: EmojiSection, ref: EmojiRef, tone: EmojiTone) in model.face(ref, in: section, tone: tone)
        }
        for section in model.page.sections {
            for ref in section.refs {
                #expect((face(section, ref, .none) == face(section, ref, .dark)) == model.tones(of: ref).isEmpty)
            }
        }
    }

    @Test func theNewestSearchWinsAndItsEndShowsAllAgain() async throws {
        let model = try await opened(Source(items: [Self.emoji("dog"), Self.emoji("cat")]))
        model.go(to: .group("flags"))
        #expect(model.current == .group("flags"))
        model.query = "do"
        model.query = "cat"
        await soon { model.page.isSearch }
        #expect(model.page.sections.count == 1)
        #expect(model.page.sections[0].refs.first == .server(1))
        #expect(!model.page.sections[0].refs.contains(.server(0)))
        model.query = " "
        #expect(!model.page.isSearch)
        #expect(model.page.sections.count == 11)
        #expect(model.current == .frequent)
    }

    @Test func aScrollTellsOnlyTheRowAndTheHeading() async throws {
        final class Told { var changes: [String] = [] }
        let model = try await opened(Source(items: Self.many))
        let told = Told()
        func watch(_ name: String, _ read: () -> Void) {
            withObservationTracking(read) { MainActor.assumeIsolated { told.changes.append(name) } }
        }
        watch("grid") { _ = (model.page.serial, model.tone, model.jump, model.categories) }
        watch("row") { _ = model.current }
        model.see(section: 0)
        #expect(told.changes.isEmpty)
        model.see(section: 3)
        #expect(told.changes == ["row"])
        #expect(model.heading == "Set 2")
    }

    // MARK: The grid

    private static let phone = CGSize(width: 390, height: 600)

    private static func plan(_ page: EmojiPage, width: CGFloat = phone.width) -> EmojiGridPlan {
        EmojiGridPlan(width: width, shelves: page.shelves, side: 46, header: 32, scale: 3)
    }

    private static func cells(of plan: EmojiGridPlan, in rect: CGRect) -> [IndexPath] {
        plan.sections(in: rect).flatMap { section in
            plan.items(of: section, in: rect).map { IndexPath(indexes: [section, $0]) }
        }
    }

    @Test func onlyTheCellsInViewExistWhereverTheGridIs() async throws {
        let model = try await opened(Source(items: Self.many))
        let plan = Self.plan(model.page)
        let all: Int = model.page.sections.map(\.refs.count).reduce(0, +)
        #expect(all == 6931)
        #expect(plan.columns == 8)
        var most = 0
        for y in stride(from: 0, to: plan.height, by: 97) {
            let seen = CGRect(origin: CGPoint(x: 0, y: y), size: Self.phone)
            let cells = Self.cells(of: plan, in: seen)
            most = max(most, cells.count)
            #expect(cells.allSatisfy { plan.frame(of: $0[1], in: $0[0]).intersects(seen) })
        }
        print("emoji: at most \(most) cells of \(all) in view")
        // 600 points hold 13 rows of 46, and parts of two more.
        #expect(most <= 120)
        // One row further, one row of cells comes in.
        let old = Set(Self.cells(of: plan, in: CGRect(origin: .zero, size: Self.phone)))
        let new = Set(Self.cells(of: plan, in: CGRect(origin: CGPoint(x: 0, y: 46), size: Self.phone)))
        #expect(new.subtracting(old).count <= 8)
    }

    @Test func thePlanFindsEveryCellOnce() {
        let plan = EmojiGridPlan(
            width: 390,
            shelves: [.init(count: 9, titled: false), .init(count: 0, titled: true), .init(count: 17, titled: true)],
            side: 46, header: 32, scale: 3)
        let cells = Self.cells(of: plan, in: CGRect(x: 0, y: -1e6, width: 390, height: 2e6))
        #expect(cells.count == 26)
        #expect(plan.height == 294)
        #expect(cells.allSatisfy { plan.frame(of: $0[1], in: $0[0]).maxX <= 390 })
        #expect(plan.headerFrame(of: 0) == nil)
        #expect(plan.headerFrame(of: 1)?.minY == 92)
        #expect(plan.headerFrame(of: 2)?.minY == 124)
    }

    @Test func aJumpLandsOnItsSectionAndMarksIt() async throws {
        let model = try await opened(Source(items: Self.many))
        let plan = Self.plan(model.page)
        for section in model.page.sections.indices.dropLast() {
            let offset = plan.offset(of: section, height: Self.phone.height)
            #expect(plan.current(offset: offset, height: Self.phone.height) == section)
            #expect(plan.section(at: offset) == section)
        }
        // The mark changes when the next heading passes the upper tenth.
        let next = plan.offset(of: 5, height: Self.phone.height)
        #expect(plan.current(offset: next - 61, height: 600) == 4)
        #expect(plan.current(offset: next - 60, height: 600) == 5)
        #expect(plan.offset(of: 3, height: 1e7) == 0)
    }

    @Test func whatIsReadStaysInPlaceWhenTheServersEmojiCome() async throws {
        let before = try await opened(Source())
        let after = try await opened(Source(items: Self.many))
        let old = Self.plan(before.page)
        let new = Self.plan(after.page)
        let animals = try #require(before.page.sections.firstIndex { $0.category == .group("animals-nature") })
        let same = try #require(after.page.place(of: before.page.sections[animals]))
        let start = old.offset(of: animals, height: 600)
        for inside in [0, 10, 32, 100] as [CGFloat] {
            let kept = new.offset(keeping: start + inside, of: animals, in: old, as: same)
            #expect(abs(kept - new.offset(of: same, height: 600) - inside) < 0.01)
        }
    }

    // MARK: The pictures

    @Test func aFlingAsksForAHandfulOfPictures() async throws {
        let model = try await opened(Source(items: Self.many))
        let plan = Self.plan(model.page)
        let asked = Tally()
        let queue = PictureQueue<IndexPath, Int>(limit: 6) { _ in
            asked.add()
            try? await Task.sleep(for: .milliseconds(20))
            return 1
        }
        var pace = ScrollPace()
        var tickets: [IndexPath: PictureQueue<IndexPath, Int>.Ticket] = [:]
        var passed = Set<IndexPath>()
        // Two seconds through all of the server's, slower and slower.
        var offset: CGFloat = 0
        var speed: CGFloat = 400
        for frame in 0..<120 {
            offset += speed
            speed *= 0.985
            queue.paused = pace.isHasty(at: offset, height: 600, time: Double(frame) / 60)
            let seen = Set(Self.cells(of: plan, in: CGRect(origin: CGPoint(x: 0, y: offset), size: Self.phone)))
            for path in tickets.keys where !seen.contains(path) {
                if let ticket = tickets.removeValue(forKey: path) { queue.leave(ticket) }
            }
            for path in seen where tickets[path] == nil {
                passed.insert(path)
                tickets[path] = queue.ask(for: path) { _ in }
            }
            await Task.yield()
        }
        #expect(passed.count > 2000)
        #expect(asked.count <= 8)
        queue.paused = false
        await soon { asked.count >= tickets.count }
        print(
            "emoji: a fling past \(passed.count) pictures started \(asked.count), \(tickets.count) of them in view at its end"
        )
        #expect(asked.count <= tickets.count + 8)
    }

    @Test func theLastAskedForComeFirstAndOnceEach() async throws {
        let gate = Gate()
        var made: [Int] = []
        let queue = PictureQueue<Int, Int>(limit: 1) { key in
            if key == 0 { await gate.pass() }
            return key
        }
        _ = queue.ask(for: 0) { _ in made.append(0) }
        _ = queue.ask(for: 1) { _ in made.append(1) }
        let gone = queue.ask(for: 2) { _ in made.append(2) }
        _ = queue.ask(for: 3) { _ in made.append(3) }
        _ = queue.ask(for: 3) { _ in made.append(3) }
        queue.leave(gone)
        gate.open()
        await soon { made.count == 4 }
        #expect(made == [0, 3, 3, 1])
    }

    // MARK: The server's list

    @Test func oneRequestServesEveryPickerOfAnAccount() async throws {
        let asked = Tally()
        struct Counting: ServerEmojiSource {
            let asked: Tally
            func composerEmojis() async throws -> [ComposerEmoji] {
                asked.add()
                return [ComposerEmoji(shortcode: "x", aliases: [], category: nil, image: nil)]
            }
        }
        let catalog = EmojiCatalog()
        let source = Counting(asked: asked)
        async let first: Void = catalog.load(from: source)
        async let second: Void = catalog.load(from: source)
        _ = await (first, second)
        await catalog.load(from: source)
        #expect(asked.count == 1)
        await catalog.load(from: source, now: .now.addingTimeInterval(3600))
        #expect(asked.count == 2)
    }
}

/// Waits for work off the main thread, up to ten seconds.
private func soon(_ condition: () -> Bool) async {
    for _ in 0..<1000 {
        if condition() { return }
        try? await Task.sleep(for: .milliseconds(10))
    }
    Issue.record("it did not happen")
}

/// A count that any thread may raise.
nonisolated final class Tally: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0
    var count: Int { lock.withLock { value } }
    func add() { lock.withLock { value += 1 } }
}
