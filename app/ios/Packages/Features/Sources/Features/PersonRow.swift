import Domain
import SwiftUI

/// A person in a list: picture, name and handle on one line each, `details` under them, and `accessory`, an action or
/// a state, at the trailing edge. At accessibility text sizes the accessory goes under the name, where it has room.
///
/// As the label of a link or a button the row leads to one place. A button in the accessory needs a style of its own,
/// so that it does not take the tap of the row, and `open` in place of an outer button, which would take its taps.
struct PersonRow<Details: View, Accessory: View>: View {
    let account: Account
    var open: (() -> Void)?
    /// Puts an accessory that is too wide for the trailing edge under the name at every text size.
    var accessoryBelow = false
    @ViewBuilder let details: () -> Details
    @ViewBuilder let accessory: () -> Accessory
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 44
    private let spacing: CGFloat = 12

    var body: some View {
        let below = accessoryBelow || dynamicTypeSize.isAccessibilitySize
        let layout =
            below
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: spacing))
        layout {
            if let open {
                Button(action: open) { person }.buttonStyle(.plain)
            } else {
                person
            }
            accessory().padding(.leading, below ? avatarSize + spacing : 0)
        }
        .menuRowSeparator()
    }

    private var person: some View {
        HStack(spacing: spacing) {
            Avatar(url: account.avatar).frame(width: avatarSize, height: avatarSize)
            VStack(alignment: .leading, spacing: 2) {
                Group {
                    RunsText(runs: account.displayName, textStyle: .headline)
                    if let handle = account.handle {
                        HandleText(address: handle).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? 3 : 1)
                details().font(.footnote).foregroundStyle(.secondary)
            }
        }
        // Not on the accessory, whose buttons keep their tint. A button around the row would tint the name.
        .foregroundStyle(Color.primary)
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
    }
}

extension PersonRow where Details == EmptyView {
    init(
        account: Account, open: (() -> Void)? = nil, accessoryBelow: Bool = false,
        @ViewBuilder accessory: @escaping () -> Accessory
    ) {
        self.init(
            account: account, open: open, accessoryBelow: accessoryBelow, details: { EmptyView() },
            accessory: accessory)
    }
}

extension PersonRow where Details == EmptyView, Accessory == EmptyView {
    init(account: Account, open: (() -> Void)? = nil) {
        self.init(account: account, open: open, details: { EmptyView() }, accessory: { EmptyView() })
    }
}

/// A row of people that leads to the profile. It has no chevron, which would push the accessory from the edge.
struct ProfileLink<Label: View>: View {
    let account: Account
    @ViewBuilder let label: () -> Label

    var body: some View {
        NavigationLink(value: SocialRoute.profile(account.id), label: label)
            .navigationLinkIndicatorVisibility(.hidden)
            .menuRowSeparator()
    }
}
