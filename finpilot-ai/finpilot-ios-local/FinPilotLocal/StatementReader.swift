import Foundation
import PDFKit

/// What a bank or card statement says.
struct Statement: Equatable {
    struct Row: Equatable {
        /// The same payment in another copy of the statement has the same key.
        let key: String
        let payment: ReadPayment
    }
    struct Unread: Equatable { let day: Date; let text: String }

    let card: Bool
    /// The payments agree with the balances or totals the bank printed.
    let verified: Bool
    let bank, last4: String?
    let from, to: Date
    let rows: [Row]
    /// Rows the running balance does not prove. They are shown, never added.
    let unread: [Unread]
}

/// Why a statement could not be read.
enum StatementProblem: String, Error {
    case passwordRequired = "This statement is locked. Enter its password."
    case passwordWrong = "That password did not open the statement. Check the bank's email for the format."
    case noText = "This PDF is a scanned image, which FinPilot cannot read."
    case tooLarge = "This statement is too long. Download a shorter period."
    case cardLayout = "The card statement opened, but FinPilot could not find its payments. This bank's layout is not supported yet."
    case notRecognized = "FinPilot could not find payments with a running balance in this PDF."
    case unreadable = "This file could not be read as a PDF."
}

/// Reads PDF statements on the phone. This is the Swift copy of ai-service/statement_parser.py and card_statement_parser.py.
/// Change them together, then run make-examples.py: the tests compare the two.
/// Neither the file nor its password is kept.
enum StatementReader {
    static let maxBytes = 5_000_000
    private static let maxPages = 100, maxText = 2_000_000, maxRows = 2000

    static func read(_ pdf: Data, password: String) throws -> Statement { try parse(texts(pdf, password: password)) }

    // MARK: PDF

    /// The text in the order of the file, which keeps table cells whole, and by position on the page.
    /// Whichever proves more payments is used.
    static func texts(_ pdf: Data, password: String) throws -> [String] {
        guard pdf.count <= maxBytes else { throw StatementProblem.tooLarge }
        guard let document = PDFDocument(data: pdf) else { throw StatementProblem.unreadable }
        if document.isLocked, !document.unlock(withPassword: password) { throw password.isEmpty ? StatementProblem.passwordRequired : .passwordWrong }
        guard document.pageCount <= maxPages else { throw StatementProblem.tooLarge }
        var layout: [String] = [], plain: [String] = []
        for index in 0..<document.pageCount {
            autoreleasepool {
                guard let page = document.page(at: index) else { return }
                layout.append(lines(page))
                plain.append(page.string ?? "")
            }
        }
        let texts = [plain, layout].map { $0.joined(separator: "\n") }
        if texts.contains(where: { $0.utf16.count > maxText }) { throw StatementProblem.tooLarge }
        if texts.allSatisfy({ $0.allSatisfy(\.isWhitespace) }) { throw StatementProblem.noText }
        return texts
    }

    /// Puts the cells of one table line next to each other, two spaces apart.
    private static func lines(_ page: PDFPage) -> String {
        let turned = page.transform(for: .mediaBox)
        let cells = (page.selection(for: page.bounds(for: .mediaBox))?.selectionsByLine() ?? []).compactMap { cell -> (box: CGRect, text: String)? in
            guard let text = cell.string?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else { return nil }
            return (cell.bounds(for: page).applying(turned), text)
        }
        var rows: [(middle: CGFloat, height: CGFloat, cells: [(box: CGRect, text: String)])] = []
        for cell in cells.sorted(by: { $0.box.midY > $1.box.midY }) {
            if let last = rows.last, abs(last.middle - cell.box.midY) < min(last.height, cell.box.height) * 0.4 { rows[rows.count - 1].cells.append(cell) }
            else { rows.append((cell.box.midY, cell.box.height, [cell])) }
        }
        return rows.map { $0.cells.sorted { $0.box.minX < $1.box.minX }.map(\.text).joined(separator: "  ") }.joined(separator: "\n")
    }

    // MARK: Bank accounts

    private static let months = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"]
    private static let date = #"(\d{1,2})(?:[/-](\d{1,2})[/-]|[ -]?([A-Za-z]{3})[a-z]{0,6}[ ,-]*)(\d{4}|\d{2})(?!\d)"#
    private static let money = #"(?<![\w.,/-])(-?)(?:(?:Rs\.?|INR|₹)\s*)?(\d{1,3}(?:,\d{2,3})+\.\d{2}|\d+\.\d{2})(?![\d.,/%])(?:\s*\(?(CR|DR)\b\)?)?"#
    private static let rowStart = Pattern(#"^(?:\d{1,4}[ .)]+)?"# + date, ignoreCase: false)
    private static let leadingDate = Pattern(#"^\s*"# + date + #"(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?"#, ignoreCase: false)
    // A date broken over two or three lines: "12 Dec" and "2026", or "12-12-" and "26".
    private static let splitName = Pattern(#"(?m)^(\s*\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})\b"#, ignoreCase: false)
    private static let splitNumber = Pattern(#"(?m)^(\s*\d{1,2}[/-])\s*(\d{1,2}[/-])\s*(\d{4}|\d{2})\b"#, ignoreCase: false)
    // Narrow date columns: "12 Dec  12 Dec  TO TRANSFER ..." with "2026  2026 ..." on the next line.
    private static let splitYears = Pattern(#"(?m)^([ \t]*\d{1,2} [A-Za-z]{3})([ \t]+\d{1,2} [A-Za-z]{3})(?![A-Za-z]|[ ,-]*\d{4}\b)([^\n]*)\n[ \t]*(\d{4})[ \t]+(\d{4})\b"#, ignoreCase: false)
    private static let moneyPattern = Pattern(money)
    private static let opening = Pattern(#"(?:opening\s+balance|brought\s+forward|balance\s+b/?f|\bb/f\b|balance\s+as\s+on)[^\n]{0,80}?"# + money)
    // Text that ends the last row on a page.
    private static let footer = Pattern(#"^\s*(?:page\s+(?:no\.?\s*)?\d|statement\s+summary|closing\s+balance|opening\s+balance|brought\s+forward|"#
        + #"carried\s+forward|grand\s+total|total\b|this\s+is\s+a\s+computer|\*\*|--|txn\s+date|transaction\s+date|date\s)"#)
    private static let account = Pattern(#"\b(?:a/?c|account)\s*(?:no|number|num)?\b[\s.:#-]*([\dX*]{2,16}\d{4})\b"#)
    private static let ifsc = Pattern(#"\b([A-Z]{4})0[A-Z0-9]{6}\b"#, ignoreCase: false)
    private static let banks = ["SBIN": "SBI", "HDFC": "HDFC Bank", "ICIC": "ICICI Bank", "UTIB": "Axis Bank", "KKBK": "Kotak Mahindra Bank", "PUNB": "Punjab National Bank",
                                "BARB": "Bank of Baroda", "CNRB": "Canara Bank", "UBIN": "Union Bank", "IDIB": "Indian Bank", "YESB": "Yes Bank", "IDFB": "IDFC First Bank",
                                "INDB": "IndusInd Bank", "BKID": "Bank of India", "FDRL": "Federal Bank", "IOBA": "Indian Overseas Bank", "UCBA": "UCO Bank"]
    private static let bankNames = Pattern("state bank of india|" + banks.values.filter { $0 != "SBI" }.sorted().joined(separator: "|"))
    private static let debitWords = Pattern(#"/DR/|\bTO TRANSFER\b|\bWDL\b|\bWITHDRAWAL\b|\bPURCHASE\b|\bDEBIT\b"#)
    private static let creditWords = Pattern(#"/CR/|\bBY TRANSFER\b|\bDEPOSIT\b|\bSALARY\b|\bCREDIT INTEREST\b|\bINTEREST CREDIT\b"#)

    private struct Line { let day: Date; let text: String; let money: [Decimal] }
    private struct Checked { let line: Line; let proven: (credit: Bool, amount: Decimal, balance: Decimal)? }

    /// Midnight in India, or nil for a date that does not exist or lies in the future.
    private static func day(_ match: Pattern.Match) -> Date? {
        guard let number = Int(match[1]!), let digits = match[4], let year = Int(digits) else { return nil }
        let month = match[2].flatMap { Int($0) } ?? match[3].flatMap { months.firstIndex(of: $0.lowercased()) }.map { $0 + 1 }
        let wanted = DateComponents(year: digits.count == 2 ? year + 2000 : year, month: month, day: number)
        guard month != nil, wanted.year! >= 1990, let date = istCalendar.date(from: wanted), istCalendar.dateComponents([.year, .month, .day], from: date) == wanted, date <= .now else { return nil }
        return date
    }

    /// An overdrawn (DR) balance is negative.
    private static func value(_ match: Pattern.Match) -> Decimal {
        let value = number(match[2]!)
        return match[1] == "-" || match[3]?.uppercased() == "DR" ? -value : value
    }
    private static func number(_ text: String) -> Decimal { Decimal(string: text.replacingOccurrences(of: ",", with: ""), locale: Locale(identifier: "en_US_POSIX")) ?? 0 }
    private static func size(_ value: Decimal) -> Decimal { value < 0 ? -value : value }

    private static func split(_ text: String) -> [Line] {
        var rows: [Line] = [], day: Date?, parts: [String] = []
        func close() {
            let found = parts.flatMap(moneyPattern.all)
            if let day, found.count >= 2 { rows.append(Line(day: day, text: SmsReader.joined(moneyPattern.replaced(in: parts.joined(separator: " "), with: " ")), money: found.map(value))) }
        }
        let text = splitNumber.replaced(in: splitName.replaced(in: splitYears.replaced(in: text, with: "$1 $4$2 $5$3\n"), with: "$1 $2 $3"), with: "$1$2$3")
        for raw in text.components(separatedBy: .newlines) {
            let line = SmsReader.joined(raw)
            if let start = rowStart.first(line), let found = Self.day(start) {
                let rest = (line as NSString).substring(from: start.end)
                // A date directly after the transaction date is the value date.
                if day != nil, moneyPattern.all(rest).count < 2, parts.allSatisfy(\.isEmpty) {
                    parts.append(rest)
                    continue
                }
                close()
                (day, parts) = (found, [leadingDate.removed(from: rest).trimmingCharacters(in: .whitespaces)])
            } else if day != nil {
                if footer.found(line) {
                    close()
                    (day, parts) = (nil, [])
                } else if !line.isEmpty { parts.append(line) }
            }
        }
        close()
        return rows
    }

    /// A row counts only if the running balance proves its amount and its direction.
    private static func check(_ rows: [Line], _ opening: Decimal?) -> [Checked] {
        var previous = opening
        return rows.enumerated().map { position, row in
            var proven: (credit: Bool, amount: Decimal, balance: Decimal)?
            if let previous {
                search: for (index, amount) in row.money.enumerated() where amount != 0 {
                    for balance in row.money[(index + 1)...] {
                        if previous + size(amount) == balance { proven = (true, size(amount), balance) }
                        else if previous - size(amount) == balance { proven = (false, size(amount), balance) }
                        if proven != nil { break search }
                    }
                }
            }
            let values = row.money.filter { $0 != 0 }
            if proven == nil, position == 0 {
                // No earlier balance to compare with, so the bank's own wording must be clear.
                let debit = debitWords.found(row.text), credit = creditWords.found(row.text)
                if debit != credit, values.count >= 2 { proven = (credit, size(values[0]), values[1]) }
            }
            previous = proven?.balance ?? (values.count > 1 ? values[1] : row.money.last)
            return Checked(line: row, proven: proven)
        }
    }

    private static func provenCount(_ rows: [Checked]) -> Int { rows.count { $0.proven != nil } }

    /// The first of the best ones, like Python's max.
    private static func best<T>(_ options: [T], _ better: (T, T) -> Bool) -> T { options.dropFirst().reduce(options[0]) { better($1, $0) ? $1 : $0 } }

    private static func account(_ text: String) -> [Checked] {
        let rows = Array(split(text).prefix(maxRows + 1)), first = opening.first(text).map(value)
        // Some banks print the newest payment first.
        return best([check(rows, first), check(rows.reversed(), first)]) { provenCount($0) > provenCount($1) }
    }

    static func parse(_ texts: [String]) throws -> Statement {
        let (checked, text) = best(texts.map { (account($0), $0) }) { provenCount($0.0) > provenCount($1.0) }
        guard checked.count <= maxRows else { throw StatementProblem.tooLarge }
        let proven = provenCount(checked)
        if proven < 2 || proven * 2 < checked.count, texts.contains(where: cardStatement.found) { return try card(texts) }
        guard proven > 0 else { throw StatementProblem.notRecognized }

        let (last4, bank) = header(text)
        var rows: [Statement.Row] = [], unread: [Statement.Unread] = [], seen: [String: Int] = [:]
        for item in checked {
            guard let (credit, amount, balance) = item.proven else {
                unread.append(Statement.Unread(day: item.line.day, text: String(item.line.text.prefix(120))))
                continue
            }
            // The balance makes this the same key when statements overlap or are read again.
            let identity = "\(dayText(item.line.day))|\(credit ? "CREDIT" : "DEBIT")|\(amount)|\(balance)"
            seen[identity, default: 0] += 1
            let (merchant, method, upiId, reference) = describe(item.line.text)
            rows.append(Statement.Row(key: sha256("\(identity)|\(seen[identity]!)"), payment: ReadPayment(amount: amount, credit: credit, merchant: merchant, date: item.line.day, timeSource: "DATE_ONLY",
                method: method, category: category(item.line.text, merchant, method, credit), upiId: upiId, reference: reference, last4: last4, amountCertain: true)))
        }
        let days = checked.map(\.line.day)
        return Statement(card: false, verified: true, bank: bank, last4: last4, from: days.min()!, to: days.max()!, rows: rows, unread: unread)
    }

    private static func dayText(_ day: Date) -> String {
        let parts = istCalendar.dateComponents([.year, .month, .day], from: day)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    private static func header(_ text: String) -> (last4: String?, bank: String?) {
        // Other people's bank codes appear in the rows, so look only above them.
        var lines: [String] = []
        for line in String(text.prefix(6000)).components(separatedBy: .newlines) {
            if rowStart.found(line.trimmingCharacters(in: .whitespaces)), moneyPattern.found(line) || line.dropFirst(12).contains("/") { break }
            lines.append(line)
        }
        let header = lines.joined(separator: "\n")
        let accounts = Set(account.all(header).map { String($0[1]!.suffix(4)) })
        let code = ifsc.all(header).compactMap { banks[$0[1]!] }.first
        return (accounts.count == 1 ? accounts.first : nil, code ?? bankName(header))
    }

    private static func bankName(_ text: String) -> String? {
        guard let found = bankNames.first(text)?[0]?.lowercased() else { return nil }
        return found == "state bank of india" ? "SBI" : banks.values.first { $0.lowercased() == found }
    }

    // MARK: Descriptions

    private static let bill = Pattern(#"\bCREDIT CARD\b|\bSBI ?CARDS?\b|\bCC ?(?:BILL|PAYMENT)\b|\bCRED ?CLUB\b|\bCRED\b(?!IT)"#)
    private static let fundPurchase = Pattern(#"\bMUTUAL FUND\b|\bINDIAN CLEARING CORP|\bICCL\b|\bNSE CLEARING\b|\bNSCCL\b|\bBSE STAR\b"#)
    private static let noise = Set(["UPI", "DR", "CR", "P2M", "P2A", "P2P", "IMPS", "NEFT", "RTGS", "MMT", "INB", "MOB", "TO", "BY", "TRANSFER", "PAYMENT", "PAY", "NA",
                                    "TO TRANSFER", "BY TRANSFER", "WDL TFR", "DEP TFR", "COLLECT", "MB", "NB"] + banks.keys)
    private static let prefix = Pattern(#"^(?:(?:TO TRANSFER|BY TRANSFER|WDL TFR|DEP TFR|DEBIT|CREDIT(?! CARD)|ACH|NACH|ECS|DR|CR|INB|NEFT|RTGS|IMPS|POS|PURCHASE)\b[\s\-.]*)+"#)
    private static let upi = Pattern(#"\bUPI\b"#), bankTransfer = Pattern(#"\b(?:IMPS|NEFT|RTGS|MMT)\b"#), twelveDigits = Pattern(#"(?<!\d)\d{12}(?!\d)"#)
    private static let debitCard = Pattern(#"\b(?:POS|ATM|ECOM|DEBIT CARD|OTHPOS|PURCH)\b"#), transfer = Pattern(#"\b(?:NEFT|IMPS|RTGS|ACH|NACH|ECS|TRANSFER|TFR|INB|SIP)\b"#)
    private static let cash = Pattern(#"\bATM\b.*\b(?:WDL|WITHDRAWAL|CASH)\b|\b(?:NWD|ATW)\b"#)
    private static let separator = Pattern(#"/|(?<=\w)-(?=\w)|\s-\s?|-$"#), twoLetters = Pattern("[A-Za-z]{2}"), fiveDigits = Pattern(#"\d{5,}"#)
    private static let codes = Pattern(#"[*/:]+|\b[A-Z]*\d{6,}[A-Z\d]*\b"#, ignoreCase: false)

    private static func describe(_ text: String) -> (merchant: String, method: String, upiId: String?, reference: String?) {
        let upper = text.uppercased(), isUpi = upi.found(upper)
        var reference: String?
        if isUpi || bankTransfer.found(upper) {
            let found = Set(twelveDigits.all(text.filter { !$0.isWhitespace }).map { $0[0]! })
            reference = found.count == 1 ? found.first : nil
        }
        // Next to a space it may be cut off by a narrow column, and half an ID could belong to someone else.
        let whole = text as NSString
        func space(_ index: Int) -> Bool { index >= 0 && index < whole.length && whole.substring(with: NSRange(location: index, length: 1)).allSatisfy(\.isWhitespace) }
        let ids = Set(SmsReader.upiPattern.all(text).filter { !space($0.start - 1) && !space($0.end) }.map { $0[1]!.lowercased() })
        let method = isUpi ? "UPI" : debitCard.found(upper) ? "DEBIT_CARD" : transfer.found(upper) ? "BANK_TRANSFER" : "OTHER"
        if cash.found(upper) { return ("ATM WITHDRAWAL", method, nil, reference) }

        var name: String?
        if isUpi || text.contains("/") {
            let start = isUpi ? (text as NSString).range(of: "UPI", options: .caseInsensitive).location : 0
            name = separator.split((text as NSString).substring(from: start)).lazy.map { SmsReader.joined(trim($0, " -*:.")) }.first {
                !noise.contains($0.uppercased()) && !$0.contains("@") && twoLetters.found($0) && !fiveDigits.found($0) && ifsc.whole($0) == nil
            }
        }
        if name == nil {
            let plain = trim(SmsReader.joined(codes.replaced(in: text, with: " ")), " -.")
            let short = trim(prefix.removed(from: plain), " -.")
            name = short.isEmpty ? plain : short
        }
        return (name!.isEmpty ? SmsReader.unknown : String(name!.prefix(100)), method, ids.count == 1 ? ids.first : nil, reference)
    }

    private static func trim(_ text: String, _ characters: String) -> String { text.trimmingCharacters(in: CharacterSet(charactersIn: characters)) }

    private static func category(_ text: String, _ merchant: String, _ method: String, _ credit: Bool) -> String {
        if !credit, bill.found(text) { return "CARD_BILL_PAYMENT" }
        if !credit, fundPurchase.found(text) { return "INVESTMENT_PURCHASE" }
        return Categorizer.category(merchant, text, method, credit: credit)
    }

    // MARK: Credit cards. There is no running balance, so the rows must add up to the printed totals together.

    private static let cardStatement = Pattern(#"\b(?:minimum|total)\s*(?:amount|payment)\s*due\b|\btotal\s*dues\b"#)
    private static let plainNumber = #"(?:\d{1,3}(?:,\d{2,3})+\.\d{2}|\d+\.\d{2})"#
    private static let printedAmount = Pattern(#"(?<![\d.,/])("# + plainNumber + #")(?![\d.,/%])"#)
    private static let lastAmount = Pattern(#"(?<![\w.,/])(\+\s?|-)?(?:(?:₹|`|Rs\.?|INR|C)\s*)?("# + plainNumber + #")\s*(CR|DR|C|D)?\.?\s*[l●•]?\s*$"#)
    private static let cardNumber = Pattern(#"(?<![\w*])(?=[\dX* -]*[X*])(?:[\dX*]{4}[ -]?){3}(\d{4})(?!\w)"#)
    // Some layouts print a summary column to the left of the payments.
    private static let cardStart = Pattern(#"(?:^|\s{2,})(?:\d{1,4}[ .)]+)?"# + date, ignoreCase: false)
    private static let cardLeading = Pattern(#"^[\s|]*(?:"# + date + #")?[\s|]*(?:\d{1,2}:\d{2}(?::\d{2})?(?:\s*[AP]M)?)?[\s|]*"#)
    private static let datePattern = Pattern(date, ignoreCase: false)
    private static let rewardPoints = Pattern(#"reward\s*point"#), serial = Pattern(#"^\d{8,}\s+"#, ignoreCase: false)
    private static let foreignAmount = Pattern(#"\s+(?:[A-Z]{3}\s*)?"# + plainNumber + #"(?:\s*[A-Z]{3})?$"#, ignoreCase: false)
    private static let points = Pattern(#"\s+[+-]?\s?\d{1,6}$"#, ignoreCase: false), country = Pattern(#"\s+(?:IN|IND)$"#, ignoreCase: false)
    private static let cardPayment = Pattern(#"\bPAYMENT\b|\bAUTO ?(?:DEBIT|PAY)\b|\bBBPS\b|\b(?:NEFT|IMPS|RTGS|NACH)\b"#)
    private static let notCardPayment = Pattern(#"\b(?:REFUND|REVERSAL|REVERSED|CASHBACK|REWARD)"#)

    private struct CardRow { let day: Date; let credit: Bool; let amount: Decimal; let text: String; let card: String? }

    private static func cardRows(_ text: String) -> [CardRow] {
        let hasPoints = rewardPoints.found(text)
        var rows: [CardRow] = [], day: Date?, parts: [String] = [], card: String?
        for line in text.components(separatedBy: .newlines) {
            if let number = cardNumber.first(line) { card = number[1] }
            if let match = cardStart.first(line), let found = Self.day(match) {
                (day, parts) = (found, [cardLeading.removed(from: (line as NSString).substring(from: match.end))])
            } else if day != nil, !SmsReader.joined(line).isEmpty { parts.append(line) }
            guard let current = day else { continue }
            let joined = SmsReader.joined(parts.joined(separator: " "))
            if let amount = lastAmount.first(joined) {
                let description = cardText((joined as NSString).substring(to: amount.start), hasPoints), value = number(amount[2]!)
                // A second date means a loan or offer table, not a payment.
                if twoLetters.found(description), !datePattern.found(description), value != 0 {
                    rows.append(CardRow(day: current, credit: amount[3]?.uppercased().hasPrefix("C") == true || amount[1] != nil, amount: value, text: description, card: card))
                }
                (day, parts) = (nil, [])
            } else if parts.count >= 4 { (day, parts) = (nil, []) }
        }
        let cards = Set(cardNumber.all(text).map { $0[1]! })
        return cards.count == 1 ? rows.map { CardRow(day: $0.day, credit: $0.credit, amount: $0.amount, text: $0.text, card: cards.first) } : rows
    }

    private static func cardText(_ text: String, _ hasPoints: Bool) -> String {
        // Foreign amount, then reward points, sit between the description and the amount.
        var text = foreignAmount.removed(from: serial.removed(from: trim(text, " |")))
        if hasPoints { text = points.removed(from: text) }
        return trim(country.removed(from: text), " |-+")
    }

    private static func addsUp(_ rows: [CardRow], _ text: String) -> Bool {
        if rows.isEmpty { return false }
        var printed: [Decimal: Int] = [:]
        for match in printedAmount.all(text) { printed[number(match[1]!), default: 0] += 1 }
        for row in rows { printed[row.amount, default: 0] -= 1 }
        printed = printed.filter { $0.value > 0 }
        let debits = rows.filter { !$0.credit }.map(\.amount).reduce(0, +), credits = rows.filter(\.credit).map(\.amount).reduce(0, +)
        if debits == 0 || printed[debits] != nil, credits == 0 || printed[credits] != nil { return true }
        // Previous balance + spending - payments = total due.
        return printed.keys.contains { printed[$0 + debits - credits] != nil }
    }

    private static func card(_ texts: [String]) throws -> Statement {
        let (rows, verified, text) = best(texts.map { text in let rows = cardRows(text); return (rows, addsUp(rows, text), text) }) { $0.1 != $1.1 ? $0.1 : $0.0.count > $1.0.count }
        guard !rows.isEmpty else { throw StatementProblem.cardLayout }
        guard rows.count <= maxRows else { throw StatementProblem.tooLarge }
        var seen: [String: Int] = [:]
        let read = rows.map { row in
            let name = row.text.uppercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
            let identity = "card|\(row.card ?? "")|\(dayText(row.day))|\(row.credit ? "CREDIT" : "DEBIT")|\(row.amount)|\(name)"
            seen[identity, default: 0] += 1
            var category = "CARD_BILL_PAYMENT"
            if !row.credit || !cardPayment.found(row.text) || notCardPayment.found(row.text) {
                category = Categorizer.category(row.text, "", "CREDIT_CARD", credit: row.credit)
                // A fee that mentions the card is spending, not a bill payment.
                if category == "CARD_BILL_PAYMENT" { category = Book.none }
            }
            return Statement.Row(key: sha256("\(identity)|\(seen[identity]!)"), payment: ReadPayment(amount: row.amount, credit: row.credit, merchant: String(row.text.prefix(100)), date: row.day,
                timeSource: "DATE_ONLY", method: "CREDIT_CARD", category: category, upiId: nil, reference: nil, last4: row.card, amountCertain: verified))
        }
        let cards = Set(rows.map(\.card)), days = rows.map(\.day)
        return Statement(card: true, verified: verified, bank: bankName(text), last4: cards.count == 1 ? cards.first! : nil, from: days.min()!, to: days.max()!, rows: read, unread: [])
    }
}
