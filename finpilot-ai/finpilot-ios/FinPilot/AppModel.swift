import Foundation
import Observation

@MainActor @Observable
final class AppModel {
    private(set) var signedIn = Session.shared.token != nil
    private(set) var signingIn = false
    private(set) var user: User?
    private(set) var month = Month()
    private(set) var overview: Overview?
    private(set) var allTime: AllTime?
    private(set) var waiting: [WaitingPayment]?
    private(set) var alerts: [StatementAlert] = []
    private(set) var syncing = false
    /// True while a change is being saved. Only one runs at a time.
    private(set) var saving = false
    private(set) var error: String?
    private(set) var unsentMessages = 0
    var message: String?
    /// Stays visible in the bell until it is closed.
    var alertResult: String?
    /// The last statement chosen on this iPhone.
    var uploaded: StatementResult?
    var uploadProblem: String?

    private let signInSheet = SignIn()
    private var loading: Task<Void, Never>?
    private var api: Api { .shared }

    /// Called whenever the app comes to the front.
    func resume() async {
        guard signedIn else { return }
        await Outbox.shared.send()
        await refresh()
    }

    func refresh() async {
        loading?.cancel()
        let task = Task { await load() }
        loading = task
        await task.value
    }

    private func load() async {
        let wanted = month
        do {
            async let account = api.me()
            async let page = api.overview(wanted.text)
            async let history = api.allTime()
            async let rows = api.waiting()
            async let statements = api.statementAlerts()
            let all = try await (account, page, history, rows, statements)
            guard !Task.isCancelled, signedIn else { return }
            (user, overview, allTime, waiting, alerts) = all
            error = nil
        } catch let problem as ApiError {
            if Task.isCancelled { return }
            if problem.status == 401 { await signedOut() } else { error = problem.message }
        } catch {}
        unsentMessages = await Outbox.shared.count
    }

    /// Spending of one month for the pie chart, or nil when it could not be loaded.
    func categories(_ month: String) async -> [CategoryTotal]? { try? await api.categories(month) }

    func show(_ other: Month) {
        guard other <= Month(), other != month else { return }
        month = other
        overview = nil
        Task { await refresh() }
    }

    func signIn(connectGmail: Bool = false) {
        guard !signingIn else { return }
        signingIn = true
        Task {
            do {
                if try await signInSheet.start(connectGmail: connectGmail) {
                    signedIn = true
                    user = nil
                    message = nil
                    await refresh()
                }
            } catch let problem as ApiError {
                message = problem.message
            } catch {
                message = "Google sign-in could not be opened. Please try again."
            }
            signingIn = false
        }
    }

    func signOut() {
        let token = Session.shared.token
        Task {
            await signedOut()
            message = "Signed out."
            if let token { try? await api.signOut(token) }
        }
    }

    private func signedOut() async {
        loading?.cancel()
        Session.shared.clear()
        signedIn = false
        (user, overview, allTime, waiting, alerts, uploaded, uploadProblem, error, alertResult) = (nil, nil, nil, nil, [], nil, nil, nil, nil)
        month = Month()
        message = "Please sign in again."
        await Outbox.shared.clear()
        unsentMessages = 0
    }

    func sync() {
        guard !syncing else { return }
        syncing = true
        Task {
            do {
                message = try await api.syncGmail()
                await refresh()
            } catch { await failed(error) }
            syncing = false
        }
    }

    func approve(_ row: Payment) { save("Approved.") { try await self.api.approve(row) } }
    func reject(_ row: Payment) { save("Rejected.") { try await self.api.reject(row) } }
    func same(_ row: Payment) { save("Combined into one payment.") { try await self.api.merge(row) } }
    func different(_ row: Payment) { save("Kept as two payments. You can approve both.") { try await self.api.keepSeparate(row) } }
    func editWaiting(_ row: Payment, _ edit: PaymentEdit, done: @escaping () -> Void) { save("Saved. Check it and approve.", done) { try await self.api.editWaiting(row.id, edit) } }
    func editConfirmed(_ row: Payment, _ edit: PaymentEdit, done: @escaping () -> Void) { save("Saved.", done) { try await self.api.editConfirmed(row.id, edit) } }
    func delete(_ row: Payment, done: @escaping () -> Void) { save("Deleted.", done) { try await self.api.delete(row) } }
    func returnToReview(_ row: Payment, done: @escaping () -> Void) { save("Moved back to Review.", done) { try await self.api.returnToReview(row) } }
    func dismiss(_ alert: StatementAlert) { save("Dismissed.") { try await self.api.dismissStatement(alert.id) } }

    func retry(_ alert: StatementAlert, password: String, remember: Bool) {
        alertResult = nil
        save(nil, failure: { self.alertResult = $0 }) {
            self.alertResult = try await self.api.retryStatement(alert.id, password: password.isEmpty ? nil : password, remember: remember && !password.isEmpty).message
        }
    }

    /// A pasted message. It must look like a payment before it is sent.
    func paste(_ text: String, done: @escaping () -> Void) {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard BankMessage.accepts(text) else { message = "This does not look like a bank message about a payment, so it was not sent."; return }
        save(nil) {
            // Its arrival time is unknown, so the server uses the date in the text. Pasting it again adds nothing.
            let result = try await self.api.sendSms(text, sender: nil, receivedAt: nil, id: nil)
            self.message = result.message
            if result.status != "UNSUPPORTED" { done() }
        }
    }

    func upload(_ file: URL, password: String, remember: Bool, done: @escaping () -> Void) {
        uploaded = nil
        uploadProblem = nil
        save(nil, failure: { self.uploadProblem = $0 }) {
            let pdf = try await Self.read(file)
            let result = try await self.api.uploadStatement(pdf, password: password, remember: remember && !password.isEmpty)
            self.uploaded = result
            if result.read { done() }
        }
    }

    private nonisolated static func read(_ file: URL) async throws -> Data {
        let opened = file.startAccessingSecurityScopedResource()
        defer { if opened { file.stopAccessingSecurityScopedResource() } }
        let limit = 5_000_000
        if let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize, size > limit { throw ApiError(message: "The statement must be smaller than 5 MB.") }
        guard let data = try? Data(contentsOf: file) else { throw ApiError(message: "Could not open the file. Choose it again.") }
        if data.count > limit { throw ApiError(message: "The statement must be smaller than 5 MB.") }
        return data
    }

    private func save(_ success: String?, _ done: @escaping () -> Void = {}, failure: ((String) -> Void)? = nil, change: @escaping () async throws -> Void) {
        guard !saving else { return }
        saving = true
        Task {
            do {
                try await change()
                if let success { message = success }
                done()
                saving = false
                await refresh()
            } catch {
                saving = false
                if let failure, let problem = error as? ApiError, problem.status != 401 { failure(problem.message) } else { await failed(error) }
                // Someone changed it on the website, or it was already saved.
                if let status = (error as? ApiError)?.status, status == 409 || status == 404 { await refresh() }
            }
        }
    }

    private func failed(_ error: Error) async {
        guard let problem = error as? ApiError else { return }
        if problem.status == 401 { await signedOut() } else { message = problem.message }
    }
}
