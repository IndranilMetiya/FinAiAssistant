import Foundation

struct ApiError: Error {
    let message: String
    var status = 0
}

struct User: Decodable {
    let name: String?
    let email: String?
    /// An administrator allowed this account to connect Gmail.
    let gmailAccess: Bool?
    var gmail: Bool { gmailAccess == true }
}
struct Summary: Decodable {
    let recordedCredits, totalExpenses, investmentsOut, netCashFlow, refunds, transfersIn, transfersOut, cardBillPayments: Decimal
    let investmentsAwaitingDebit: Decimal?
    let transactionCount, pendingReviewCount: Int
}
struct CategoryTotal: Decodable, Equatable { let category: String; let amount: Decimal; let transactionCount: Int }
struct MerchantTotal: Decodable, Equatable { let merchant: String; let amount: Decimal; let transactionCount: Int }
struct MonthTotal: Decodable, Equatable {
    let month: String
    let recordedCredits, totalExpenses: Decimal
    let investments: Decimal?
}
struct AllTime: Decodable {
    let firstMonth, lastMonth: String?
    let transactionCount: Int
    let recordedCredits, totalExpenses, investments: Decimal
    let categories: [CategoryTotal]
    let trend: [MonthTotal]
    let merchants: [MerchantTotal]
}
struct SyncStatus: Decodable { let syncEnabled: Bool; let lastSyncStatus, lastSyncAt: String? }

/// A confirmed transaction, or one waiting for review.
struct Payment: Decodable, Identifiable, Equatable {
    let id, version: Int
    let merchant: String
    let amount: Decimal
    let category, paymentMethod: String?
    let transactionType, transactionDate: String
    let source, sources, transactionTimeSource, upiId, referenceNumber, accountLast4, status: String?
    let automaticallyApproved, reviewable, synthetic: Bool?
    var credit: Bool { transactionType == "CREDIT" }
    var dateOnly: Bool { transactionTimeSource == "DATE_ONLY" }
    var group: String { category ?? "UNCATEGORIZED" }
    var method: String { paymentMethod ?? "UNKNOWN" }
    var details: String {
        [upiId.map { "UPI \($0)" }, referenceNumber.map { "Ref \($0)" }, accountLast4.map { "Account ending \($0)" }].compactMap { $0 }.joined(separator: " · ")
    }
}
/// What the server knows about a waiting payment besides the payment itself.
struct ReviewDetail: Decodable {
    struct Match: Decodable { let merchant: String; let amount: Decimal; let transactionDate: String; let source: String? }
    let pendingId: Int
    let sources: String?
    let duplicate: Match?
}
struct WaitingPayment: Identifiable { let row: Payment; let detail: ReviewDetail?; var id: Int { row.id } }
struct PaymentEdit: Encodable {
    let version: Int
    let merchant: String
    let amount: Decimal
    let category, transactionDate, transactionType, paymentMethod: String
}
struct StatementAlert: Decodable, Identifiable {
    let id: Int
    let sender, receivedAt, message, passwordHint: String?
    let status: String
    var needsPassword: Bool { status.hasPrefix("PASSWORD_") }
}
struct StatementResult: Decodable {
    struct Unread: Decodable {}
    let status: String
    let message, bank, accountLast4: String?
    let card, verified: Bool?
    let added, autoApproved, possibleDuplicates, alreadyRecorded: Int?
    let unread: [Unread]?
    var read: Bool { status == "READ" }
    var name: String { [bank ?? "Bank", card == true ? "credit card" : nil, accountLast4.map { "ending \($0)" }].compactMap { $0 }.joined(separator: " ") }
}
struct SmsResult: Decodable { let status: String; let message: String }
struct Overview {
    let summary: Summary
    let categories: [CategoryTotal]
    let trend: [MonthTotal]
    let payments: [Payment]
    let sync: SyncStatus
}

/// Calls the same FinPilot server as the website.
final class Api: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    static let shared = Api()

    private struct Envelope<T: Decodable>: Decodable { let data: T }
    private struct Failure: Decodable { let message, detail: String? }
    private struct SyncRun: Decodable { let status: String; let importedForReview, autoApproved, statementPayments: Int? }

    // Nothing financial is written to a cache, and no cookies are used.
    private lazy var web: URLSession = {
        let settings = URLSessionConfiguration.ephemeral
        settings.urlCache = nil
        settings.httpShouldSetCookies = false
        return URLSession(configuration: settings, delegate: self, delegateQueue: nil)
    }()

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest) async -> URLRequest? { nil }

    func exchange(code: String, verifier: String, device: String) async throws -> String {
        struct Token: Decodable { let token: String }
        let answer: Token = try await call("POST", "/app/session", ["code": code, "verifier": verifier, "device": device], token: nil)
        return answer.token
    }
    func signOut(_ token: String) async throws { let _: Bool = try await call("DELETE", "/app/session", token: token) }
    func me() async throws -> User { try await call("GET", "/auth/me") }

    func overview(_ month: String) async throws -> Overview {
        async let summary: Summary = call("GET", "/dashboard/summary?month=\(month)")
        async let groups = categories(month)
        async let trend: [MonthTotal] = call("GET", "/dashboard/monthly-trend?months=6&month=\(month)")
        async let recent: [Payment] = call("GET", "/dashboard/recent-transactions?limit=100&month=\(month)")
        async let sync: SyncStatus = call("GET", "/dashboard/sync-status")
        return try await Overview(summary: summary, categories: groups, trend: trend, payments: recent, sync: sync)
    }
    func categories(_ month: String) async throws -> [CategoryTotal] { try await call("GET", "/dashboard/categories?month=\(month)") }
    func allTime() async throws -> AllTime { try await call("GET", "/dashboard/all-time") }

    func waiting() async throws -> [WaitingPayment] {
        async let rows: [Payment] = call("GET", "/pending-transactions")
        async let details: [ReviewDetail] = call("GET", "/reconciliation/pending")
        let known = try await Dictionary(details.map { ($0.pendingId, $0) }) { first, _ in first }
        return try await rows.filter { $0.synthetic != true && $0.status == "REVIEW_REQUIRED" }.map { WaitingPayment(row: $0, detail: known[$0.id]) }
    }

    func approve(_ row: Payment) async throws { try await change("POST", "/pending-transactions/\(row.id)/approve?version=\(row.version)") }
    func reject(_ row: Payment) async throws { try await change("POST", "/pending-transactions/\(row.id)/reject?version=\(row.version)") }
    func merge(_ row: Payment) async throws { try await change("POST", "/reconciliation/pending/\(row.id)/merge?version=\(row.version)") }
    func keepSeparate(_ row: Payment) async throws { try await change("POST", "/reconciliation/pending/\(row.id)/keep-separate?version=\(row.version)") }
    func editWaiting(_ id: Int, _ edit: PaymentEdit) async throws { try await change("PUT", "/pending-transactions/\(id)", edit) }
    func editConfirmed(_ id: Int, _ edit: PaymentEdit) async throws { try await change("PUT", "/transactions/\(id)", edit) }
    func delete(_ row: Payment) async throws { try await change("DELETE", "/transactions/\(row.id)?version=\(row.version)") }
    func returnToReview(_ row: Payment) async throws { try await change("POST", "/auto-approval/reopen/\(row.id)") }

    func syncGmail() async throws -> String {
        let run = try decode(SyncRun.self, await send("POST", "/gmail/sync-now", nil, "application/json", Session.shared.token))
        return syncMessage(run.status, review: run.importedForReview ?? 0, approved: run.autoApproved ?? 0, statement: run.statementPayments ?? 0)
    }

    func statementAlerts() async throws -> [StatementAlert] { try await call("GET", "/statements/emails") }
    func dismissStatement(_ id: Int) async throws { try await change("POST", "/statements/emails/\(id)/dismiss") }
    func retryStatement(_ id: Int, password: String?, remember: Bool) async throws -> StatementResult {
        struct Retry: Encodable { let password: String?; let remember: Bool }
        return try await call("POST", "/statements/emails/\(id)/retry", Retry(password: password, remember: remember))
    }

    /// The server reads the PDF and does not keep it.
    func uploadStatement(_ pdf: Data, password: String, remember: Bool) async throws -> StatementResult {
        let boundary = "finpilot-" + UUID().uuidString
        var body = Data()
        func part(_ header: String, _ value: Data) {
            body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; \(header)\r\n\r\n".utf8))
            body.append(value)
            body.append(Data("\r\n".utf8))
        }
        part("name=\"file\"; filename=\"statement.pdf\"\r\nContent-Type: application/pdf", pdf)
        if !password.isEmpty { part("name=\"password\"\r\nContent-Type: text/plain; charset=UTF-8", Data(password.utf8)) }
        body.append(Data("--\(boundary)--\r\n".utf8))
        return try decode(Envelope<StatementResult>.self, await send("POST", "/statements?remember=\(remember)", body, "multipart/form-data; boundary=\(boundary)", Session.shared.token)).data
    }

    func sendSms(_ body: String, sender: String?, receivedAt: String?, id: String?) async throws -> SmsResult {
        struct Sms: Encodable { let body: String; let sender, receivedAt, messageId: String? }
        return try await call("POST", "/sms/import", Sms(body: body, sender: sender, receivedAt: receivedAt, messageId: id))
    }

    private func change(_ method: String, _ path: String, _ body: (any Encodable)? = nil) async throws {
        _ = try await send(method, path, body.map { try JSONEncoder().encode($0) }, "application/json", Session.shared.token)
    }
    private func call<T: Decodable>(_ method: String, _ path: String, _ body: (any Encodable)? = nil) async throws -> T {
        try await call(method, path, body, token: Session.shared.token)
    }
    private func call<T: Decodable>(_ method: String, _ path: String, _ body: (any Encodable)? = nil, token: String?) async throws -> T {
        try decode(Envelope<T>.self, await send(method, path, body.map { try JSONEncoder().encode($0) }, "application/json", token)).data
    }
    private func decode<T: Decodable>(_ type: T.Type, _ data: Data) throws -> T {
        do { return try JSONDecoder().decode(type, from: data) } catch { throw ApiError(message: "FinPilot sent an unexpected answer. Update the app and the server.") }
    }

    private func send(_ method: String, _ path: String, _ body: Data?, _ type: String, _ token: String?) async throws -> Data {
        var request = URLRequest(url: URL(string: Session.server + "/api/v1" + path)!)
        request.httpMethod = method
        // A first sync can take a few minutes.
        request.timeoutInterval = path.hasPrefix("/gmail") || path.hasPrefix("/statements") ? 600 : 30
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token { request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        if let body { request.httpBody = body; request.setValue(type, forHTTPHeaderField: "Content-Type") }
        let offline = ApiError(message: "Could not reach FinPilot. Check that it is running and your iPhone is connected.")
        let data: Data, response: URLResponse
        do {
            (data, response) = try await web.data(for: request)
        } catch let error as URLError {
            throw error.code == .cancelled ? CancellationError() : offline
        }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        if status == 401 || (300..<400).contains(status) { throw ApiError(message: "Please sign in again.", status: 401) }
        if status >= 400 {
            let failure = try? JSONDecoder().decode(Failure.self, from: data)
            // 502 to 504: the website is up but Spring Boot is not.
            if (502...504).contains(status), failure == nil { throw offline }
            throw ApiError(message: failure?.message ?? failure?.detail ?? "Something went wrong (\(status)). Please try again.", status: status)
        }
        return data
    }
}
