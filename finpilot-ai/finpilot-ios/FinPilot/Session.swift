import AuthenticationServices
import Foundation
import Security
import UIKit

/// The signed-in account's token. It is kept in this device's keychain and never leaves in a backup.
final class Session: @unchecked Sendable {
    static let shared = Session()

    static let server = (Bundle.main.object(forInfoDictionaryKey: "FinPilotServer") as? String ?? "").trimmingCharacters(in: CharacterSet(charactersIn: "/"))

    private let item: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "finpilot-session"]

    private init() {
        // The keychain outlives a deleted app. A new installation starts signed out.
        if !UserDefaults.standard.bool(forKey: "installed") {
            clear()
            UserDefaults.standard.set(true, forKey: "installed")
        }
    }

    var token: String? {
        var found: CFTypeRef?
        let query = item.merging([kSecReturnData as String: true]) { $1 }
        guard SecItemCopyMatching(query as CFDictionary, &found) == errSecSuccess, let data = found as? Data else { return nil }
        return String(decoding: data, as: UTF8.self)
    }

    func save(_ token: String) throws {
        clear()
        // Readable while locked, so a bank message can be sent when it arrives.
        let new = item.merging([kSecValueData as String: Data(token.utf8), kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]) { $1 }
        guard SecItemAdd(new as CFDictionary, nil) == errSecSuccess else { throw ApiError(message: "Could not save the sign-in on this iPhone.") }
    }

    func clear() { SecItemDelete(item as CFDictionary) }
}

/// Google sign-in in the system's browser sheet. Google does not allow it inside an app.
@MainActor
final class SignIn: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var running: ASWebAuthenticationSession?

    /// Returns false when the person closed the sheet.
    func start(connectGmail: Bool = false) async throws -> Bool {
        let verifier = random(), state = random()
        var address = URLComponents(string: Session.server + "/api/v1/app/sign-in")!
        address.queryItems = [URLQueryItem(name: "challenge", value: sha256(verifier)), URLQueryItem(name: "state", value: state),
                              URLQueryItem(name: "reconnect", value: String(connectGmail))]
        let link: URL
        do {
            link = try await withCheckedThrowingContinuation { answer in
                let session = ASWebAuthenticationSession(url: address.url!, callback: .customScheme("finpilot")) { url, error in
                    if let url { answer.resume(returning: url) } else { answer.resume(throwing: error ?? ApiError(message: "Google sign-in was not completed.")) }
                }
                session.presentationContextProvider = self
                running = session
                session.start()
            }
        } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
            return false
        }
        let answer = URLComponents(url: link, resolvingAgainstBaseURL: false)?.queryItems ?? []
        guard answer.first(where: { $0.name == "state" })?.value == state, let code = answer.first(where: { $0.name == "code" })?.value else {
            throw ApiError(message: "Google sign-in was not completed. Please try again.")
        }
        let previous = Session.shared.token
        try Session.shared.save(await Api.shared.exchange(code: code, verifier: verifier, device: UIDevice.current.model))
        // Connecting Gmail makes a new token, so the old one is ended.
        if let previous { try? await Api.shared.signOut(previous) }
        return true
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.flatMap(\.windows).first { $0.isKeyWindow } ?? ASPresentationAnchor(windowScene: scenes[0])
    }

    private func random() -> String {
        Data((0..<32).map { _ in UInt8.random(in: .min ... .max) }).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
}
