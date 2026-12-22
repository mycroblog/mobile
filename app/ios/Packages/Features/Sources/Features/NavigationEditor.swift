import Domain
import SwiftUI

/// Present above the tab container so moving Settings across the divider cannot tear down its own editor.
struct NavigationEditor: View {
    let session: ReaderSession
    let account: SignedInAccount
    @Environment(\.dismiss) private var dismiss

    private var order: NavigationOrder { session.navigationOrder(in: account.context) }
    private var sidebar: NavigationLayout { session.navigationLayout(in: account.context, compact: false) }
    private var phone: NavigationLayout { session.navigationLayout(in: account.context, compact: true) }

    var body: some View {
        NavigationStack {
            AlignedList {
                Section {
                    ForEach(order.rows, id: \.self) { row in
                        entry(row).menuRowSeparator()
                    }
                    .onMove(perform: move)
                } header: {
                    HandleText(address: account.address).textCase(nil)
                } footer: {
                    Text(
                        "Drag a row or use the arrows. The first four available items above the divider appear in the compact tab bar. Your changes apply to this account on this device."
                    )
                }
                Section {
                    Button("Use Server Order") {
                        session.navigationPreferences.save(nil, in: account.context)
                    }
                    .disabled(!session.navigationPreferences.customized(account.context))
                    .accessibilityIdentifier("navigation-reset")
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Customize Navigation")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
    }

    private func entry(_ row: NavigationOrder.Row) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack {
                label(row).fixedSize(horizontal: true, vertical: false)
                Spacer()
                controls(row)
            }
            VStack(alignment: .leading) {
                label(row)
                controls(row)
            }
        }
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder private func label(_ row: NavigationOrder.Row) -> some View {
        switch row {
        case .divider:
            Label("More Menu Below", systemImage: "line.3.horizontal.decrease")
                .foregroundStyle(.tint)
                .font(.headline)
        case .place(let item):
            VStack(alignment: .leading) {
                Label(item.title, systemImage: item.systemImage)
                Group {
                    if !sidebar.contains(item) {
                        Text("Unavailable on this server")
                    } else if sidebar.menu.contains(item) {
                        Text("More")
                    } else if phone.menu.contains(item) {
                        Text("Sidebar · More on compact screens")
                    } else {
                        Text("Sidebar and Tab Bar")
                    }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
        }
    }

    private func controls(_ row: NavigationOrder.Row) -> some View {
        let identifier =
            switch row {
            case .divider: "divider"
            case .place(let item): item.rawValue
            }
        return HStack {
            Button("Move Up", systemImage: "arrow.up") { shift(row, -1) }
                .accessibilityIdentifier("navigation-\(identifier)-up")
                .disabled(order.rows.first == row)
            Button("Move Down", systemImage: "arrow.down") { shift(row, 1) }
                .accessibilityIdentifier("navigation-\(identifier)-down")
                .disabled(order.rows.last == row)
        }
        .buttonStyle(.bordered)
        .labelStyle(.iconOnly)
    }

    private func shift(_ row: NavigationOrder.Row, _ offset: Int) {
        var updated = order
        updated.move(row, by: offset)
        session.navigationPreferences.save(updated, in: account.context)
    }

    private func move(_ source: IndexSet, _ destination: Int) {
        var rows = order.rows
        rows.move(fromOffsets: source, toOffset: destination)
        session.navigationPreferences.save(NavigationOrder(rows: rows), in: account.context)
    }
}
