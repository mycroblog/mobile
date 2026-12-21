import AVFoundation
import Accessibility
import SwiftUI
import UIKit
import Vision
import VisionKit

/// Only the camera preview is mounted while this scene is active. No frame is stored.
struct LoginScanner: View {
    let accept: (String?) -> Bool
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var status = Status.checking

    private enum Status { case checking, scanning, denied, unavailable, invalid, finished }

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("Scan QR Code")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel", role: .cancel) {
                            status = .finished
                            dismiss()
                        }
                    }
                }
        }
        .task(id: scenePhase) {
            guard status != .invalid, status != .finished else { return }
            status = .checking
            guard scenePhase == .active else { return }
            await checkCamera()
        }
    }

    @ViewBuilder private var content: some View {
        switch status {
        case .checking, .finished:
            ProgressView()
        case .scanning:
            if scenePhase == .active {
                ScannerPreview { result in
                    guard status == .scanning, scenePhase == .active else { return }
                    switch result {
                    case .unavailable:
                        status = .unavailable
                    case .payload(let value):
                        guard accept(value) else {
                            status = .invalid
                            return
                        }
                        status = .finished
                        dismiss()
                    }
                }
                .accessibilityHidden(true)
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    Text("Point the camera at a mycroblog sign-in QR code.")
                        .multilineTextAlignment(.center)
                        .padding()
                        .frame(maxWidth: .infinity)
                        .background(.bar)
                        .onAppear {
                            AccessibilityNotification.Announcement(
                                String(localized: "Point the camera at a mycroblog sign-in QR code.")
                            ).post()
                        }
                }
            }
        case .invalid:
            ContentUnavailableView {
                Label("Invalid QR Code", systemImage: "qrcode")
            } description: {
                Text("Scan a mycroblog sign-in code or enter the server address manually.")
            } actions: {
                retry
            }
            .onAppear { AccessibilityNotification.Announcement(String(localized: "Invalid QR Code")).post() }
        case .denied, .unavailable:
            ContentUnavailableView {
                Label("Camera Access Unavailable", systemImage: "camera")
            } description: {
                if status == .denied {
                    Text("Allow camera access in Settings or enter the server address manually.")
                } else {
                    Text("The camera can’t scan right now. Try again or enter the server address manually.")
                }
            } actions: {
                if status == .denied {
                    Button("Open Settings") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                } else {
                    retry
                }
            }
        }
    }

    private var retry: some View {
        Button("Try Again") { Task { await checkCamera() } }
            .buttonStyle(.borderedProminent)
    }

    private func checkCamera() async {
        guard DataScannerViewController.isSupported else {
            status = .unavailable
            return
        }
        if AVCaptureDevice.authorizationStatus(for: .video) == .notDetermined {
            _ = await AVCaptureDevice.requestAccess(for: .video)
        }
        guard !Task.isCancelled, scenePhase == .active, status != .finished else { return }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: status = DataScannerViewController.isAvailable ? .scanning : .unavailable
        case .denied: status = .denied
        default: status = .unavailable
        }
    }
}

/// A single result ends the capture before the server confirmation becomes available.
private struct ScannerPreview: UIViewControllerRepresentable {
    enum Result {
        case payload(String?)
        case unavailable
    }
    let receive: (Result) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(receive: receive) }

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: [.qr])],
            isHighFrameRateTrackingEnabled: false, isHighlightingEnabled: true)
        scanner.delegate = context.coordinator
        Task { @MainActor [weak scanner, weak coordinator = context.coordinator] in
            guard let scanner, let coordinator, scanner.delegate != nil else { return }
            do {
                try scanner.startScanning()
            } catch {
                coordinator.finish(scanner, .unavailable)
            }
        }
        return scanner
    }

    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {}

    static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) {
        scanner.delegate = nil
        scanner.stopScanning()
    }

    @MainActor final class Coordinator: DataScannerViewControllerDelegate {
        let receive: (Result) -> Void

        init(receive: @escaping (Result) -> Void) { self.receive = receive }

        func dataScanner(
            _ dataScanner: DataScannerViewController, didAdd items: [RecognizedItem], allItems: [RecognizedItem]
        ) {
            for case .barcode(let code) in items {
                finish(dataScanner, .payload(code.payloadStringValue))
                return
            }
        }

        func dataScanner(
            _ dataScanner: DataScannerViewController,
            becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable
        ) {
            finish(dataScanner, .unavailable)
        }

        func finish(_ scanner: DataScannerViewController, _ result: Result) {
            guard scanner.delegate != nil else { return }
            scanner.delegate = nil
            scanner.stopScanning()
            receive(result)
        }
    }
}
