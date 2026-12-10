import SwiftUI
import Shared

@main
struct iOSApp: App {
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            ZStack {
                ComposeView().ignoresSafeArea()
                // Covers the app as it resigns active, so the app-switcher snapshot, which iOS keeps
                // outside the app's files, never shows a chat.
                if scenePhase != .active {
                    Color(.systemBackground).ignoresSafeArea()
                }
            }
        }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
