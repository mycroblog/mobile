import API
import Domain
import Foundation
import Synchronization
import Testing

@testable import AppData

/// The number on the app icon while the app runs.
struct UnreadBadgeTests {
    /// What the server counts, who is signed in, and what the icon was told.
    private final class World: Sendable {
        let accounts = Mutex<[SignedInAccount]>([])
        let server = Mutex<[String: Int]>([:])
        let asked = Mutex<[String]>([])
        let icon = Mutex<Int?>(nil)
        let each = Mutex<[ReaderContext: Int]>([:])
        let folder = FileManager.default.temporaryDirectory.appending(path: "Badge-\(UUID().uuidString)")
        var counts: UnreadCounts { UnreadCounts(directory: folder) }

        func badge() -> UnreadBadge {
            UnreadBadge(
                accounts: { self.accounts.withLock { $0 } },
                count: { account in
                    self.asked.withLock { $0.append(account.accountID) }
                    guard let count = self.server.withLock({ $0[account.accountID] }) else {
                        throw URLError(.notConnectedToInternet)
                    }
                    return count
                },
                counts: counts,
                show: { count, each in
                    self.icon.withLock { $0 = count }
                    self.each.withLock { $0 = each }
                })
        }

        deinit { try? FileManager.default.removeItem(at: folder) }
    }

    private let one = AccountDirectoryTests.account("one")
    private let two = AccountDirectoryTests.account("two")

    @Test func theAccountsThatNoWindowShowsAreReadFromTheServer() async throws {
        let world = World()
        world.accounts.withLock { $0 = [one, two] }
        world.server.withLock { $0 = ["one": 100, "two": 5] }
        let badge = world.badge()
        await badge.update([one.context: 2])
        #expect(world.icon.withLock { $0 } == 2)
        await badge.refresh()
        #expect(world.icon.withLock { $0 } == 7)
        #expect(world.asked.withLock { $0 } == ["two"])

        // Without an answer the last count stays.
        world.server.withLock { $0 = [:] }
        await badge.refresh()
        #expect(world.icon.withLock { $0 } == 7)

        // The window goes to the other account, and the first one keeps what it had.
        await badge.update([two.context: 1])
        #expect(world.icon.withLock { $0 } == 3)
    }

    @Test func aMessageAboutReadsElsewhereSetsTheNumber() async throws {
        let world = World()
        world.accounts.withLock { $0 = [one, two] }
        let badge = world.badge()
        await badge.update([one.context: 5])
        try world.counts.save(3, of: two)
        await badge.receive(1, of: two)
        #expect(world.icon.withLock { $0 } == 6)
        await badge.receive(0, of: one)
        #expect(world.icon.withLock { $0 } == 1)
        #expect(world.asked.withLock { $0 }.isEmpty)
    }

    @Test func comingBackSetsTheNumberThatAPushRaised() async throws {
        let world = World()
        world.accounts.withLock { $0 = [one] }
        let badge = world.badge()
        await badge.update([one.context: 0])
        try world.counts.add("n1", of: one)
        world.icon.withLock { $0 = world.counts.total(of: [one]) }
        #expect(world.icon.withLock { $0 } == 1)
        await badge.refresh()
        #expect(world.icon.withLock { $0 } == 0)
    }

    @Test func eachAccountIsToldApart() async throws {
        let world = World()
        var expired = AccountDirectoryTests.account("expired")
        expired.needsSignIn = true
        world.accounts.withLock { [expired] in $0 = [one, two, expired] }
        world.server.withLock { $0 = ["two": 5] }
        try world.counts.save(9, of: expired)
        let badge = world.badge()
        await badge.update([one.context: 2])
        #expect(world.each.withLock { $0 } == [one.context: 2])
        await badge.refresh()
        #expect(world.each.withLock { $0 } == [one.context: 2, two.context: 5])

        // The extension counts a push while the app is in front.
        try world.counts.add("n1", of: two)
        await badge.arrived()
        #expect(world.each.withLock { $0 } == [one.context: 2, two.context: 6])
        await badge.receive(0, of: two)
        #expect(world.each.withLock { $0 } == [one.context: 2, two.context: 0])
    }

    @Test func signingOutTakesTheAccountsPartAway() async throws {
        let world = World()
        world.accounts.withLock { $0 = [one, two] }
        world.server.withLock { $0 = ["one": 3, "two": 5] }
        let badge = world.badge()
        await badge.refresh()
        #expect(world.icon.withLock { $0 } == 8)
        world.accounts.withLock { $0 = [one] }
        await badge.refresh()
        #expect(world.icon.withLock { $0 } == 3)
        #expect(world.counts.total(of: [two]) == nil)
        world.accounts.withLock { $0 = [] }
        await badge.refresh()
        #expect(world.icon.withLock { $0 } == 0)
    }
}
