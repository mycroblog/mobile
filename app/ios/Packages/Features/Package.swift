// swift-tools-version: 6.2
// The screens of the app, from the root container down. It is UI, so the default isolation is MainActor
// (ADR-0009 §7). Screens use the design system and Domain's reader contracts. The app supplies their implementations.
import PackageDescription

let isolation: [SwiftSetting] = [
    .defaultIsolation(MainActor.self),
    .enableUpcomingFeature("NonisolatedNonsendingByDefault"),
    .enableUpcomingFeature("InferIsolatedConformances"),
]

let package = Package(
    name: "Features",
    platforms: [.iOS(.v26)],
    products: [.library(name: "Features", targets: ["Features"])],
    dependencies: [
        .package(path: "../Domain"),
        .package(path: "../DesignSystem"),
    ],
    targets: [
        .target(
            name: "Features",
            dependencies: ["Domain", "DesignSystem"],
            swiftSettings: isolation
        ),
        .testTarget(
            name: "FeaturesUnitTests",
            dependencies: ["Features", "Domain"],
            swiftSettings: isolation
        ),
    ]
)
