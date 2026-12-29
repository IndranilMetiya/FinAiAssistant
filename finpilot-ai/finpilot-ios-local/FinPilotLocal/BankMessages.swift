import AppIntents
import Foundation

/// Decides which messages FinPilot looks at. The same rules as the other FinPilot apps.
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

/// The action a Shortcuts automation runs when a bank message arrives. iOS does not let apps read messages themselves.
struct AddBankMessage: AppIntent {
    static let title: LocalizedStringResource = "Add bank message"
    static let description = IntentDescription("Reads a bank message about a payment on this iPhone. OTPs and other messages are ignored.")

    @Parameter(title: "Message", inputOptions: String.IntentInputOptions(multiline: true))
    var message: String

    @Parameter(title: "Sender")
    var sender: String?

    static var parameterSummary: some ParameterSummary { Summary("Add bank message \(\.$message)") { \.$sender } }

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<String> {
        .result(value: AppModel.shared.add(message, sender: sender, received: .now).text)
    }
}
