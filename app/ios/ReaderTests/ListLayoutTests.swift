import Domain
import Foundation
import SwiftUI
import Testing
import UIKit

@testable import Features

/// Where the rows of a list stand in a window whose safe area leaves out a sidebar or a camera (#265). Only a laid out
/// list tells: what its margins are measured from is not in the documentation of SwiftUI.
@MainActor
@Suite(.serialized)
struct ListLayoutTests {
    /// Shows `view` in a room of its own inside a window, whose size and safe area a test chooses on any device: the
    /// system keeps the size of a window on an iPhone.
    private static func showing(_ view: some View, act: (UIViewController) async throws -> Void) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let root = UIViewController()
        let host = UIHostingController(rootView: view)
        window.rootViewController = root
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        root.addChild(host)
        root.view.addSubview(host.view)
        host.didMove(toParent: root)
        try await act(host)
    }

    private struct Rows: View {
        let plain: Bool
        var body: some View {
            NavigationStack {
                if plain { list.listStyle(.plain) } else { list }
            }
        }
        private var list: some View { AlignedList { Section { ForEach(0..<3) { Text(verbatim: "Row \($0)") } } } }
    }

    /// The state of a list in the place of its rows.
    private struct Empty: View {
        let plain: Bool
        let height: (CGFloat) -> Void
        var body: some View {
            if plain { list.listStyle(.plain) } else { list }
        }
        private var list: some View {
            AlignedList {
                Text(verbatim: "Nothing").listState(.below).onGeometryChange(for: CGFloat.self) {
                    $0.size.height
                } action: {
                    height($0)
                }
            }
        }
    }

    /// Both kinds of list keep the same room for it, and follow the window (#266).
    @Test(arguments: [false, true]) func anEmptyListSaysSoInTheMiddleOfItsRoom(plain: Bool) async throws {
        var height: CGFloat = 0
        try await Self.showing(Empty(plain: plain) { height = $0 }) { host in
            for tall in [900, 500] as [CGFloat] {
                host.view.frame = CGRect(x: 0, y: 0, width: 800, height: tall)
                let matches = await eventually {
                    let safe = host.view.safeAreaInsets
                    return abs(height - (tall - safe.top - safe.bottom) * 0.6) < 2
                }
                #expect(matches, "\(height) in \(tall) with \(host.view.safeAreaInsets)")
            }
        }
    }

    /// The room beside the rows at the left and the right side, from the edges of the safe area.
    private static func gaps(in host: UIView) -> [CGFloat]? {
        func lists(_ view: UIView) -> [UICollectionView] {
            (view as? UICollectionView).map { [$0] } ?? view.subviews.flatMap(lists)
        }
        guard let cell = lists(host).first?.visibleCells.first else { return nil }
        let frame = cell.convert(cell.bounds, to: host)
        let safe = host.safeAreaInsets
        return [frame.minX - safe.left, host.bounds.width - safe.right - frame.maxX]
    }

    @Test(arguments: [false, true]) func theColumnStandsInTheMiddleOfTheSafeArea(plain: Bool) async throws {
        // The same list turns, stands beside a sidebar and without it, and leaves room for a camera at one side.
        let rooms: [(width: CGFloat, left: CGFloat, right: CGFloat)] = [
            (1032, 0, 0), (1376, 280, 0), (1376, 0, 0), (1100, 280, 0), (1100, 0, 120), (1376, 280, 0),
        ]
        try await Self.showing(Rows(plain: plain).environment(\.dynamicTypeSize, .large)) { host in
            for room in rooms {
                host.view.frame = CGRect(x: 0, y: 0, width: room.width, height: 600)
                host.additionalSafeAreaInsets = UIEdgeInsets(top: 0, left: room.left, bottom: 0, right: room.right)
                let centred = await eventually {
                    let safe = host.view.safeAreaInsets
                    let margin = (room.width - safe.left - safe.right - ReadableWidth.standard) / 2
                    return safe.left >= room.left && safe.right >= room.right
                        && Self.gaps(in: host.view)?.allSatisfy { abs($0 - margin) < 1 } == true
                }
                #expect(
                    centred, "\(room): \(String(describing: Self.gaps(in: host.view))), \(host.view.safeAreaInsets)")
            }
        }
    }
}
