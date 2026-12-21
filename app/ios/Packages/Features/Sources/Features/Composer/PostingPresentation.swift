import Domain
import SwiftUI

/// The scene stores only the route. Draft contents stay with the account in its outbox.
struct PostingPresentation: ViewModifier {
    let session: ReaderSession
    let openMessage: (String) -> Void
    let account: SignedInAccount?

    @SceneStorage("RootView.draftID") private var draftID = ""
    @SceneStorage("RootView.draftAccount") private var draftAccount = ""
    @SceneStorage("RootView.draftTarget") private var draftTarget = ""
    @State private var composer: PostComposer?
    @State private var browsing = false
    @State private var selected: PostDraft?
    @State private var activeAccountID: String?
    @State private var failedToOpen = false
    @State private var pendingMessage: String?
    @State private var preparingLink = false
    @State private var failedLink = false

    func body(content: Content) -> some View {
        content
            .environment(\.posting, posting)
            .sheet(item: $composer, onDismiss: clearRoute) { model in
                ComposerScreen(model: model, client: session.social(in: model.account.context)?.client)
            }
            .sheet(
                isPresented: $browsing,
                onDismiss: {
                    if let selected, let posting, posting.account.id == draftAccount {
                        posting.present(selected)
                    }
                    selected = nil
                }
            ) {
                if let posting, let client = session.social(in: posting.account.context)?.client {
                    SavedDraftsScreen(client: client, account: posting.account, outbox: posting.outbox) { draft in
                        guard activeAccountID == posting.account.id else { return }
                        selected = draft
                        browsing = false
                    }
                    .id(posting.account.id)
                }
            }
            .onReceive(NotificationCenter.default.publisher(for: .displaySettingsChanged)) { _ in
                Task { await session.refreshAccounts() }
            }
            .onReceive(NotificationCenter.default.publisher(for: DeliveredMessage.notification)) { notification in
                guard let delivery = notification.object as? DeliveredMessage, delivery.context == account?.context,
                    delivery.draftID == pendingMessage
                else { return }
                pendingMessage = nil
                openMessage(delivery.postID)
            }
            .onOpenURL { url in
                if let account, let link = SharedLink(url, for: account.origin) { useLink(link) }
            }
            .alert("Cannot Open Shared Post", isPresented: $failedLink) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("Check that the post is available and allows this interaction.")
            }
            .onAppear {
                activeAccountID = account?.id
                restore()
            }
            .onChange(of: account) {
                activeAccountID = account?.id
                if account?.id != draftAccount || account?.needsSignIn == true {
                    selected = nil
                    browsing = false
                    composer = nil
                }
            }
            .alert("Could Not Open Draft", isPresented: $failedToOpen) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("Check the space available on this device and try again.")
            }
    }

    private func useLink(_ link: SharedLink) {
        guard composer == nil, !browsing, !preparingLink, let account,
            let client = session.social(in: account.context)?.client
        else { return }
        preparingLink = true
        Task {
            defer { preparingLink = false }
            do {
                let draft = try await client.sharedDraft(
                    link, as: account, defaults: account.postingDefaults ?? PostingDefaults(visibility: .private))
                guard activeAccountID == account.id, composer == nil, !browsing else { return }
                posting?.present(draft)
            } catch { if activeAccountID == account.id { failedLink = true } }
        }
    }

    private var posting: Posting? {
        guard let account, !account.needsSignIn, let outbox = session.outbox else { return nil }
        return Posting(
            account: account, outbox: outbox, share: useLink,
            browse: {
                draftAccount = account.id
                browsing = true
            },
            present: { proposed in
                guard activeAccountID == account.id, session.account(of: account.context) == account else { return }
                do {
                    let draft: PostDraft
                    if let saved = try outbox.draft(target: proposed.storageTarget, in: account.context) {
                        draft = saved
                    } else {
                        draft = proposed
                        try outbox.save(draft, in: account.context)
                    }
                    draftAccount = account.id
                    draftTarget = draft.storageTarget
                    draftID = draft.id
                    pendingMessage = draft.isNewMessage ? draft.id : nil
                    composer = session.composer(for: account, draft: draft)
                } catch {
                    failedToOpen = true
                }
            })
    }

    private func restore() {
        guard !draftID.isEmpty, composer == nil, let posting, posting.account.id == draftAccount else { return }
        do {
            guard let draft = try posting.outbox.draft(target: draftTarget, in: posting.account.context),
                draft.id == draftID
            else {
                clearRoute()
                return
            }
            composer = session.composer(for: posting.account, draft: draft)
        } catch {
            failedToOpen = true
        }
    }

    private func clearRoute() {
        draftID = ""
        draftAccount = ""
        draftTarget = ""
    }
}

struct Posting {
    let account: SignedInAccount
    let outbox: any PostOutbox
    let share: (SharedLink) -> Void
    let browse: () -> Void
    let present: (PostDraft) -> Void

    func open(_ item: TimelineItem?, _ direct: Bool) {
        var draft = direct ? PostComposer.newMessage() : PostComposer.newDraft(replyingTo: item, as: account)
        if direct, let defaults = account.postingDefaults { draft.apply(defaults) }
        present(draft)
    }

    func openBoard(_ event: String, replyingTo item: TimelineItem? = nil) {
        guard item == nil || item?.post.eventID == event else { return }
        var draft = PostComposer.newDraft(replyingTo: item, as: account)
        draft.eventID = event
        present(draft)
    }

    func openQuote(_ item: TimelineItem) {
        guard item.post.eventID == nil, item.post.visibility != .direct,
            item.post.visibility != .private || item.post.accountID == account.accountID,
            item.post.actions?.allowsQuote != false
        else { return }
        var draft = PostDraft()
        draft.quoteID = item.post.id
        draft.needsApproval = item.post.actions?.requiresQuoteApproval
        draft.visibility = item.post.visibility
        draft.replyVisibility = item.post.visibility
        draft.apply(account.postingDefaults ?? PostingDefaults(visibility: .private))
        present(draft)
    }
}

struct EditArticleButton: View {
    let model: SocialModel
    let post: Post
    @Environment(\.posting) private var posting
    @State private var loading = false
    @State private var errorMessage: String?

    var body: some View {
        if let posting, model.account.id == posting.account.id, post.accountID == posting.account.accountID {
            Button("Edit Article", systemImage: "pencil") {
                loading = true
                Task {
                    defer { loading = false }
                    do {
                        posting.present(try await model.client.articleSource(post))
                    } catch {
                        errorMessage = socialError(error)
                    }
                }
            }
            .disabled(loading)
            .alert(
                "Could Not Open Article",
                isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })
            ) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(errorMessage ?? "")
            }
        }
    }
}

extension EnvironmentValues {
    @Entry var posting: Posting?
}
