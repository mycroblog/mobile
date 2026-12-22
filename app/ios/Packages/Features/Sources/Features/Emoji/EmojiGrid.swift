import SwiftUI
import UIKit

/// The grid of the picker. A collection view keeps only the cells in view and uses them again, however many thousand
/// emoji there are, which a lazy grid of SwiftUI does not.
struct EmojiGrid: UIViewRepresentable {
    let model: EmojiPickerModel
    let page: EmojiPage
    let tone: EmojiTone
    let jump: EmojiPickerModel.Jump?
    /// The height of a cell, and its least width.
    let side: CGFloat
    let header: CGFloat
    let choose: (String) -> Void
    let retry: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(model: model) }

    func makeUIView(context: Context) -> UICollectionView {
        let coordinator = context.coordinator
        let view = UICollectionView(frame: .zero, collectionViewLayout: coordinator.layout)
        view.backgroundColor = .clear
        view.alwaysBounceVertical = true
        view.keyboardDismissMode = .onDrag
        view.register(EmojiCell.self, forCellWithReuseIdentifier: EmojiCell.name)
        view.register(
            EmojiHeader.self, forSupplementaryViewOfKind: EmojiHeader.kind, withReuseIdentifier: EmojiHeader.kind)
        view.dataSource = coordinator
        view.delegate = coordinator
        return view
    }

    func updateUIView(_ view: UICollectionView, context: Context) {
        let coordinator = context.coordinator
        coordinator.choose = choose
        coordinator.retry = retry
        coordinator.layout.set(side: side, header: header)
        coordinator.show(page, tone: tone, in: view)
        coordinator.follow(jump, in: view)
    }

    static func dismantleUIView(_ view: UICollectionView, coordinator: Coordinator) {
        EmojiPictures.shared.hasty = false
    }

    final class Coordinator: NSObject, UICollectionViewDataSource, UICollectionViewDelegate {
        let model: EmojiPickerModel
        let layout = EmojiGridLayout()
        var choose: (String) -> Void = { _ in }
        var retry: () -> Void = {}
        private var page = EmojiPage()
        private var tone = EmojiTone.none
        private var jumped = 0
        private var pace = ScrollPace()
        private var moving = false

        init(model: EmojiPickerModel) { self.model = model }

        func show(_ page: EmojiPage, tone: EmojiTone, in view: UICollectionView) {
            let retoned = self.tone != tone
            self.tone = tone
            if self.page.serial != page.serial {
                let old = self.page
                let plan = layout.plan
                let offset = view.contentOffset.y
                self.page = page
                layout.set(shelves: page.shelves, width: view.bounds.width)
                view.reloadData()
                // What is read stays in place when a section before it comes; results start at the top.
                var place = CGPoint.zero
                if !old.isSearch, !page.isSearch, offset > 0, let section = plan.section(at: offset),
                    let same = page.place(of: old.sections[section])
                {
                    place.y = layout.plan.offset(keeping: offset, of: section, in: plan, as: same)
                }
                if offset != place.y { move(view, to: place.y) }
            } else if retoned {
                for path in view.indexPathsForVisibleItems {
                    (view.cellForItem(at: path) as? EmojiCell)?.show(face(at: path), side: layout.pictureSide)
                }
            }
        }

        func follow(_ jump: EmojiPickerModel.Jump?, in view: UICollectionView) {
            guard let jump, jump.serial != jumped else { return }
            jumped = jump.serial
            guard let section = page.sections.firstIndex(where: { $0.category == jump.category }) else { return }
            let seen = view.bounds.height - view.adjustedContentInset.bottom
            // At once: a scroll there would make and draw all that lies between.
            move(view, to: layout.plan.offset(of: section, height: seen))
        }

        /// Moves without telling the model, which cannot change while its views are updated.
        private func move(_ view: UIScrollView, to offset: CGFloat) {
            moving = true
            view.setContentOffset(CGPoint(x: 0, y: offset), animated: false)
            moving = false
            rest()
            guard let top = layout.plan.section(at: offset) else { return }
            Task { model.name(top: top) }
        }

        private func face(at path: IndexPath) -> EmojiFace {
            let section = page.sections[path.section]
            return model.face(section.refs[path.item], in: section, tone: tone)
        }

        // MARK: Cells

        func numberOfSections(in collectionView: UICollectionView) -> Int { page.sections.count }

        func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
            page.sections[section].refs.count
        }

        func collectionView(
            _ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath
        ) -> UICollectionViewCell {
            let cell = collectionView.dequeueReusableCell(withReuseIdentifier: EmojiCell.name, for: indexPath)
            guard let cell = cell as? EmojiCell else { return cell }
            cell.show(face(at: indexPath), side: layout.pictureSide)
            cell.activate = { [weak self, weak collectionView] in
                guard let self, let collectionView else { return }
                self.collectionView(collectionView, didSelectItemAt: indexPath)
            }
            return cell
        }

        /// A cell made ahead may come into view later, without being asked for again.
        func collectionView(
            _ collectionView: UICollectionView, willDisplay cell: UICollectionViewCell, forItemAt indexPath: IndexPath
        ) {
            guard page.sections.indices.contains(indexPath.section),
                page.sections[indexPath.section].refs.indices.contains(indexPath.item)
            else { return }
            (cell as? EmojiCell)?.show(face(at: indexPath), side: layout.pictureSide)
        }

        func collectionView(
            _ collectionView: UICollectionView, didEndDisplaying cell: UICollectionViewCell,
            forItemAt indexPath: IndexPath
        ) {
            (cell as? EmojiCell)?.leave()
        }

        func collectionView(
            _ collectionView: UICollectionView, viewForSupplementaryElementOfKind kind: String, at indexPath: IndexPath
        ) -> UICollectionReusableView {
            let view = collectionView.dequeueReusableSupplementaryView(
                ofKind: kind, withReuseIdentifier: EmojiHeader.kind, for: indexPath)
            let section = page.sections[indexPath.section]
            (view as? EmojiHeader)?.show(section.title, retry: section.failed ? { [weak self] in self?.retry() } : nil)
            return view
        }

        // MARK: Choices

        func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
            if let value = model.choose(page.sections[indexPath.section].refs[indexPath.item]) { choose(value) }
        }

        /// The six tones of an emoji of people, for this once.
        func collectionView(
            _ collectionView: UICollectionView, contextMenuConfigurationForItemsAt indexPaths: [IndexPath],
            point: CGPoint
        ) -> UIContextMenuConfiguration? {
            guard let path = indexPaths.first else { return nil }
            let ref = page.sections[path.section].refs[path.item]
            let tones = model.tones(of: ref)
            guard !tones.isEmpty else { return nil }
            let scale = collectionView.traitCollection.displayScale
            return UIContextMenuConfiguration(identifier: nil, previewProvider: nil) { [weak self] _ in
                UIMenu(
                    children: tones.map { tone, glyph in
                        UIAction(
                            title: tone.title,
                            image: EmojiPictures.shared.glyph(glyph, side: 28, scale: scale)
                                .withRenderingMode(.alwaysOriginal)
                        ) { _ in
                            if let self, let value = self.model.choose(ref, tone: tone) { self.choose(value) }
                        }
                    })
            }
        }

        // MARK: Scrolling

        func scrollViewDidScroll(_ scrollView: UIScrollView) {
            guard !moving else { return }
            let offset = scrollView.contentOffset.y
            let height = scrollView.bounds.height - scrollView.adjustedContentInset.bottom
            let byHand = scrollView.isDragging || scrollView.isDecelerating
            EmojiPictures.shared.hasty =
                pace.isHasty(at: offset, height: height, time: ProcessInfo.processInfo.systemUptime) && byHand
            guard !page.isSearch, let top = layout.plan.section(at: offset) else { return }
            if byHand, let current = layout.plan.current(offset: offset, height: height) {
                model.see(section: current, top: top)
            } else {
                // The end of the grid may keep a short section from the top: the mark stays on the one tapped.
                model.name(top: top)
            }
        }

        func scrollViewDidEndDragging(_ scrollView: UIScrollView, willDecelerate decelerate: Bool) {
            if !decelerate { rest() }
        }

        func scrollViewDidEndDecelerating(_ scrollView: UIScrollView) { rest() }

        func scrollViewDidScrollToTop(_ scrollView: UIScrollView) {
            rest()
            model.see(section: 0)
        }

        private func rest() {
            pace.rest()
            EmojiPictures.shared.hasty = false
        }
    }
}

/// Asks the plan where things are, so that UIKit never measures a cell and never makes one out of view.
final class EmojiGridLayout: UICollectionViewLayout {
    private(set) var plan = EmojiGridPlan.empty
    private var shelves: [EmojiGridPlan.Shelf] = []
    private var side: CGFloat = 44
    private var header: CGFloat = 0

    /// The square that the picture of a cell fits in.
    var pictureSide: CGFloat { (side * 0.72).rounded() }

    func set(side: CGFloat, header: CGFloat) {
        guard side != self.side || header != self.header else { return }
        self.side = side
        self.header = header
        invalidateLayout()
        if plan.width > 0 { make(width: plan.width) }
    }

    func set(shelves: [EmojiGridPlan.Shelf], width: CGFloat) {
        self.shelves = shelves
        invalidateLayout()
        make(width: width)
    }

    private func make(width: CGFloat) {
        plan = EmojiGridPlan(
            width: width, shelves: shelves, side: side, header: header,
            scale: max(1, collectionView?.traitCollection.displayScale ?? 1))
    }

    override func prepare() {
        super.prepare()
        if let width = collectionView?.bounds.width, width != plan.width { make(width: width) }
    }

    override var collectionViewContentSize: CGSize { CGSize(width: plan.width, height: plan.height) }

    override func shouldInvalidateLayout(forBoundsChange newBounds: CGRect) -> Bool { newBounds.width != plan.width }

    override func layoutAttributesForElements(in rect: CGRect) -> [UICollectionViewLayoutAttributes]? {
        plan.sections(in: rect).flatMap { section in
            let heading = layoutAttributesForSupplementaryView(
                ofKind: EmojiHeader.kind, at: IndexPath(item: 0, section: section))
            return [heading].compactMap { $0 }
                + plan.items(of: section, in: rect).compactMap {
                    layoutAttributesForItem(at: IndexPath(item: $0, section: section))
                }
        }
    }

    override func layoutAttributesForItem(at indexPath: IndexPath) -> UICollectionViewLayoutAttributes? {
        guard plan.shelves.indices.contains(indexPath.section) else { return nil }
        let attributes = UICollectionViewLayoutAttributes(forCellWith: indexPath)
        attributes.frame = plan.frame(of: indexPath.item, in: indexPath.section)
        return attributes
    }

    override func layoutAttributesForSupplementaryView(
        ofKind elementKind: String, at indexPath: IndexPath
    ) -> UICollectionViewLayoutAttributes? {
        guard plan.shelves.indices.contains(indexPath.section),
            let frame = plan.headerFrame(of: indexPath.section)
        else { return nil }
        let attributes = UICollectionViewLayoutAttributes(
            forSupplementaryViewOfKind: elementKind, with: indexPath)
        attributes.frame = frame
        return attributes
    }
}

/// One emoji. It draws nothing itself: it shows a picture that was made for its size.
final class EmojiCell: UICollectionViewCell {
    static let name = "emoji"

    var activate: () -> Void = {}
    private let picture = UIImageView()
    private var face: EmojiFace?
    private var side: CGFloat = 0
    /// Ends the wait for the picture.
    private var waiting: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        picture.contentMode = .scaleAspectFit
        picture.layer.cornerRadius = 6
        contentView.layer.cornerRadius = 10
        contentView.addSubview(picture)
        isAccessibilityElement = true
        accessibilityTraits = .button
    }

    required init?(coder: NSCoder) { nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        let room = contentView.bounds
        picture.frame = CGRect(
            x: ((room.width - side) / 2).rounded(), y: ((room.height - side) / 2).rounded(), width: side, height: side)
    }

    override var isHighlighted: Bool {
        didSet { contentView.backgroundColor = isHighlighted ? .tertiarySystemFill : nil }
    }

    func show(_ face: EmojiFace, side: CGFloat) {
        if self.face == face, self.side == side, picture.image != nil || waiting != nil { return }
        leave()
        if self.side != side { setNeedsLayout() }
        self.face = face
        self.side = side
        accessibilityLabel = face.label
        accessibilityIdentifier = face.identifier
        picture.image = nil
        guard let wanted = face.picture else {
            picture.backgroundColor = .quaternarySystemFill
            return
        }
        let key = EmojiPictures.Key(picture: wanted, side: side, scale: max(1, traitCollection.displayScale))
        if let kept = EmojiPictures.shared.kept(key) {
            picture.backgroundColor = nil
            picture.image = kept
            return
        }
        // A glyph is there in a moment; a picture of the server may take a while.
        if case .still = wanted {
            picture.backgroundColor = .quaternarySystemFill
        } else {
            picture.backgroundColor = nil
        }
        waiting = EmojiPictures.shared.ask(for: key) { [weak self] image in
            self?.waiting = nil
            self?.picture.backgroundColor = nil
            self?.picture.image = image
        }
    }

    func leave() {
        waiting?()
        waiting = nil
    }

    override func prepareForReuse() {
        super.prepareForReuse()
        leave()
    }

    override func accessibilityActivate() -> Bool {
        activate()
        return true
    }
}

/// The heading of a section, with a way to ask again when its emoji could not be loaded.
private final class EmojiHeader: UICollectionReusableView {
    static let kind = "heading"

    private let title = UILabel()
    private let button = UIButton(configuration: .plain(), primaryAction: nil)
    private var retry: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        title.font = .preferredFont(forTextStyle: .subheadline)
        title.adjustsFontForContentSizeCategory = true
        title.textColor = .secondaryLabel
        title.accessibilityTraits = .header
        button.addAction(UIAction { [weak self] _ in self?.retry?() }, for: .touchUpInside)
        for view in [title, button] {
            view.translatesAutoresizingMaskIntoConstraints = false
            addSubview(view)
        }
        NSLayoutConstraint.activate([
            title.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 16),
            title.centerYAnchor.constraint(equalTo: centerYAnchor),
            button.leadingAnchor.constraint(greaterThanOrEqualTo: title.trailingAnchor, constant: 8),
            button.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -4),
            button.centerYAnchor.constraint(equalTo: centerYAnchor),
        ])
    }

    required init?(coder: NSCoder) { nil }

    func show(_ text: String, retry: (() -> Void)?) {
        title.text = text
        self.retry = retry
        button.isHidden = retry == nil
        button.configuration?.title = String(localized: "Try Again")
    }
}
