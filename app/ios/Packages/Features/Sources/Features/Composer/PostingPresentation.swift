import Domain
import SwiftUI

/// The scene stores only the route. Draft contents stay with the account in its outbox.
struct PostingPresentation: ViewModifier {
    let session: ReaderSession
    let account: SignedInAccount?

    @SceneStorage("RootView.draftID") private var draftID = ""
    @SceneStorage("RootView.draftAccount") private var draftAccount = ""
    @SceneStorage("RootView.draftTarget") private var draftTarget = ""
    @State private var composer: PostComposer?
    @State private var browsing = false
    @State private var selected: PostDraft?
    @State private var activeAccountID: String?
    @State private var failedToOpen = false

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

    private var posting: Posting? {
        guard let account, !account.needsSignIn, let outbox = session.outbox else { return nil }
        return Posting(
            account: account, outbox: outbox,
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
    let browse: () -> Void
    let present: (PostDraft) -> Void

    func open(_ item: TimelineItem?, _ direct: Bool) {
        present(direct ? PostComposer.newMessage() : PostComposer.newDraft(replyingTo: item, as: account))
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
        draft.visibility = item.post.visibility
        draft.replyVisibility = item.post.visibility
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
