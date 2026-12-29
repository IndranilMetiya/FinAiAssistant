import Foundation

/// One payment. Rejected ones are kept so that the same message is not added again.
struct Payment: Codable, Identifiable, Equatable {
    enum Status: String, Codable { case waiting, approved, rejected }

    let id: Int
    var merchant: String
    var amount: Decimal
    var credit: Bool
    var date: Date
    /// BANK_REPORTED, MESSAGE_RECEIVED, DATE_ONLY or USER_ENTERED.
    var timeSource: String
    var category: String
    var method: String
    var status: Status
    var upiId, reference, last4: String?
    /// Fingerprints of the messages and statement rows about this payment. The text itself is not kept.
    var messages: [String] = []
    var references: [String] = []
    /// Another payment that may be the same one.
    var duplicateOf: Int?
    var automatic = false
    /// The user chose the category of this very payment.
    var categoryConfirmed = false

    var dateOnly: Bool { timeSource == "DATE_ONLY" }
    /// Read from a message or a statement, not added by hand.
    var fromBank: Bool { !messages.isEmpty }
    var onStatement: Bool { messages.contains { $0.hasPrefix(Payment.statement) } }
    var fromSms: Bool { messages.contains { !$0.hasPrefix(Payment.statement) } }
    var source: String { !fromBank ? "Added by hand" : !onStatement ? "SMS" : fromSms ? "SMS and statement" : "Statement" }
    static let statement = "stmt-"
    var details: String {
        [upiId.map { "UPI \($0)" }, reference.map { "Ref \($0)" }, last4.map { "Account ending \($0)" }].compactMap { $0 }.joined(separator: " · ")
    }
}

struct PaymentEdit {
    var merchant: String
    var amount: Decimal
    var category: String
    var date: Date
    var credit: Bool
    var method: String
}

struct Problem: Error { let message: String }

/// Everything FinPilot keeps, with the server's rules for duplicates, known stores and totals.
struct Book: Codable, Equatable {
    enum Added: Equatable { case review, approved, possibleDuplicate, linked, alreadyAdded }
    struct Imported: Equatable { var review = 0, approved = 0, possibleDuplicates = 0, known = 0 }

    static let currentFormat = 1
    var format = Book.currentFormat
    private(set) var payments: [Payment] = []
    /// The category chosen for a store, a person or a UPI ID.
    private(set) var stores: [String: String] = [:]
    private var nextId = 1
    /// Approve payments to stores the user already reviewed, up to the limit.
    var approveKnownStores = true
    var approvalLimit: Decimal = 2000

    var waiting: [Payment] { payments.filter { $0.status == .waiting }.sorted(by: Book.newestFirst) }
    var approved: [Payment] { payments.filter { $0.status == .approved } }
    func approved(in month: Month) -> [Payment] { approved.filter { Month(of: $0.date) == month }.sorted(by: Book.newestFirst) }

    private static func newestFirst(_ a: Payment, _ b: Payment) -> Bool { (a.date, a.id) > (b.date, b.id) }

    // MARK: Messages

    /// Received is nil for pasted text, because its arrival time is unknown.
    mutating func add(message body: String, sender: String? = nil, received: Date?, now: Date = .now) throws -> Added {
        let text = sha256(SmsReader.joined(body))
        let event = text + "|" + (received.map { String(Int($0.timeIntervalSince1970 / 60)) } ?? "")
        if payments.contains(where: { $0.messages.contains { received == nil ? $0.hasPrefix(text) : $0 == event } }) { return .alreadyAdded }

        let read = try SmsReader.read(body, sender: sender, received: received.map { Date(timeIntervalSince1970: $0.timeIntervalSince1970.rounded(.down)) }, now: now)
        return place(read, event, trusted: true)
    }

    /// Adds the payments of a statement. Reading it again, or an overlapping one, adds nothing twice.
    mutating func add(_ statement: Statement) -> Imported {
        var result = Imported()
        let known = Set(payments.flatMap(\.messages))
        for row in statement.rows {
            let event = Payment.statement + row.key
            if known.contains(event) { result.known += 1; continue }
            switch place(row.payment, event, trusted: statement.verified) {
            case .review: result.review += 1
            case .approved: result.approved += 1
            case .possibleDuplicate: result.possibleDuplicates += 1
            case .linked, .alreadyAdded: result.known += 1
            }
        }
        return result
    }

    private mutating func place(_ read: ReadPayment, _ event: String, trusted: Bool) -> Added {
        let (match, certain) = find(read, onStatement: event.hasPrefix(Payment.statement))
        if let match, certain {
            payments[match].messages.append(event)
            fill(match, read.upiId, read.reference, read.last4)
            return .linked
        }

        let learned = learnedCategory(read)
        let category = learned ?? read.category
        let near = payments.contains { !$0.credit && $0.amount == read.amount && abs($0.date.timeIntervalSince(read.date)) <= 300 }
        // A store the user already reviewed needs no second review for an ordinary amount.
        // Transfers, card bills and investments are remembered but still reviewed.
        let known = trusted && approveKnownStores && !read.credit && read.amount <= approvalLimit && read.amountCertain && learned != nil && Book.expenses.contains(category)
            && stores[(read.upiId.map(Book.upiKey) ?? Book.key(read.merchant)) ?? ""] != nil && match == nil && !near

        payments.append(Payment(id: nextId, merchant: read.merchant, amount: read.amount, credit: read.credit, date: read.date, timeSource: read.timeSource, category: category,
                                method: read.method, status: known ? .approved : .waiting, upiId: read.upiId, reference: read.reference, last4: read.last4, messages: [event],
                                references: read.reference.map { [$0] } ?? [], duplicateOf: match.map { payments[$0].id }, automatic: known))
        nextId += 1
        return known ? .approved : match != nil ? .possibleDuplicate : .review
    }

    /// The payment this message or statement row is about, and whether that is certain.
    private func find(_ new: ReadPayment, onStatement: Bool) -> (Int?, Bool) {
        // Two rows of a statement are never the same payment.
        let near = payments.indices.filter { payments[$0].amount == new.amount && payments[$0].credit == new.credit && abs(payments[$0].date.timeIntervalSince(new.date)) <= 3 * 86400
            && !(onStatement && payments[$0].onStatement) }
        func closest(_ rows: [Int]) -> Int? {
            rows.min { a, b in
                let a = payments[a], b = payments[b]
                return (sameSource(a, onStatement) ? 1 : 0, abs(a.date.timeIntervalSince(new.date))) < (sameSource(b, onStatement) ? 1 : 0, abs(b.date.timeIntervalSince(new.date)))
            }
        }
        if let reference = new.reference {
            let same = near.filter { payments[$0].references.contains(reference) }
            if let found = same.first(where: { payments[$0].status != .rejected }) ?? same.first { return (found, true) }
        }
        let open = near.filter { payments[$0].status != .rejected && !differentReferences(payments[$0], new) }
        // A statement lists every payment of its account once, so a message for that account with the same day and amount is one of its rows.
        let listed = open.filter {
            let old = payments[$0]
            return !sameSource(old, onStatement) && (onStatement || old.onStatement) && sameAccount(old, new) == true && istCalendar.isDate(old.date, inSameDayAs: new.date)
        }
        if let found = closest(listed) { return (found, true) }
        return (closest(open.filter { mayBeSame(payments[$0], new, onStatement) }), false)
    }

    private func sameSource(_ old: Payment, _ onStatement: Bool) -> Bool { onStatement ? old.onStatement : old.fromSms }

    /// Two different 12-digit UPI or IMPS references are two different payments.
    private func differentReferences(_ old: Payment, _ new: ReadPayment) -> Bool {
        let bank = { (value: String) in value.count == 12 && value.allSatisfy(\.isNumber) }
        guard let reference = new.reference, bank(reference) else { return false }
        return !old.references.contains(reference) && old.references.contains(where: bank)
    }

    /// Nil when one of them does not name an account. Some messages print only the last three digits.
    private func sameAccount(_ old: Payment, _ new: ReadPayment) -> Bool? {
        guard let a = old.last4, let b = new.last4 else { return nil }
        return a.hasSuffix(b) || b.hasSuffix(a)
    }

    private func mayBeSame(_ old: Payment, _ new: ReadPayment, _ onStatement: Bool) -> Bool {
        if sameAccount(old, new) == false { return false }
        // A card statement can show the day after the message, so ask instead of adding it twice.
        if !sameSource(old, onStatement), new.method == "CREDIT_CARD", sameAccount(old, new) == true, onStatement || old.onStatement,
           abs(istCalendar.dateComponents([.day], from: istCalendar.startOfDay(for: old.date), to: istCalendar.startOfDay(for: new.date)).day ?? 9) <= 1 { return true }
        if sameSource(old, onStatement) {
            // A bank rarely repeats a message, so ask only when nearly everything agrees.
            guard let store = Book.key(new.merchant) else { return false }
            return store == Book.key(old.merchant) && abs(old.date.timeIntervalSince(new.date)) <= 600
        }
        return istCalendar.isDate(old.date, inSameDayAs: new.date)
    }

    private mutating func fill(_ index: Int, _ upiId: String?, _ reference: String?, _ last4: String?) {
        payments[index].upiId = payments[index].upiId ?? upiId
        payments[index].reference = payments[index].reference ?? reference
        payments[index].last4 = payments[index].last4 ?? last4
        if let reference, !payments[index].references.contains(reference) { payments[index].references.append(reference) }
    }

    // MARK: Review

    func duplicate(of row: Payment) -> Payment? { row.duplicateOf.flatMap { id in payments.first { $0.id == id && $0.status != .rejected } } }

    private func index(_ id: Int, _ status: Payment.Status) throws -> Int {
        guard let index = payments.firstIndex(where: { $0.id == id && $0.status == status }) else { throw Problem(message: "This payment has changed. Look at it again.") }
        return index
    }

    mutating func approve(_ id: Int) throws {
        let index = try index(id, .waiting)
        guard duplicate(of: payments[index]) == nil else { throw Problem(message: "Choose Same payment or Different payment first.") }
        payments[index].status = .approved
        payments[index].automatic = false
        payments[index].duplicateOf = nil
        learnApproved(payments[index])
    }

    mutating func reject(_ id: Int) throws { payments[try index(id, .waiting)].status = .rejected }

    /// Both entries are about one payment. The earlier entry stays.
    mutating func merge(_ id: Int) throws {
        let index = try index(id, .waiting)
        let row = payments[index]
        guard let kept = duplicate(of: row), let target = payments.firstIndex(where: { $0.id == kept.id }) else { throw Problem(message: "The other payment is gone. Approve this one instead.") }
        payments[target].messages += row.messages
        fill(target, row.upiId, row.reference, row.last4)
        for other in payments.indices where payments[other].duplicateOf == id { payments[other].duplicateOf = other == target ? nil : kept.id }
        payments.remove(at: index)
    }

    mutating func keepSeparate(_ id: Int) throws { payments[try index(id, .waiting)].duplicateOf = nil }

    mutating func editWaiting(_ id: Int, _ edit: PaymentEdit) throws {
        let index = try index(id, .waiting)
        let previous = payments[index].category
        change(index, edit)
        payments[index].categoryConfirmed = edit.category != Book.none
        // Saving without a new category still confirms it for this store.
        if previous != edit.category { learnEdited(payments[index]) } else { learnApproved(payments[index]) }
    }

    // MARK: Confirmed payments

    mutating func editApproved(_ id: Int, _ edit: PaymentEdit) throws {
        let index = try index(id, .approved)
        let previous = payments[index].category
        change(index, edit)
        if previous != edit.category { learnEdited(payments[index]) }
    }

    /// Cash, or anything the bank sent no message about.
    mutating func addByHand(_ edit: PaymentEdit) {
        payments.append(Payment(id: nextId, merchant: edit.merchant, amount: edit.amount, credit: edit.credit, date: istCalendar.startOfDay(for: edit.date), timeSource: "DATE_ONLY",
                                category: edit.category, method: edit.method, status: .approved, categoryConfirmed: true))
        nextId += 1
        learnEdited(payments[payments.count - 1])
    }

    mutating func delete(_ id: Int) throws {
        let index = try index(id, .approved)
        if payments[index].fromBank { payments[index].status = .rejected } else { payments.remove(at: index) }
    }

    mutating func returnToReview(_ id: Int) throws {
        let index = try index(id, .approved)
        guard payments[index].fromBank else { throw Problem(message: "This payment was added by hand. Edit or delete it instead.") }
        payments[index].status = .waiting
        payments[index].automatic = false
        payments[index].categoryConfirmed = payments[index].category != Book.none
    }

    private mutating func change(_ index: Int, _ edit: PaymentEdit) {
        payments[index].merchant = edit.merchant
        payments[index].amount = edit.amount
        payments[index].category = edit.category
        payments[index].credit = edit.credit
        payments[index].method = edit.method
        if payments[index].date != edit.date {
            payments[index].date = edit.date
            if !payments[index].dateOnly { payments[index].timeSource = "USER_ENTERED" }
        }
    }

    // MARK: Known stores

    static let none = "UNCATEGORIZED"
    static let expenses: Set = ["GROCERIES", "FOOD_AND_DINING", "SHOPPING", "FUEL", "TRANSPORT", "TRAVEL", "ENTERTAINMENT", "UTILITIES", "HEALTHCARE", "ELECTRONICS", "EDUCATION", "PERSONAL_CARE", "OTHER"]
    // Money moves both ways between people, so these also describe what they send back.
    private static let transfers: Set = ["TRANSFER", "SELF_TRANSFER"]
    // Recognised from the bank's own wording. A choice for the same name must not hide them.
    private static let bankWording: Set = ["SELF_TRANSFER", "CARD_BILL_PAYMENT", "INVESTMENT_PURCHASE", "INVESTMENT_REDEMPTION"]

    static func key(_ merchant: String) -> String? {
        if merchant.contains("@") || merchant.contains("**") { return nil }
        let value = merchant.uppercased().unicodeScalars.split { !($0.properties.isAlphabetic || $0.properties.numericType != nil || $0.properties.generalCategory == .nonspacingMark || $0.properties.generalCategory == .spacingMark) }
            .map { String($0) }.joined(separator: " ")
        if value.count < 2 || ["UNKNOWN", "UNKNOWN MERCHANT", "NA", "N A", "OTHER"].contains(value) || !value.contains(where: \.isLetter) { return nil }
        return value
    }
    // A UPI ID belongs to one payee. A name can be shared by unrelated shops.
    private static func upiKey(_ id: String) -> String { "UPI:" + id.lowercased() }
    private static func storeKey(_ row: Payment) -> String? { row.upiId.map(upiKey) ?? key(row.merchant) }

    private func learnedCategory(_ read: ReadPayment) -> String? {
        let known = read.upiId.flatMap { stores[Book.upiKey($0)] } ?? Book.key(read.merchant).flatMap { stores[$0] }
        // On received money only a transfer carries over: a spending category there would mean a refund.
        if read.credit { return read.category == Book.none ? known.flatMap { Book.transfers.contains($0) ? $0 : nil } : nil }
        return Book.bankWording.contains(read.category) ? nil : known
    }

    /// The user picked a category. It replaces what was known.
    private mutating func learnEdited(_ row: Payment) {
        guard teaches(row), let store = Book.storeKey(row) else { return }
        let previous = stores[store]
        stores[store] = row.category
        // One person can appear with a UPI ID in one message and only a name in another.
        if Book.transfers.contains(row.category), let name = Book.key(row.merchant) { stores[name] = row.category }
        applyToWaiting(row, store, previous)
    }

    /// Approving adds what was unknown and never replaces a choice.
    private mutating func learnApproved(_ row: Payment) {
        guard teaches(row), let store = Book.storeKey(row), stores[store] == nil else { return }
        stores[store] = row.category
        if Book.transfers.contains(row.category), let name = Book.key(row.merchant), stores[name] == nil { stores[name] = row.category }
        applyToWaiting(row, store, nil)
    }

    private func teaches(_ row: Payment) -> Bool { row.category != Book.none && (!row.credit || Book.transfers.contains(row.category)) }

    /// Other payments of the same store that still wait take the category, unless the user chose one for them.
    private mutating func applyToWaiting(_ source: Payment, _ store: String, _ previous: String?) {
        let transfer = Book.transfers.contains(source.category), name = Book.key(source.merchant)
        for index in payments.indices {
            let row = payments[index]
            guard row.status == .waiting, !row.categoryConfirmed, row.category != source.category, !row.credit || (transfer && row.category == Book.none) else { continue }
            let own = Book.storeKey(row)
            let sameName = transfer && name != nil && name == Book.key(row.merchant) && (row.upiId == nil || own.flatMap { stores[$0] } == nil)
            if own == store || sameName, !Book.bankWording.contains(row.category) || row.category == previous { payments[index].category = source.category }
        }
    }

    // MARK: Backup

    static func decode(_ data: Data) throws -> Book {
        struct Format: Decodable { let format: Int }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let format = try? decoder.decode(Format.self, from: data) else { throw Problem(message: "This is not a FinPilot backup.") }
        if format.format > currentFormat { throw Problem(message: "This was saved by a newer version of FinPilot. Update the app first.") }
        guard let book = try? decoder.decode(Book.self, from: data), Set(book.payments.map(\.id)).count == book.payments.count, book.payments.allSatisfy({ $0.amount > 0 && $0.id < book.nextId }) else {
            throw Problem(message: "This FinPilot file is damaged.")
        }
        return book
    }

    func encoded() throws -> Data {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(self)
    }
}

// MARK: Totals

struct CategoryTotal: Equatable { let category: String; let amount: Decimal }
struct MerchantTotal: Equatable { let merchant: String; let amount: Decimal; let count: Int }
struct MonthTotal: Equatable { let month: String; let credits, expenses, investments: Decimal }

/// The same rules as the website's dashboard, for any set of confirmed payments.
struct Totals {
    private(set) var credits: Decimal = 0, expenses: Decimal = 0, investments: Decimal = 0, refunds: Decimal = 0, transfersIn: Decimal = 0, transfersOut: Decimal = 0
    private var billsPaid: Decimal = 0, billsReceived: Decimal = 0
    private(set) var categories: [CategoryTotal] = []
    private(set) var merchants: [MerchantTotal] = []

    /// The bank account and the card can both report one bill payment.
    var cardBills: Decimal { max(billsPaid, billsReceived) }
    var netCashFlow: Decimal { credits - expenses - transfersOut - investments }

    init(_ rows: [Payment]) {
        var groups: [String: Decimal] = [:], stores: [String: (name: String, amount: Decimal, count: Int)] = [:]
        for row in rows {
            let transfer = ["TRANSFER", "SELF_TRANSFER"].contains(row.category), investment = row.category.hasPrefix("INVESTMENT_")
            // Buying with the card was the expense. Paying its bill is not a second one.
            if row.category == "CARD_BILL_PAYMENT" { if row.credit { billsReceived += row.amount } else { billsPaid += row.amount }; continue }
            if row.credit {
                // OTHER is also used for ordinary income, so it does not mean a refund.
                guard Book.expenses.contains(row.category), row.category != "OTHER" else {
                    credits += row.amount
                    if transfer { transfersIn += row.amount }
                    continue
                }
                refunds += row.amount
            } else if transfer { transfersOut += row.amount; continue } else if investment { investments += row.amount; continue }
            let amount = row.credit ? -row.amount : row.amount
            expenses += amount
            groups[row.category, default: 0] += amount
            let name = row.merchant.trimmingCharacters(in: .whitespaces)
            let old = stores[name.uppercased()]
            stores[name.uppercased()] = (min(old?.name ?? name, name), (old?.amount ?? 0) + amount, (old?.count ?? 0) + 1)
        }
        categories = groups.map { CategoryTotal(category: $0.key, amount: $0.value) }.sorted { ($1.amount, $0.category) < ($0.amount, $1.category) }
        merchants = Array(stores.values.filter { $0.amount > 0 }.map { MerchantTotal(merchant: $0.name, amount: $0.amount, count: $0.count) }
            .sorted { ($1.amount, $0.merchant) < ($0.amount, $1.merchant) }.prefix(10))
    }

    /// One total for every month from first to last, also for months without payments.
    static func trend(_ rows: [Payment], from first: Month, to last: Month) -> [MonthTotal] {
        let groups = Dictionary(grouping: rows) { Month(of: $0.date) }
        var result: [MonthTotal] = [], month = first
        while month <= last {
            let sum = Totals(groups[month] ?? [])
            result.append(MonthTotal(month: month.text, credits: sum.credits, expenses: sum.expenses, investments: sum.investments))
            month = month.moved(by: 1)
        }
        return result
    }
}
