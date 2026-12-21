import AVFoundation
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// The system camera returns a confirmed still. Nothing is saved to the photo library.
struct TakePhotoButton: View {
    let usePhoto: (Data) -> Void
    @State private var requesting = false
    @State private var presenting = false
    @State private var captured: UIImage?
    @State private var denied = false
    @State private var failed = false

    private var available: Bool {
        UIImagePickerController.isSourceTypeAvailable(.camera)
            && UIImagePickerController.availableMediaTypes(for: .camera)?.contains(UTType.image.identifier) == true
    }

    var body: some View {
        if available {
            Button("Take Photo", systemImage: "camera") {
                requesting = true
                Task {
                    defer { requesting = false }
                    var status = AVCaptureDevice.authorizationStatus(for: .video)
                    if status == .notDetermined {
                        _ = await AVCaptureDevice.requestAccess(for: .video)
                        status = AVCaptureDevice.authorizationStatus(for: .video)
                    }
                    guard status == .authorized else {
                        denied = true
                        return
                    }
                    if available { presenting = true } else { failed = true }
                }
            }
            .disabled(requesting)
            .fullScreenCover(isPresented: $presenting, onDismiss: finish) {
                StillCamera { image in
                    captured = image
                    presenting = false
                }
                .ignoresSafeArea()
            }
            .alert("Camera Access Unavailable", isPresented: $denied) {
                if AVCaptureDevice.authorizationStatus(for: .video) == .denied {
                    Button("Open Settings") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Allow camera access in Settings or choose an existing photo.")
            }
            .alert("Could Not Capture Photo", isPresented: $failed) { Button("OK") {} }
        }
    }

    private func finish() {
        guard let image = captured else { return }
        captured = nil
        guard let data = image.jpegData(compressionQuality: 0.9) else {
            failed = true
            return
        }
        usePhoto(data)
    }
}

private struct StillCamera: UIViewControllerRepresentable {
    let finish: (UIImage?) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(finish: finish) }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.mediaTypes = [UTType.image.identifier]
        picker.cameraCaptureMode = .photo
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ picker: UIImagePickerController, context: Context) {}

    @MainActor final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        private let finish: (UIImage?) -> Void

        init(finish: @escaping (UIImage?) -> Void) { self.finish = finish }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { finish(nil) }

        func imagePickerController(
            _ picker: UIImagePickerController,
            didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]
        ) {
            finish(info[.originalImage] as? UIImage)
        }
    }
}
