import Domain
import Foundation
import Observation

/// An open conversation: which message's thread it shows, and that the reader has seen what arrives.
@Observable
final class ConversationModel {
    let id: String
    /// The message whose thread is shown.
    private(set) var postID: String?
    private(set) var error: String?
    private let social: SocialModel
    /// Whether the thread of a post, as the reader has it, shows a message.
    private let thread: (_ postID: String, _ takes: Post) -> Bool
    @ObservationIgnored private var latest: Post?
    @ObservationIgnored private var reading: Task<Void, Never>?
    /// The newest message known when the server was last asked to mark the conversation read.
    @ObservationIgnored private var asked: String?
    @ObservationIgnored private var asksAgain = false

    init(id: String, social: SocialModel, thread: @escaping (_ postID: String, _ takes: Post) -> Bool) {
        self.id = id
        self.social = social
        self.thread = thread
    }

    /// Shows the stored conversation and what arrives in it, and marks it read, now and with every message that
    /// arrives unread, until the task is cancelled. The screen runs it while it is on screen. A failure to mark it
    /// leaves it unread.
    func follow() async {
        var hasAsked = false
        defer {
            reading?.cancel()
            reading = nil
        }
        if let feeds = social.feeds {
            do {
                for try await page in feeds.observe(.conversations) {
                    guard !Task.isCancelled else { return }
                    let stored = page.entries.lazy.compactMap { entry -> Conversation? in
                        if case .conversation(let conversation) = entry, conversation.id == self.id {
                            conversation
                        } else {
                            nil
                        }
                    }.first
                    if let stored { show(stored.latest.post) }
                    if !hasAsked || stored?.unread == true { read() }
                    hasAsked = true
                }
            } catch {}
        }
        if !hasAsked, !Task.isCancelled { read() }
        await reading?.value
    }

    func retry() async {
        read()
        await reading?.value
    }

    private func read() {
        guard reading == nil else {
            // The request on its way may reach the server before the new message does.
            asksAgain = asksAgain || asked != latest?.id
            return
        }
        reading = Task {
            repeat {
                asksAgain = false
                asked = latest?.id
                error = nil
                do {
                    let conversation = try await social.markRead(id)
                    guard !Task.isCancelled else { return }
                    show(conversation.latest.post)
                } catch {
                    guard !Task.isCancelled else { return }
                    if postID == nil { self.error = socialError(error) }
                }
            } while asksAgain
            reading = nil
        }
    }

    /// A message that answers one of the thread shown enters it. For any other one the thread is that of the message:
    /// the server gives a post the messages above and below it, not the other branches of the conversation.
    private func show(_ message: Post) {
        guard message.id != latest?.id, message.createdAt >= latest?.createdAt ?? .distantPast else { return }
        latest = message
        if let postID, thread(postID, message) { return }
        postID = message.id
    }
}
