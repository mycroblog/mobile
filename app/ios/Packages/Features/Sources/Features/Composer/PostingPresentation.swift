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
    @State private var list: PostingList?
    @State private var selected: PostDraft?
    @State private var activeAccountID: String?
    @State private var failedToOpen = false
    @State private var pendingMessage: String?
    @State private var preparingLink = false
    @State private var failedLink = false

    /// The lists that lead to a draft.
    private enum PostingList: String, Identifiable {
        case drafts, outbox
        var id: String { rawValue }
    }

    func body(content: Content) -> some View {
        content
            .environment(\.posting, posting)
            .sheet(item: $composer, onDismiss: clearRoute) { model in
                ComposerScreen(model: model, client: session.social(in: model.account.context)?.client)
            }
            .sheet(
                item: $list,
                onDismiss: {
                    if let selected, let posting, posting.account.id == draftAccount {
                        posting.present(selected)
                    }
                    selected = nil
                }
            ) { list in
                if let posting { sheet(of: list, posting: posting).id(posting.account.id) }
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
                    list = nil
                    composer = nil
                } else if let account {
                    if let composer { composer.updateAccount(account) } else { restore() }
                }
            }
            .alert("Could Not Open Draft", isPresented: $failedToOpen) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("Check the space available on this device and try again.")
            }
    }

    @ViewBuilder private func sheet(of list: PostingList, posting: Posting) -> some View {
        let social = session.social(in: posting.account.context)
        let open: (PostDraft) -> Void = { draft in
            guard activeAccountID == posting.account.id else { return }
            selected = draft
            self.list = nil
        }
        switch list {
        case .drafts:
            if let client = social?.client {
                SavedDraftsScreen(client: client, account: posting.account, outbox: posting.outbox, open: open)
            }
        case .outbox:
            OutboxScreen(account: posting.account, outbox: posting.outbox, social: social, open: open)
        }
    }

    private func useLink(_ link: SharedLink) {
        guard composer == nil, list == nil, !preparingLink, let account,
            let client = session.social(in: account.context)?.client
        else { return }
        preparingLink = true
        Task {
            defer { preparingLink = false }
            do {
                let draft = try await client.sharedDraft(
                    link, as: account, defaults: account.postingDefaults ?? PostingDefaults(visibility: .private))
                guard activeAccountID == account.id, composer == nil, list == nil else { return }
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
                list = .drafts
            },
            showOutbox: {
                draftAccount = account.id
                list = .outbox
            },
            presentWithSource: { proposed, source in
                guard activeAccountID == account.id, let current = session.account(of: account.context),
                    !current.needsSignIn
                else { return }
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
                    let editor = session.composer(for: current, draft: draft)
                    editor?.prepare(source, as: current)
                    composer = editor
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
            let editor = session.composer(for: posting.account, draft: draft)
            editor?.prepare(nil, as: posting.account)
            composer = editor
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
    var showOutbox: () -> Void = {}
    let presentWithSource: (PostDraft, TimelineItem?) -> Void

    func present(_ draft: PostDraft) { presentWithSource(draft, nil) }

    func open(_ item: TimelineItem?, _ direct: Bool) {
        guard direct || item?.post.actions?.allowsReply != false else { return }
        var draft = direct ? PostComposer.newMessage() : PostComposer.newDraft(replyingTo: item, as: account)
        if direct, let defaults = account.postingDefaults { draft.apply(defaults) }
        presentWithSource(draft, direct ? nil : item)
    }

    func openBoard(_ event: String, replyingTo item: TimelineItem? = nil) {
        guard item == nil || item?.post.eventID == event, item?.post.actions?.allowsReply != false else { return }
        var draft = PostComposer.newDraft(replyingTo: item, as: account)
        draft.eventID = event
        presentWithSource(draft, item)
    }

    func openQuote(_ item: TimelineItem) {
        guard let draft = PostComposer.newQuote(item, as: account) else { return }
        presentWithSource(draft, item)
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
