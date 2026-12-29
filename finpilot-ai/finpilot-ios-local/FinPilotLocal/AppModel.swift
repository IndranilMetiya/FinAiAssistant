import Foundation
import Observation

/// The file on this iPhone. iOS encrypts it, and it is part of the iPhone's own backup.
struct Shelf {
    let file: URL
    static let standard = Shelf(file: URL.applicationSupportDirectory.appending(path: "finpilot.json"))

    /// A file that exists but cannot be read is an error, never an empty book: saving would erase it.
    func load() throws -> Book {
        let data: Data
        do { data = try Data(contentsOf: file) } catch CocoaError.fileReadNoSuchFile { return Book() } catch {
            throw Problem(message: "Your payments cannot be read yet. Unlock your iPhone and try again.")
        }
        return try Book.decode(data)
    }

    func save(_ book: Book) throws {
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            // Shortcuts can add messages while the iPhone is locked, once it was unlocked after a restart.
            try book.encoded().write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        } catch { throw Problem(message: "Could not save. Check that your iPhone has free space.") }
    }
}

/// Shared by the screens and the Shortcuts action, which run in the same process.
@MainActor @Observable
final class AppModel {
    static let shared = AppModel(.standard)

    private(set) var book = Book()
    /// Why nothing can be shown or saved, if the file could not be read.
    private(set) var problem: String?
    private(set) var month = Month()
    var message: String?
    private let shelf: Shelf

    init(_ shelf: Shelf) {
        self.shelf = shelf
        load()
    }

    func load() {
        do { (book, problem) = (try shelf.load(), nil) } catch { problem = (error as? Problem)?.message ?? "Your payments could not be read." }
    }

    func resume() { if problem != nil { load() } }

    func show(_ other: Month) { if other <= Month() { month = other } }

    /// Saves the whole change or nothing.
    @discardableResult
    private func change<T>(_ edit: (inout Book) throws -> T) throws -> T {
        if problem != nil { load() }
        if let problem { throw Problem(message: problem) }
        var next = book
        let result = try edit(&next)
        if next != book { try shelf.save(next) }
        book = next
        return result
    }

    /// Returns true when it was saved.
    @discardableResult
    private func save(_ success: String?, _ edit: (inout Book) throws -> Void) -> Bool {
        do {
            try change(edit)
            if let success { message = success }
            return true
        } catch {
            message = (error as? Problem)?.message ?? "Something went wrong. Please try again."
            return false
        }
    }

    func approve(_ row: Payment) { save("Approved.") { try $0.approve(row.id) } }
    func reject(_ row: Payment) { save("Rejected.") { try $0.reject(row.id) } }
    func same(_ row: Payment) { save("Combined into one payment.") { try $0.merge(row.id) } }
    func different(_ row: Payment) { save("Kept as two payments. You can approve both.") { try $0.keepSeparate(row.id) } }
    func editWaiting(_ row: Payment, _ edit: PaymentEdit) -> Bool { save("Saved. Check it and approve.") { try $0.editWaiting(row.id, edit) } }
    func editApproved(_ row: Payment, _ edit: PaymentEdit) -> Bool { save("Saved.") { try $0.editApproved(row.id, edit) } }
    func addByHand(_ edit: PaymentEdit) -> Bool { save("Added.") { $0.addByHand(edit) } }
    func delete(_ row: Payment) -> Bool { save("Deleted.") { try $0.delete(row.id) } }
    func returnToReview(_ row: Payment) -> Bool { save("Moved back to Review.") { try $0.returnToReview(row.id) } }
    func setKnownStores(_ on: Bool) { save(nil) { $0.approveKnownStores = on } }
    func setLimit(_ limit: Decimal) { save(nil) { $0.approvalLimit = limit } }

    /// Adds a bank message and says what happened. Received is nil for pasted text.
    func add(_ text: String, sender: String?, received: Date?) -> (text: String, added: Bool) {
        guard BankMessage.accepts(text, sender: sender) else { return ("Ignored. It does not look like a bank message about a payment.", false) }
        do {
            let result = try change { try $0.add(message: text, sender: sender, received: received) }
            switch result {
            case .review: return ("Added to Review.", true)
            case .approved: return ("Added and approved, because you know this store.", true)
            case .possibleDuplicate: return ("Added to Review. You may already have this payment.", true)
            case .linked: return ("You already have this payment, so nothing was added.", true)
            case .alreadyAdded: return ("This message was already added.", true)
            }
        } catch let refused as Rejected {
            return (refused.reason == "NO_DATE" ? "This message has no date. Add the payment by hand in Activity." : "FinPilot could not read this message, so nothing was added. You can add the payment by hand in Activity.", false)
        } catch {
            return ((error as? Problem)?.message ?? "Something went wrong. Please try again.", false)
        }
    }

    /// Adds the payments of a statement, all or none.
    func add(_ statement: Statement) throws -> Book.Imported { try change { $0.add(statement) } }

    func restore(_ data: Data) {
        do {
            let restored = try Book.decode(data)
            try shelf.save(restored)
            (book, problem) = (restored, nil)
            message = "Restored \(restored.approved.count) payments."
        } catch { message = (error as? Problem)?.message ?? "Could not restore this file." }
    }
}
