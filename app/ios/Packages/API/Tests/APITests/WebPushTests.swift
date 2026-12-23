import API
import Foundation
import Testing

struct WebPushTests {
    private struct Fixture: Decodable {
        let p256dh: String
        let privateKey: String
        let auth: String
        let plaintext: String
        let messages: [Message]

        struct Message: Decodable {
            let body: String
            let encoding: String
            let encryption: String?
            let cryptoKey: String?
        }

        func keys() throws -> WebPushKeys {
            try WebPushKeys(privateKey: Data(pushBase64: privateKey), authSecret: Data(pushBase64: auth))
        }
    }

    @Test func eachSubscriptionHasFreshKeysThatSurviveKeychainSerialization() throws {
        let first = try WebPushKeys()
        let second = try WebPushKeys()
        #expect(first.p256dh != second.p256dh)
        #expect(first.auth != second.auth)
        #expect(try Data(pushBase64: first.p256dh).count == 65)
        #expect(try Data(pushBase64: first.auth).count == 16)
        let restored = try JSONDecoder().decode(WebPushKeys.self, from: JSONEncoder().encode(first))
        #expect(restored.p256dh == first.p256dh)
        #expect(restored.auth == first.auth)
    }

    @Test func bothEncodingsDeliverTheAuthenticatedNotification() throws {
        let fixture = try SharedFixture.decode(Fixture.self, from: "web-push/cases.json")
        let keys = try fixture.keys()
        #expect(keys.p256dh == fixture.p256dh)
        #expect(keys.auth == fixture.auth)
        #expect(Set(fixture.messages.map(\.encoding)) == ["aes128gcm", "aesgcm"])
        for message in fixture.messages {
            let plaintext = try keys.decrypt(
                body: message.body, encoding: message.encoding,
                encryption: message.encryption, cryptoKey: message.cryptoKey)
            #expect(plaintext == Data(fixture.plaintext.utf8))
            let payload = try JSONDecoder().decode(WebPushPayload.self, from: plaintext)
            #expect(payload.notificationID == "notif-47")
            #expect(payload.title == "Aki mentioned you 🌱")
        }
    }

    private struct Reads: Decodable {
        struct Case: Decodable {
            let read: [String]?
            let unread: Int
        }
        let shown: [String]
        let cases: [Case]
    }

    @Test func aMessageCoversWhatWasReadElsewhereAndNoOtherTypeDoes() throws {
        let name = "web-push/read.json"
        let fixture = try SharedFixture.decode(Reads.self, from: name)
        let raw = try #require(try JSONSerialization.jsonObject(with: SharedFixture.data(name)) as? [String: Any])
        let messages = try #require(raw["cases"] as? [[String: Any]]).map { $0["message"] as Any }
        for (expected, message) in zip(fixture.cases, messages) {
            let body = try JSONSerialization.data(withJSONObject: message)
            guard let read = expected.read else {
                #expect(throws: (any Error).self) { try JSONDecoder().decode(ReadElsewhere.self, from: body) }
                #expect(try JSONDecoder().decode(WebPushPayload.self, from: body).unreadCount == expected.unread)
                continue
            }
            let elsewhere = try JSONDecoder().decode(ReadElsewhere.self, from: body)
            #expect(fixture.shown.filter(elsewhere.covers) == read)
            #expect(elsewhere.unreadCount == expected.unread)
        }
    }

    @Test func damagedOrUnrecognizedRecordsNeverDeliverText() throws {
        let fixture = try SharedFixture.decode(Fixture.self, from: "web-push/cases.json")
        let keys = try fixture.keys()
        for message in fixture.messages {
            var bytes = try Data(pushBase64: message.body)
            bytes[bytes.count - 1] ^= 1
            for body in [bytes.pushBase64, "AQ"] {
                #expect(throws: (any Error).self) {
                    try keys.decrypt(
                        body: body, encoding: message.encoding,
                        encryption: message.encryption, cryptoKey: message.cryptoKey)
                }
            }
            let other = try WebPushKeys()
            #expect(throws: (any Error).self) {
                try other.decrypt(
                    body: message.body, encoding: message.encoding,
                    encryption: message.encryption, cryptoKey: message.cryptoKey)
            }
            #expect(throws: (any Error).self) {
                try keys.decrypt(body: message.body, encoding: "unknown", encryption: nil, cryptoKey: nil)
            }
        }
    }
}
