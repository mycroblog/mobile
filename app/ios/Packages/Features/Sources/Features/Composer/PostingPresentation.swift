import Domain
import SwiftUI

/// The scene stores only the route. Draft contents stay with the account in its outbox.
struct PostingPresentation: ViewModifier {
    let session: ReaderSession
    let account: SignedInAccount?

    @SceneStorage("RootView.draftID") private var draftID = ""
    @SceneStorage("RootView.draftAccount") private var draftAccount = ""
    @SceneStorage("RootView.draftReply") private var draftReply = ""
    @SceneStorage("RootView.newMessage") private var newMessage = false
    @State private var composer: PostComposer?
    @State private var failedToOpen = false

    func body(content: Content) -> some View {
        content
            .environment(\.posting, posting)
            .sheet(item: $composer, onDismiss: clearRoute) { model in
                ComposerScreen(model: model)
            }
            .onAppear(perform: restore)
            .onChange(of: account) {
                if let composer, account?.id != composer.account.id || account?.needsSignIn == true {
                    self.composer = nil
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
            open: { item, direct in
                guard self.account?.id == account.id else { return }
                let target = item?.post.id
                do {
                    let draft: PostDraft
                    let stored =
                        try direct
                        ? outbox.messageDraft(in: account.context) : outbox.draft(replyTo: target, in: account.context)
                    if let saved = stored {
                        draft = saved
                    } else {
                        draft =
                            direct ? PostComposer.newMessage() : PostComposer.newDraft(replyingTo: item, as: account)
                        try outbox.save(draft, in: account.context)
                    }
                    draftAccount = account.id
                    newMessage = direct
                    draftReply = target ?? ""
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
            let saved =
                try newMessage
                ? posting.outbox.messageDraft(in: posting.account.context)
                : posting.outbox.draft(
                    replyTo: draftReply.isEmpty ? nil : draftReply, in: posting.account.context)
            guard let draft = saved, draft.id == draftID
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
        draftReply = ""
    }
}

struct Posting {
    let account: SignedInAccount
    let outbox: any PostOutbox
    let open: (TimelineItem?, Bool) -> Void
}

extension EnvironmentValues {
    @Entry var posting: Posting?
}
