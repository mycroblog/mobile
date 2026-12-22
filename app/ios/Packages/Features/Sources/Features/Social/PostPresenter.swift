import Domain
import Observation
import SwiftUI

/// What the reader does with the posts of one screen. A lazy list makes its rows again as it scrolls and as posts come
/// and go, so a row only asks: the sheet or question, what was typed in it, and how an action went are here.
@Observable final class PostPresenter {
    /// One sheet or question about a post, named by the post and not by the row that asked.
    struct Request: Identifiable {
        enum Kind: Hashable {
            case details(PostDetail)
            case react, edit, muteAuthor, report
            case delete, redraft, blockAuthor
            case muteServer(String)

            var isSheet: Bool {
                switch self {
                case .details, .react, .edit, .muteAuthor, .report: true
                case .delete, .redraft, .blockAuthor, .muteServer: false
                }
            }
        }

        let kind: Kind
        /// The post as it is now, or as it was when it left the store.
        fileprivate(set) var item: TimelineItem
        /// Opens a post from the row that asked, which keeps its place in the list.
        let open: (String) -> Void
        /// The text being edited.
        let edit: PostEdit?

        var id: String { "\(kind) \(item.post.id)" }
    }

    private(set) var request: Request?
    @ObservationIgnored private var works: [String: PostWork] = [:]

    /// How the actions on the post `id` went. A row observes only that of its own post.
    func work(on id: String) -> PostWork {
        if let work = works[id] { return work }
        let work = PostWork()
        works[id] = work
        return work
    }

    func present(_ kind: Request.Kind, for item: TimelineItem, open: @escaping (String) -> Void) {
        request = Request(
            kind: kind, item: item, open: open, edit: kind == .edit ? PostEdit(postID: item.post.id) : nil)
    }

    func close() { request = nil }

    /// Takes the newer record of the post that the sheet is about. One that left the store stays as it was.
    func update(_ newer: TimelineItem?) {
        guard let newer, var request, request.item.post.id == newer.post.id else { return }
        request.item.post = newer.post
        request.item.author = newer.author
        guard request.item != self.request?.item else { return }
        self.request = request
    }

    /// Follows the post of the open sheet in the store.
    func follow(using model: SocialModel) async {
        guard let id = request?.item.post.id, let feeds = model.feeds else { return }
        do {
            for try await item in feeds.observe(post: id) {
                guard !Task.isCancelled else { return }
                update(item)
            }
        } catch {}
    }

    /// What is open, when it is a sheet, or with false a question.
    func open(asSheet: Bool) -> Request? { request.flatMap { $0.kind.isSheet == asSheet ? $0 : nil } }
}

/// The state of the actions on one post.
@Observable final class PostWork {
    var updating = false
    var error: String?
    /// The options chosen in the poll that were not sent yet.
    var choices: Set<Int> = []
    /// What the server answered to an action, until the list has a newer record than the one the action was done to.
    private var answer: (base: Post, post: Post)?

    func post(_ listed: Post) -> Post {
        guard let answer, answer.base == listed else { return listed }
        return answer.post
    }

    func answered(_ post: Post?, to listed: Post) { answer = post.map { (listed, $0) } }

    func forget() { if answer != nil { answer = nil } }
}

/// The text of a post being edited.
@Observable final class PostEdit {
    let postID: String
    var source = PostSource(text: "", warning: "", language: "")
    /// What the server has, to tell whether there is something to lose.
    private(set) var original: PostSource?
    private(set) var updating = false
    private(set) var error: String?

    init(postID: String) { self.postID = postID }

    var changed: Bool {
        guard let original else { return false }
        return source.text != original.text || source.warning != original.warning
            || source.language != original.language
    }

    func load(using model: SocialModel) async {
        error = nil
        do {
            let current = try await model.client.source(postID)
            source = current
            original = current
        } catch {
            if !Task.isCancelled { self.error = socialError(error) }
        }
    }

    /// Returns whether the server took the text.
    func save(_ post: Post, using model: SocialModel) async -> Bool {
        updating = true
        defer { updating = false }
        do {
            try await model.apply(.edit(source), to: post)
            return true
        } catch {
            self.error = socialError(error)
            return false
        }
    }
}

extension EnvironmentValues {
    @Entry var postPresenter: PostPresenter?
}

extension View {
    /// Gives the posts below their actions as the account of `model`, and presents above the list what they ask for.
    /// Without a model, the posts are only read.
    func presentsPosts(as model: SocialModel?) -> some View {
        modifier(PostPresentation(model: model))
    }
}

private struct PostPresentation: ViewModifier {
    let model: SocialModel?
    @State private var presenter = PostPresenter()
    @Environment(\.posting) private var posting
    @Environment(\.openSocial) private var openSocial

    func body(content: Content) -> some View {
        content
            .environment(\.socialModel, model)
            .environment(\.postPresenter, model == nil ? nil : presenter)
            .task(id: presenter.request?.id) { if let model { await presenter.follow(using: model) } }
            .sheet(item: Binding(get: { presenter.open(asSheet: true) }, set: { if $0 == nil { close(sheet: true) } }))
        {
            if let model { sheet($0, model: model) }
        }
            // Alerts: a confirmation dialog is a popover on iPad, and here it would point at the whole list.
            .alert("Delete this post?", isPresented: asks(.delete)) {
                Button("Delete Post", role: .destructive) { worker?.delete() }
                Button("Cancel", role: .cancel) {}
            }
            .alert("Delete this post and start a new draft?", isPresented: asks(.redraft)) {
                Button("Delete and Redraft", role: .destructive) { worker?.redraft(using: posting) }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Boosts and favourites will be lost. The copy stays in your drafts until you publish it.")
            }
            .alert("Block this account and end any mutual follows?", isPresented: asks(.blockAuthor)) {
                Button("Block", role: .destructive) { worker?.changeAuthor(.block) }
                Button("Cancel", role: .cancel) {}
            }
            .modifier(MuteServerConfirmation(model: model, host: mutedHost))
    }

    /// The worker on the post of the open question. An alert runs its button before it closes.
    private var worker: PostWorker? {
        guard let model, let request = presenter.request else { return nil }
        return PostWorker(model: model, item: request.item, work: presenter.work(on: request.item.post.id))
    }

    private func close(sheet: Bool) {
        if presenter.open(asSheet: sheet) != nil { presenter.close() }
    }

    private func asks(_ kind: PostPresenter.Request.Kind) -> Binding<Bool> {
        Binding(get: { presenter.request?.kind == kind }, set: { if !$0 { close(sheet: false) } })
    }

    private var mutedHost: Binding<String?> {
        Binding {
            if case .muteServer(let host)? = presenter.request?.kind { host } else { nil }
        } set: {
            if $0 == nil { close(sheet: false) }
        }
    }

    @ViewBuilder private func sheet(_ request: PostPresenter.Request, model: SocialModel) -> some View {
        let item = request.item
        let worker = PostWorker(model: model, item: item, work: presenter.work(on: item.post.id))
        switch request.kind {
        case .details(let detail):
            PostDetailsScreen(kind: detail, model: model, post: worker.post, open: request.open) {
                openSocial?.open(.profile($0))
            }
        case .react:
            EmojiPicker(client: model.client, forReaction: true) { emoji in worker.act(.react(emoji)) }
                .presentationDetents([.medium, .large])
        case .edit:
            if let edit = request.edit { EditPost(edit: edit, model: model, post: worker.post) }
        case .muteAuthor:
            AccountMuteSheet(
                handle: item.author.handle ?? item.author.displayName.plainText, apply: worker.changeAuthor)
        case .report:
            ReportScreen(model: model, target: .person(item.author), post: worker.post)
        case .delete, .redraft, .blockAuthor, .muteServer:
            EmptyView()
        }
    }
}

private struct EditPost: View {
    @Bindable var edit: PostEdit
    let model: SocialModel
    let post: Post
    @Environment(\.dismiss) private var dismiss
    @State private var asking = false

    var body: some View {
        NavigationStack {
            AlignedForm {
                if edit.original != nil {
                    TextField("Post text", text: $edit.source.text, axis: .vertical).lineLimit(3...14)
                    TextField("Content warning", text: $edit.source.warning, axis: .vertical)
                    LanguagePicker(title: "Language", language: $edit.source.language, unset: "Account Default")
                    if let error = edit.error { Text(verbatim: error).foregroundStyle(.red) }
                } else if let error = edit.error {
                    SocialFailure(message: error) { Task { await edit.load(using: model) } }
                } else {
                    ProgressView()
                }
            }
            .disabled(edit.updating)
            .navigationTitle("Edit Post")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { if edit.changed { asking = true } else { dismiss() } }.disabled(edit.updating)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { if await edit.save(post, using: model) { dismiss() } } }
                        .disabled(
                            !edit.changed || edit.updating
                                || edit.source.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .discardGuard(changed: edit.changed, sending: edit.updating, asking: $asking) { dismiss() }
        .task { if edit.original == nil { await edit.load(using: model) } }
    }
}
