import SwiftUI
import UIKit

private enum AppIcon: String, CaseIterable, Identifiable {
    case primary = "AppIcon"
    case amber = "AppIconAmberTerminal"
    case sea = "AppIconDeepSea"
    case lavender = "AppIconLavenderReading"
    case matcha = "AppIconMatcha"
    case sakura = "AppIconSakura"
    case sumi = "AppIconSumi"

    var id: String { rawValue }
    var alternateName: String? { self == .primary ? nil : rawValue }

    var title: LocalizedStringKey {
        switch self {
        case .primary: "Default"
        case .amber: "Amber Terminal"
        case .sea: "Deep Sea"
        case .lavender: "Lavender Reading"
        case .matcha: "Matcha"
        case .sakura: "Sakura"
        case .sumi: "Sumi"
        }
    }

    func preview(size: CGFloat) -> some View {
        Image(rawValue + "Preview", bundle: .main)
            .resizable().frame(width: size, height: size)
            .clipShape(.rect(cornerRadius: size * 0.23))
            .accessibilityHidden(true)
    }
}

struct AppIconSetting: View {
    @Environment(\.scenePhase) private var phase
    @State private var selected = AppIcon.primary
    @State private var changing = false
    @State private var failed = false

    var body: some View {
        if UIApplication.shared.supportsAlternateIcons {
            NavigationLink {
                choices
            } label: {
                HStack {
                    selected.preview(size: 32)
                    Text("App Icon")
                    Spacer()
                    Text(selected.title).foregroundStyle(.secondary)
                }
            }
            .onAppear(perform: refresh)
            .onChange(of: phase) { _, value in if value == .active { refresh() } }
        }
    }

    private var choices: some View {
        AlignedList {
            ForEach(AppIcon.allCases) { icon in
                Button {
                    choose(icon)
                } label: {
                    HStack(spacing: 16) {
                        icon.preview(size: 56)
                        Text(icon.title).foregroundStyle(.primary)
                        Spacer()
                        if selected == icon {
                            Image(systemName: "checkmark").fontWeight(.semibold).accessibilityHidden(true)
                        }
                    }
                    .contentShape(Rectangle())
                }
                .accessibilityAddTraits(selected == icon ? .isSelected : [])
                .menuRowSeparator()
            }
        }
        .navigationTitle("App Icon")
        .navigationBarTitleDisplayMode(.inline)
        .disabled(changing)
        .onAppear(perform: refresh)
        .onChange(of: phase) { _, value in if value == .active { refresh() } }
        .alert("Could Not Change App Icon", isPresented: $failed) {
            Button("OK", role: .cancel) {}
        }
    }

    private func refresh() {
        selected = UIApplication.shared.alternateIconName.flatMap(AppIcon.init(rawValue:)) ?? .primary
    }

    private func choose(_ icon: AppIcon) {
        guard phase == .active, !changing, selected != icon else { return }
        changing = true
        Task {
            defer {
                refresh()
                changing = false
            }
            do {
                try await UIApplication.shared.setAlternateIconName(icon.alternateName)
            } catch {
                failed = true
            }
        }
    }
}
