import SwiftUI

@main
struct FinPilotApp: App {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            MainView()
                .environment(model)
                .tint(.brand)
                // The website has light colours only.
                .preferredColorScheme(model.signedIn ? .light : .dark)
                .onChange(of: phase, initial: true) { if phase == .active { Task { await model.resume() } } }
        }
    }
}
