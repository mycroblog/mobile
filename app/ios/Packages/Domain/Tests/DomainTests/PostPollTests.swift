import Domain
import Foundation
import Testing

struct PostPollTests {
    private func poll(_ votes: [Int?], multiple: Bool = false, total: Int, voters: Int? = nil, end: Date? = nil)
        -> PostPoll
    {
        var poll = PostPoll(
            id: "poll", options: votes.map { .init(title: "Option", votes: $0) }, multiple: multiple, voted: false,
            ownVotes: [], expired: false, expiresAt: end, votes: total)
        poll.voters = voters
        return poll
    }

    @Test func sharesCountVotersWhereSeveralChoicesAreAllowed() {
        #expect(poll([3, 1], total: 4).share(of: 0) == 0.75)
        #expect(poll([4, 2], multiple: true, total: 6, voters: 4).share(of: 0) == 1)
        #expect(poll([3, 3], multiple: true, total: 6).share(of: 1) == 0.5)
        #expect(poll([0, 0], total: 0).share(of: 0) == 0)
        #expect(poll([nil, nil], total: 5).share(of: 0) == nil)
        #expect(poll([1], total: 1).share(of: 3) == nil)
    }

    @Test func aPollTakesVotesUntilItCloses() {
        let end = Date(timeIntervalSince1970: 100)
        #expect(poll([0, 0], total: 0, end: end).isOpen(now: end.addingTimeInterval(-1)))
        #expect(!poll([0, 0], total: 0, end: end).isOpen(now: end))
        #expect(poll([0, 0], total: 0, end: end).isClosed(now: end))
    }
}
