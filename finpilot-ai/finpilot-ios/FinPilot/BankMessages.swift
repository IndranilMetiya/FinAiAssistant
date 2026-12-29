import AppIntents
import Foundation

/// Decides on the phone which messages may leave it. The same rules as the Android app.
enum BankMessage {
    private static let money = #"(?:\bRs\.?|\bINR|₹)\s*\d"#
    private static let moved = #"\b(?:debited|credited|spent|paid|sent|received|withdrawn|deposited|purchase|transferred|txn|transaction|dr|cr)\b"#
    private static let secret = #"\b(?:otp|one[\s-]?time\s+(?:password|pin)|verification\s+code|passcode|cvv)\b"#
    // Many payment alerts end with "Never share your OTP"; those are not OTP messages.
    private static let warning = #"\b(?:do\s*n[o'’]?t|never|not)\s+(?:ever\s+)?(?:share|disclose|reveal)[^.!]*|\b(?:bank|we)\s+never\s+asks?[^.!]*"#
    private static let options: String.CompareOptions = [.regularExpression, .caseInsensitive]

    /// Banks send from names such as VM-HDFCBK. People send from phone numbers. Shortcuts may not tell who sent it.
    static func accepts(_ body: String, sender: String? = nil) -> Bool {
        if let sender, !sender.isEmpty, !sender.contains(where: \.isLetter) || sender.count > 64 { return false }
        return body.utf16.count <= 2000 && body.range(of: money, options: options) != nil && body.range(of: moved, options: options) != nil
            && body.replacingOccurrences(of: warning, with: "", options: options).range(of: secret, options: options) == nil
    }
}

/// Bank messages that could not be sent yet. They wait on the phone, encrypted by iOS, until the server answers.
actor Outbox {
    static let shared = Outbox()

    struct Message: Codable, Equatable {
        let body: String
        let sender: String?
        let receivedAt: String
        // Kept for every attempt, so a message is never added twice.
        let id: String
    }

    private let file = URL.applicationSupportDirectory.appending(path: "bank-messages.json")
    private var running: Task<Void, Never>?
    private var asked: Set<String> = []
    private var answers: [String: String] = [:]

    private var waiting: [Message] {
        get { (try? JSONDecoder().decode([Message].self, from: Data(contentsOf: file))) ?? [] }
        set {
            try? FileManager.default.createDirectory(at: .applicationSupportDirectory, withIntermediateDirectories: true)
            if newValue.isEmpty { try? FileManager.default.removeItem(at: file); return }
            try? JSONEncoder().encode(newValue).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            var kept = file
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? kept.setResourceValues(values)
        }
    }

    var count: Int { waiting.count }

    func clear() { waiting = [] }

    /// Returns the id to ask about with send.
    func add(_ body: String, sender: String?) -> String {
        let id = "ios-" + UUID().uuidString.lowercased()
        waiting.append(Message(body: body, sender: sender, receivedAt: timestamp(.now), id: id))
        return id
    }

    /// Sends everything that waits. Returns what the server said about one message, or nil when it is still waiting.
    @discardableResult
    func send(_ id: String? = nil) async -> String? {
        if let id { asked.insert(id) }
        // The app and a shortcut can ask at the same moment. Only one of them sends.
        while let running { await running.value }
        if !waiting.isEmpty {
            let task = Task { await deliver() }
            running = task
            await task.value
        }
        guard let id else { return nil }
        asked.remove(id)
        return answers.removeValue(forKey: id)
    }

    private func deliver() async {
        defer { running = nil }
        while let next = waiting.first {
            let answer: String
            do {
                answer = try await Api.shared.sendSms(next.body, sender: next.sender, receivedAt: next.receivedAt, id: next.id).message
            } catch let error as ApiError where (400..<500).contains(error.status) && error.status != 401 {
                // One message the server cannot handle must not block the ones after it.
                answer = error.message
            } catch {
                return
            }
            if asked.contains(next.id) { answers[next.id] = answer }
            waiting.removeAll { $0.id == next.id }
        }
    }
}

/// The action a Shortcuts automation runs when a bank message arrives. iOS does not let apps read messages themselves.
struct AddBankMessage: AppIntent {
    static let title: LocalizedStringResource = "Add bank message"
    static let description = IntentDescription("Sends a bank message about a payment to Review. OTPs and other messages are ignored and stay on this iPhone.")

    @Parameter(title: "Message", inputOptions: String.IntentInputOptions(multiline: true))
    var message: String

    @Parameter(title: "Sender")
    var sender: String?

    static var parameterSummary: some ParameterSummary { Summary("Add bank message \(\.$message)") { \.$sender } }

    func perform() async throws -> some IntentResult & ReturnsValue<String> {
        guard Session.shared.token != nil else { return .result(value: "Sign in to FinPilot first.") }
        guard BankMessage.accepts(message, sender: sender) else { return .result(value: "Ignored. It is not about a payment.") }
        let id = await Outbox.shared.add(message, sender: sender)
        return .result(value: await Outbox.shared.send(id) ?? "Saved. FinPilot sends it when the server can be reached.")
    }
}
