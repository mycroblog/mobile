import API
import Domain
import Observation
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// The extension owns one delivery session. It never opens the app's store.
final class ShareViewController: UIViewController {
    private var model: ShareModel?

    override func viewDidLoad() {
        super.viewDidLoad()
        guard let extensionContext else { return }
        let model = ShareModel(context: extensionContext, delivery: ShareDelivery())
        self.model = model
        isModalInPresentation = true
        let host = UIHostingController(rootView: ShareScreen(model: model))
        addChild(host)
        host.view.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(host.view)
        NSLayoutConstraint.activate([
            host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            host.view.topAnchor.constraint(equalTo: view.topAnchor),
            host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        host.didMove(toParent: self)
    }

    override func viewIsAppearing(_ animated: Bool) {
        super.viewIsAppearing(animated)
        if let window = view.window { TextSize.chosen().apply(to: window) }
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        model?.stop()
    }
}

@Observable
final class ShareModel {
    enum Phase {
        case loading
        case invalid(ShareInput.Failure)
        case editing
        case sending
        case unsent
        case closed
    }

    var input: ShareInput
    private(set) var phase = Phase.loading
    var couldNotStart = false
    var preparingLink = false
    /// Small JPEGs of the shared images, by the ID of their attachment.
    private(set) var thumbnails: [String: Data] = [:]
    /// The post that a share link answers or quotes.
    private(set) var target: TimelineItem?
    /// The draft as the host shared it, which Cancel may drop without asking.
    @ObservationIgnored private var shared: PostDraft?
    @ObservationIgnored private weak var context: NSExtensionContext?
    @ObservationIgnored private let delivery: ShareDelivery

    init(context: NSExtensionContext, delivery: ShareDelivery) {
        self.context = context
        self.delivery = delivery
        input = ShareInput(accounts: delivery.accounts())
    }

    func prepare() async {
        guard case .loading = phase, !input.accounts.isEmpty else { return }
        do {
            var links: [URL] = []
            var staged = 0
            for case let item as NSExtensionItem in context?.inputItems ?? [] {
                if let text = item.attributedContentText?.string { try input.add(text: text) }
                for provider in item.attachments ?? [] {
                    try Task.checkCancellation()
                    if let type = provider.mediaType {
                        guard input.draft.media.count < 4 else { throw ShareInput.Failure.tooManyFiles }
                        let copy = try await provider.copyMedia(type, staged: staged, using: delivery)
                        guard case .loading = phase, !Task.isCancelled else {
                            delivery.discard(copy.media)
                            return
                        }
                        staged = copy.total
                        thumbnails[copy.media.id] = copy.thumbnail
                        input.draft.media.append(copy.media)
                    } else if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
                        links.append(try await provider.sharedLink())
                    } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
                        provider.canLoadObject(ofClass: NSString.self)
                    {
                        let text = try await provider.sharedText()
                        try input.add(text: text)
                    } else {
                        throw ShareInput.Failure.unsupported
                    }
                }
            }
            for link in links { try input.add(link: link) }
            guard input.hasText || !input.draft.media.isEmpty else { throw ShareInput.Failure.missing }
            shared = input.draft
            if case .loading = phase { phase = .editing }
        } catch {
            guard case .loading = phase else { return }
            discardCopies()
            phase = .invalid(error as? ShareInput.Failure ?? .unsupported)
        }
    }

    /// Whether the person wrote something that Cancel would drop.
    var hasWriting: Bool {
        guard case .editing = phase, let shared else { return false }
        return input.draft.text != shared.text || !input.draft.spoilerText.isEmpty
            || input.draft.media.contains { !$0.description.isEmpty }
    }

    func remove(_ media: DraftMedia) {
        guard case .editing = phase else { return }
        input.draft.media.removeAll { $0.id == media.id }
        thumbnails[media.id] = nil
        delivery.discard(media)
    }

    func useLink() async {
        guard !preparingLink, case .editing = phase, let link = input.sharedLink, let account = input.account else {
            return
        }
        preparingLink = true
        defer { preparingLink = false }
        do {
            var resolved = try await delivery.prepare(link, as: account)
            guard case .editing = phase, input.account?.id == account.id else { return }
            resolved.media = input.draft.media
            resolved.spoilerText = input.draft.spoilerText
            resolved.sensitive = input.draft.sensitive
            resolved.language = input.draft.language
            input.draft = resolved
            target = nil
            if let id = resolved.replyTo ?? resolved.quoteID { target = try? await delivery.post(id, as: account) }
        } catch {
            if !Task.isCancelled { couldNotStart = true }
        }
    }

    func post() async {
        guard !preparingLink, case .editing = phase, input.canPost, let account = input.account else { return }
        phase = .sending
        do {
            let result = try await delivery.send(input.draft, as: account)
            guard case .sending = phase else { return }
            switch result {
            case .posted, .uploading: finish()
            case .unsent: phase = .unsent
            }
        } catch {
            guard case .sending = phase else {
                discardCopies()
                return
            }
            phase = .editing
            couldNotStart = true
        }
    }

    func finish() {
        stop()
        context?.completeRequest(returningItems: nil, completionHandler: nil)
    }

    func cancel() {
        stop()
        context?.cancelRequest(withError: CocoaError(.userCancelled))
    }

    func stop() {
        switch phase {
        case .closed: return
        case .loading, .invalid, .editing: discardCopies()
        case .sending, .unsent: break  // Delivery owns the files once the user posts.
        }
        phase = .closed
        delivery.stop()
    }

    private func discardCopies() {
        for media in input.draft.media { delivery.discard(media) }
        input.draft.media.removeAll()
    }
}
