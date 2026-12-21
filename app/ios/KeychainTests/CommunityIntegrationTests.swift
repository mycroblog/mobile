import API
import AppData
import Domain
import Foundation
import XCTest

extension AccountIntegrationTests {
    func testManageListsAndKeywordFilters() async throws {
        let manager = manager()
        let (account, _) = try await signedIn(to: manager, person: "layla")
        let service = try XCTUnwrap(manager.social(for: account)).service
        let name = "Read \(UUID().uuidString)"
        try await service.updateCommunity(.saveList(id: nil, name: name), key: UUID().uuidString)
        let lists = try await service.lists()
        let list = try XCTUnwrap(lists.first { $0.name == name })
        do {
            let timeline = try await service.page(.list(list.id), cursor: nil)
            XCTAssertTrue(timeline.entries.isEmpty)
            let members = try await service.page(.members(list.id), cursor: nil)
            XCTAssertTrue(members.entries.isEmpty)
            try await service.updateCommunity(.saveList(id: list.id, name: "Edited"), key: UUID().uuidString)
        } catch {
            try? await service.updateCommunity(.deleteList(list.id), key: UUID().uuidString)
            throw error
        }
        try await service.updateCommunity(.deleteList(list.id), key: UUID().uuidString)
        var rule = KeywordRule()
        rule.title = name
        rule.words = [.init(text: UUID().uuidString, whole: true)]
        try await service.updateCommunity(.saveFilter(rule), key: UUID().uuidString)
        let filters = try await service.filters()
        let created = try XCTUnwrap(filters.first { $0.title == name })
        XCTAssertEqual(created.words.first?.text, rule.words.first?.text)
        XCTAssertEqual(created.contexts, rule.contexts)
        try await service.updateCommunity(.deleteFilter(created.id), key: UUID().uuidString)
        _ = try await service.requests(.notifications, cursor: nil)
        _ = try await service.requests(.interaction(nil), cursor: nil)
        _ = try await service.reports(cursor: nil)
        _ = try await service.announcements()
        _ = try await service.followedTags()
    }
}
