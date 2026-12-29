import SwiftUI

@main
struct FinPilotLocalApp: App {
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            MainView()
                .environment(AppModel.shared)
                .tint(.brand)
                // The website has light colours only.
                .preferredColorScheme(.light)
                .onChange(of: phase, initial: true) { if phase == .active { AppModel.shared.resume() } }
        }
    }
}
