import XCTest
@testable import FinPilotLocal

final class RulesTests: XCTestCase {
    private let ref = "634512345678"
    private func at(_ text: String) -> Date { ISO8601DateFormatter().date(from: text + "+05:30")! }
    private func number(_ text: String) -> Decimal { Decimal(string: text)! }
    private func upi(_ store: String, _ amount: String = "60.00", ref: String, day: String = "10-12-26") -> String { "Sent Rs.\(amount) from Kotak Bank AC X1234 to \(store) on \(day).UPI Ref \(ref). Not you, visit example" }

    /// Every invented message in examples.json gives the same answer as the Python rules.
    func testReadsLikeTheServer() throws {
        struct Expected: Decodable { let amount: String; let credit: Bool; let merchant: String; let date: Double; let timeSource, method, category: String; let upiId, reference, last4: String?; let certain: Bool }
        struct Example: Decodable { let body: String; let sender: String?; let received: Double?; let expected: Expected? }
        let file = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "examples", withExtension: "json"))
        let examples = try JSONDecoder().decode([Example].self, from: Data(contentsOf: file))
        XCTAssertGreaterThan(examples.compactMap(\.expected).count, 100)
        for item in examples {
            let read = try? SmsReader.read(item.body, sender: item.sender, received: item.received.map { Date(timeIntervalSince1970: $0) })
            let wanted = item.expected.map {
                ReadPayment(amount: number($0.amount), credit: $0.credit, merchant: $0.merchant, date: Date(timeIntervalSince1970: $0.date), timeSource: $0.timeSource, method: $0.method,
                            category: $0.category, upiId: $0.upiId, reference: $0.reference, last4: $0.last4, amountCertain: $0.certain)
            }
            XCTAssertEqual(read, wanted, item.body)
        }
    }

    /// Every invented statement in statements.json gives the same answer as the Python rules.
    func testReadsStatementsLikeTheServer() throws {
        struct Row: Decodable { let amount: String; let credit: Bool; let merchant, day, method, category: String; let upiId, reference, last4: String? }
        struct Unread: Decodable { let day, text: String }
        struct Expected: Decodable { let card, verified: Bool; let bank, last4: String?; let from, to: String; let rows: [Row]; let unread: [Unread] }
        struct Example: Decodable { let texts: [String]; let status: String; let expected: Expected? }
        let file = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "statements", withExtension: "json"))
        let examples = try JSONDecoder().decode([Example].self, from: Data(contentsOf: file))
        XCTAssertGreaterThan(examples.compactMap(\.expected).count, 50)
        for item in examples {
            let read = try? StatementReader.parse(item.texts), text = item.texts.joined(separator: "\n=====\n")
            guard let wanted = item.expected, let read else { XCTAssertEqual(read == nil, item.expected == nil, text); continue }
            XCTAssertEqual([read.card, read.verified], [wanted.card, wanted.verified], text)
            XCTAssertEqual([read.bank, read.last4], [wanted.bank, wanted.last4], text)
            XCTAssertEqual([read.from, read.to], [wanted.from, wanted.to].map { at($0 + "T00:00:00") }, text)
            XCTAssertEqual(read.unread, wanted.unread.map { Statement.Unread(day: at($0.day + "T00:00:00"), text: $0.text) }, text)
            XCTAssertEqual(read.rows.map(\.payment), wanted.rows.map {
                ReadPayment(amount: number($0.amount), credit: $0.credit, merchant: $0.merchant, date: at($0.day + "T00:00:00"), timeSource: "DATE_ONLY", method: $0.method, category: $0.category,
                            upiId: $0.upiId, reference: $0.reference, last4: $0.last4, amountCertain: wanted.verified)
            }, text)
            XCTAssertEqual(Set(read.rows.map(\.key)).count, read.rows.count, text)
        }
    }

    private let sbi = """
        State Bank of India
        Account Number : 00000031234561234
        Balance as on 1 Dec 2026 : 10,000.00
        Txn Date  Value Date  Description  Debit  Credit  Balance
        10 Dec 2026  10 Dec 2026  WDL TFR UPI/DR/634512345678/SHITALA/SBIN/s@okaxis/x  60.00  9,940.00
        10 Dec 2026  10 Dec 2026  WDL TFR UPI/DR/634512345679/CITY STORE/SBIN/c@okaxis/x  60.00  9,880.00
        12 Dec 2026  12 Dec 2026  DEP TFR NEFT*HDFC0000001*N123456789*ACME LTD  50,000.00  59,880.00
        """

    private func pdf(_ text: String, password: String? = nil) -> Data {
        let format = UIGraphicsPDFRendererFormat()
        if let password { format.documentInfo = [kCGPDFContextUserPassword as String: password, kCGPDFContextOwnerPassword as String: password + "x"] }
        return UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 800, height: 600), format: format).pdfData { context in
            context.beginPage()
            for (index, line) in text.components(separatedBy: "\n").enumerated() {
                (line as NSString).draw(at: CGPoint(x: 20, y: 20 + index * 16), withAttributes: [.font: UIFont.monospacedSystemFont(ofSize: 9, weight: .regular)])
            }
        }
    }

    func testStatementPdfAndItsPassword() throws {
        let read = try StatementReader.read(pdf(sbi), password: "")
        XCTAssertEqual([read.bank, read.last4], ["SBI", "1234"])
        XCTAssertEqual(read.rows.map(\.payment.merchant), ["SHITALA", "CITY STORE", "ACME LTD"])
        XCTAssertEqual(read.rows.map(\.payment.amount), [60, 60, 50000])
        XCTAssertEqual(read.unread, [])
        let locked = pdf(sbi, password: "secret1")
        func problem(_ data: Data, _ password: String) -> StatementProblem? {
            do { _ = try StatementReader.read(data, password: password); return nil } catch { return error as? StatementProblem }
        }
        XCTAssertEqual(problem(locked, ""), .passwordRequired)
        XCTAssertEqual(problem(locked, "nope"), .passwordWrong)
        XCTAssertEqual(try StatementReader.read(locked, password: "secret1"), read)
        XCTAssertEqual(problem(Data("not a pdf".utf8), ""), .unreadable)
        XCTAssertEqual(problem(pdf(""), ""), .noText)
        XCTAssertEqual(problem(pdf("Hello"), ""), .notRecognized)
    }

    func testStatementAndMessagesAreOnePayment() throws {
        let statement = try StatementReader.parse([sbi])
        var book = Book()
        _ = try book.add(message: upi("SHITALA", ref: ref), received: at("2026-12-10T12:31:00"))
        // The message knew the first payment. The second has the same day and amount but another reference.
        XCTAssertEqual(book.add(statement), Book.Imported(review: 2, known: 1))
        XCTAssertEqual(book.payments.map(\.source), ["SMS and statement", "Statement", "Statement"])
        XCTAssertEqual(book.payments[0].timeSource, "MESSAGE_RECEIVED", "the time of the message stays")
        XCTAssertEqual(book.add(statement), Book.Imported(known: 3), "reading it again adds nothing")
        // A message that comes after the statement, without a reference.
        XCTAssertEqual(try book.add(message: "Your A/c XX1234 is credited with Rs.50,000 on 12-12-26 from ACME LTD.", received: at("2026-12-12T10:00:00")), .linked)
        // A rejected or deleted payment does not come back.
        let id = try XCTUnwrap(book.waiting.first { $0.merchant == "CITY STORE" }?.id)
        try book.approve(id)
        try book.delete(id)
        XCTAssertEqual(book.add(statement), Book.Imported(known: 3))
        XCTAssertEqual(try Book.decode(book.encoded()), book)
        // Added by hand has no account, so the user decides.
        var other = Book()
        other.addByHand(PaymentEdit(merchant: "Salary", amount: 50000, category: "OTHER", date: at("2026-12-12T09:00:00"), credit: true, method: "BANK_TRANSFER"))
        XCTAssertEqual(other.add(statement), Book.Imported(review: 2, possibleDuplicates: 1))
    }

    func testOnlyCheckedStatementsSkipReview() throws {
        var known = Book()
        known.addByHand(PaymentEdit(merchant: "SWIGGY BANGALORE", amount: 5, category: "FOOD_AND_DINING", date: at("2026-10-01T00:00:00"), credit: false, method: "CARD"))
        func card(_ total: String) throws -> Statement {
            try StatementReader.parse(["ICICI Bank Credit Card\n4315XXXXXXXX1002\nTotal Amount Due \(total)\n12/11/2026  SWIGGY BANGALORE IN  450.00\n16/11/2026  PAYMENT RECEIVED  900.00 CR\nPayments 900.00\n"])
        }
        var book = known
        XCTAssertEqual(book.add(try card("450.00")), Book.Imported(review: 1, approved: 1))
        XCTAssertEqual(book.waiting.map(\.category), ["CARD_BILL_PAYMENT"])
        book = known
        XCTAssertEqual(book.add(try card("451.00")), Book.Imported(review: 2), "the totals do not agree")
    }

    func testLongStatementIsQuick() throws {
        var balance = 1_000_000, text = "State Bank of India\nAccount Number : 00000031234561234\nOpening Balance 10,000.00\n"
        for index in 0..<1900 {
            let amount = 100 + index % 97
            balance -= amount
            text += String(format: "%02d/%02d/2025  WDL TFR UPI/DR/%012d/SHOP %d/SBIN/s@okaxis/x  %d.%02d  %d.%02d\n", 1 + index % 1900 / 150, 1 + index / 160, 634500000000 + index, index % 40, amount / 100, amount % 100, balance / 100, balance % 100)
        }
        let start = Date()
        var book = Book()
        XCTAssertEqual(book.add(try StatementReader.parse([text])).review, 1900)
        XCTAssertLessThan(Date().timeIntervalSince(start), 20)
        print("LONG STATEMENT", Date().timeIntervalSince(start))
    }

    func testOtpsAndPersonalMessagesAreIgnored() {
        XCTAssertTrue(BankMessage.accepts("Rs 90 paid to METRO. Don’t share your OTP with anyone.", sender: "VM-HDFCBK"))
        XCTAssertFalse(BankMessage.accepts("123456 is your OTP for a transaction of Rs.500 at AMAZON"))
        XCTAssertFalse(BankMessage.accepts("I paid Rs 500 to the plumber", sender: "+919876543210"))
        XCTAssertFalse(BankMessage.accepts("Your parcel arrives today", sender: "AD-AMAZON"))
    }

    func testOneMessageIsAddedOnce() throws {
        var book = Book()
        let now = at("2026-12-10T12:31:00"), text = upi("SHITALA", ref: ref)
        XCTAssertEqual(try book.add(message: text, received: now), .review)
        XCTAssertEqual(try book.add(message: text, received: now), .alreadyAdded)
        XCTAssertEqual(try book.add(message: text + " ", received: nil), .alreadyAdded)
        // Another message with the same bank reference.
        XCTAssertEqual(try book.add(message: "Rs.60.00 debited from A/c XX1234 on 10-12-26 to SHITALA STORE. UPI Ref \(ref)", received: now), .linked)
        XCTAssertEqual(book.waiting.count, 1)
        // A rejected or deleted payment does not come back.
        try book.reject(book.waiting[0].id)
        XCTAssertEqual(try book.add(message: text, received: nil), .alreadyAdded)
        XCTAssertEqual(book.waiting.count, 0)
    }

    func testPossibleDuplicate() throws {
        var book = Book()
        book.addByHand(PaymentEdit(merchant: "Shitala", amount: 60, category: "GROCERIES", date: at("2026-12-10T09:00:00"), credit: false, method: "UPI"))
        XCTAssertEqual(try book.add(message: upi("SHITALA", ref: ref), received: nil), .possibleDuplicate)
        var other = book
        let id = book.waiting[0].id
        XCTAssertThrowsError(try book.approve(id))
        try book.merge(id)
        XCTAssertEqual(book.payments.count, 1)
        XCTAssertEqual(book.payments[0].reference, ref)
        XCTAssertEqual(try book.add(message: upi("SHITALA", ref: ref), received: nil), .alreadyAdded)
        try other.keepSeparate(id)
        try other.approve(id)
        XCTAssertEqual(Totals(other.approved).expenses, 120)
        // Two different bank references are two payments.
        XCTAssertEqual(try other.add(message: upi("SHITALA", ref: "634512345679"), received: nil), .possibleDuplicate, "the one added by hand has no reference")
    }

    func testKnownStoresSkipReview() throws {
        var book = Book()
        XCTAssertEqual(try book.add(message: upi("CITY STORE", ref: "634512345601"), received: nil), .review)
        XCTAssertEqual(try book.add(message: upi("CITY STORE", "70.00", ref: "634512345602"), received: nil), .review)
        let first = book.waiting.last!
        try book.editWaiting(first.id, PaymentEdit(merchant: first.merchant, amount: first.amount, category: "GROCERIES", date: first.date, credit: false, method: first.method))
        XCTAssertEqual(Set(book.waiting.map(\.category)), ["GROCERIES"], "the other waiting payment takes the category")
        XCTAssertEqual(try book.add(message: upi("CITY STORE", "80.00", ref: "634512345603", day: "11-12-26"), received: nil), .approved)
        XCTAssertEqual(try book.add(message: upi("CITY STORE", "2,000.50", ref: "634512345604", day: "11-12-26"), received: nil), .review, "over the limit")
        book.approveKnownStores = false
        XCTAssertEqual(try book.add(message: upi("CITY STORE", "90.00", ref: "634512345605", day: "12-12-26"), received: nil), .review)
        // Moving it back keeps it out of the totals.
        let automatic = try XCTUnwrap(book.approved.first)
        XCTAssertTrue(automatic.automatic)
        try book.returnToReview(automatic.id)
        XCTAssertTrue(book.approved.isEmpty)
    }

    func testTransfersAreRememberedBothWays() throws {
        var book = Book()
        _ = try book.add(message: upi("KUNAL P", ref: "634512345601"), received: nil)
        let row = book.waiting[0]
        try book.editWaiting(row.id, PaymentEdit(merchant: row.merchant, amount: row.amount, category: "TRANSFER", date: row.date, credit: false, method: row.method))
        try book.approve(row.id)
        XCTAssertEqual(try book.add(message: "Your A/c XX1234 is credited with Rs.500 on 11-12-26 from KUNAL P. UPI Ref 634512345602", received: nil), .review)
        XCTAssertEqual(book.waiting[0].category, "TRANSFER")
        XCTAssertEqual(try book.add(message: upi("KUNAL P", "75.00", ref: "634512345603", day: "12-12-26"), received: nil), .review, "transfers are always reviewed")
    }

    func testTotalsFollowTheWebsite() {
        var id = 0
        func row(_ amount: Decimal, _ category: String, credit: Bool = false, _ store: String = "A", _ date: String = "2026-12-10T10:00:00") -> Payment {
            id += 1
            return Payment(id: id, merchant: store, amount: amount, credit: credit, date: at(date), timeSource: "BANK_REPORTED", category: category, method: "UPI", status: .approved)
        }
        let rows = [row(1000, "GROCERIES"), row(200, "GROCERIES", credit: true, "a"), row(50, "UNCATEGORIZED", "B"), row(5000, "UNCATEGORIZED", credit: true), row(30, "OTHER", credit: true),
                    row(300, "TRANSFER"), row(100, "TRANSFER", credit: true), row(2000, "INVESTMENT_PURCHASE"), row(700, "CARD_BILL_PAYMENT"), row(700, "CARD_BILL_PAYMENT", credit: true)]
        let sum = Totals(rows)
        XCTAssertEqual([sum.credits, sum.expenses, sum.refunds, sum.investments, sum.transfersIn, sum.transfersOut, sum.cardBills], [5130, 850, 200, 2000, 100, 300, 700])
        XCTAssertEqual(sum.netCashFlow, 5130 - 3150)
        XCTAssertEqual(sum.categories, [CategoryTotal(category: "GROCERIES", amount: 800), CategoryTotal(category: "UNCATEGORIZED", amount: 50)])
        XCTAssertEqual(sum.merchants, [MerchantTotal(merchant: "A", amount: 800, count: 2), MerchantTotal(merchant: "B", amount: 50, count: 1)])
        // Midnight in India decides the month.
        let trend = Totals.trend([row(10, "FUEL", "C", "2026-10-31T23:59:59"), row(20, "FUEL", "C", "2026-12-01T00:00:00")], from: Month("2026-10"), to: Month("2026-12"))
        XCTAssertEqual(trend.map(\.expenses), [10, 0, 20])
    }

    @MainActor func testNothingIsLostWhenTheFileCannotBeRead() throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let shelf = Shelf(file: folder.appending(path: "finpilot.json"))
        let model = AppModel(shelf)
        XCTAssertTrue(model.add(upi("CITY STORE", "1,234.10", ref: ref), sender: "VM-KOTAKB", received: nil).added)
        model.approve(model.book.waiting[0])
        // A new start reads the same book, with exact amounts.
        let again = AppModel(shelf)
        XCTAssertEqual(again.book, model.book)
        XCTAssertEqual(again.book.approved[0].amount, number("1234.10"))
        let saved = try Data(contentsOf: shelf.file)
        XCTAssertFalse(String(decoding: saved, as: UTF8.self).contains("Kotak"), "the message text is not kept")

        for bad in [Data("not a backup".utf8), Data(#"{"format":99}"#.utf8), saved.dropLast(20)] {
            again.restore(Data(bad))
            XCTAssertEqual(again.book, model.book)
            XCTAssertEqual(try Data(contentsOf: shelf.file), saved)
        }
        let damaged = Data("damaged".utf8)
        try damaged.write(to: shelf.file)
        let blocked = AppModel(shelf)
        XCTAssertNotNil(blocked.problem)
        XCTAssertFalse(blocked.add(upi("CITY STORE", ref: "634512345999"), sender: nil, received: nil).added)
        XCTAssertEqual(try Data(contentsOf: shelf.file), damaged, "a file that cannot be read is never overwritten")
        blocked.restore(saved)
        XCTAssertNil(blocked.problem)
        XCTAssertEqual(blocked.book, model.book)
    }
}
