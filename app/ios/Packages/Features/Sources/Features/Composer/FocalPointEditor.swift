import Domain
import SwiftUI

/// Sets the point of a picture that stays visible where a timeline crops it: drag or tap on the picture itself. Below
/// it is the crop. VoiceOver moves the point with its actions.
struct FocalPointEditor: View {
    let source: DraftThumbnail.Source
    let outbox: any PostOutbox
    let client: (any DraftService)?
    @Binding var point: AttachmentFocus?

    @Environment(\.dismiss) private var dismiss
    @State private var image: UIImage?
    @State private var loaded = false
    @ScaledMetric private var marker: CGFloat = 44

    private var focus: AttachmentFocus { point ?? AttachmentFocus() }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    if let image {
                        picture(image)
                        VStack(spacing: 8) {
                            Text("In timelines").font(.footnote).foregroundStyle(.secondary)
                            crop(image)
                        }
                    } else if loaded {
                        ContentUnavailableView("No Preview", systemImage: "photo")
                    } else {
                        ProgressView()
                    }
                }
                .padding()
                .frame(maxWidth: .infinity)
            }
            .navigationTitle("Focal Point")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Reset") { point = nil }.disabled(point == nil)
                }
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .task {
                image = await DraftThumbnails.shared.image(of: source, outbox: outbox, client: client)
                loaded = true
            }
        }
    }

    private func picture(_ image: UIImage) -> some View {
        Image(uiImage: image)
            .resizable()
            .scaledToFit()
            .overlay {
                GeometryReader { area in
                    Circle()
                        .strokeBorder(.white, lineWidth: 3)
                        .shadow(radius: 3)
                        .frame(width: marker, height: marker)
                        .position(
                            x: (focus.x + 1) / 2 * area.size.width, y: (1 - focus.y) / 2 * area.size.height)
                    Color.clear
                        .contentShape(Rectangle())
                        .gesture(
                            DragGesture(minimumDistance: 0).onChanged { move(to: $0.location, in: area.size) })
                }
                // Left and right are those of the picture, in every language.
                .environment(\.layoutDirection, .leftToRight)
            }
            .frame(maxHeight: 420)
            .accessibilityElement()
            .accessibilityLabel("Focal Point")
            .accessibilityValue(
                Text(
                    "\(Text((focus.x + 1) / 2, format: .percent.precision(.fractionLength(0)))) from the left, \(Text((1 - focus.y) / 2, format: .percent.precision(.fractionLength(0)))) from the top"
                )
            )
            .accessibilityAction(named: "Move Left") { nudge(x: -0.1, y: 0) }
            .accessibilityAction(named: "Move Right") { nudge(x: 0.1, y: 0) }
            .accessibilityAction(named: "Move Up") { nudge(x: 0, y: 0.1) }
            .accessibilityAction(named: "Move Down") { nudge(x: 0, y: -0.1) }
    }

    /// The square of a post with several pictures, cut around the point.
    private func crop(_ image: UIImage) -> some View {
        let side: CGFloat = 160
        let scale = side / max(1, min(image.size.width, image.size.height))
        let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        return Image(uiImage: image)
            .resizable()
            .frame(width: size.width, height: size.height)
            .offset(
                x: FocalCrop.offset(length: size.width, window: side, focus: focus.x),
                y: FocalCrop.offset(length: size.height, window: side, focus: -focus.y)
            )
            .frame(width: side, height: side)
            .clipShape(RoundedRectangle(cornerRadius: 12))
            .accessibilityHidden(true)
    }

    private func move(to location: CGPoint, in size: CGSize) {
        guard size.width > 0, size.height > 0 else { return }
        set(x: location.x / size.width * 2 - 1, y: 1 - location.y / size.height * 2)
    }

    private func nudge(x: Double, y: Double) { set(x: focus.x + x, y: focus.y + y) }

    private func set(x: Double, y: Double) {
        var moved = AttachmentFocus()
        moved.x = min(1, max(-1, x))
        moved.y = min(1, max(-1, y))
        point = moved
    }
}

enum FocalCrop {
    /// How far a picture `length` long moves from the center of a `window`, so that `focus` (-1 to 1) is as near to
    /// the center as the picture's edges allow.
    static func offset(length: CGFloat, window: CGFloat, focus: Double) -> CGFloat {
        let spare = max(0, (length - window) / 2)
        return min(spare, max(-spare, -focus * length / 2))
    }
}
