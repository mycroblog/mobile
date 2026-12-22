import Domain
import Foundation
import Testing

/// Both apps subscribe to the same notification types in the same groups (shared/fixtures/web-push/alerts.json).
struct PushTopicTests {
    private struct Fixture: Decodable {
        struct Topic: Decodable, Equatable {
            let id: String
            let types: [String]
        }
        let topics: [Topic]
        let later: [String]
    }

    @Test func theTopicsAreTheSharedOnes() throws {
        let fixture = try SharedFixture.decode(Fixture.self, from: "web-push/alerts.json")
        let topics = PushTopic.allCases.map { Fixture.Topic(id: $0.rawValue, types: $0.kinds.map(\.rawValue)) }
        #expect(topics == fixture.topics)
        let types = topics.flatMap(\.types)
        #expect(types.count <= 128 && Set(types).count == types.count)
        #expect(PushTopic.later.map(\.rawValue) == fixture.later)
        #expect(types.count - fixture.later.count == 32)
    }

    @Test func aMutedTopicLeavesItsTypesOut() {
        let suite = "PushTopicTests." + UUID().uuidString
        let topics = PushTopics(suiteName: suite)
        defer { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }
        #expect(topics.muted.isEmpty && topics.alerts.contains("event_reminder"))
        topics.mute(.events, true)
        #expect(topics.muted == [.events])
        #expect(!topics.alerts.contains("event_reminder") && topics.alerts.contains("mention"))
        topics.mute(.events, false)
        #expect(topics.muted.isEmpty)
    }
}
