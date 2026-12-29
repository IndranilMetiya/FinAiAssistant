import Foundation

/// What one bank message says about a payment.
struct ReadPayment: Equatable {
    var amount: Decimal
    var credit: Bool
    var merchant: String
    var date: Date
    /// BANK_REPORTED, MESSAGE_RECEIVED or DATE_ONLY.
    var timeSource: String
    var method: String
    var category: String
    var upiId, reference, last4: String?
    /// The text leaves no doubt about which number is the amount.
    var amountCertain: Bool
}

struct Rejected: Error, Equatable {
    let reason: String
    init(_ reason: String) { self.reason = reason }
}

/// A regular expression that behaves like Python's re module with IGNORECASE.
struct Pattern: Sendable {
    struct Match {
        fileprivate let text: NSString
        fileprivate let result: NSTextCheckingResult
        var start: Int { result.range.location }
        var end: Int { NSMaxRange(result.range) }
        func range(_ name: String) -> NSRange { result.range(withName: name) }
        subscript(_ name: String) -> String? { cut(result.range(withName: name)) }
        subscript(_ group: Int) -> String? { cut(result.range(at: group)) }
        private func cut(_ range: NSRange) -> String? { range.location == NSNotFound ? nil : text.substring(with: range) }
    }

    private let expression, complete: NSRegularExpression
    init(_ pattern: String, ignoreCase: Bool = true) {
        let options: NSRegularExpression.Options = ignoreCase ? .caseInsensitive : []
        expression = try! NSRegularExpression(pattern: pattern, options: options)
        complete = try! NSRegularExpression(pattern: #"\A(?:"# + pattern + #")\z"#, options: options)
    }
    func all(_ text: String) -> [Match] {
        let text = text as NSString
        return expression.matches(in: text as String, range: NSRange(location: 0, length: text.length)).map { Match(text: text, result: $0) }
    }
    func first(_ text: String) -> Match? { Self.first(expression, text) }
    private static func first(_ expression: NSRegularExpression, _ text: String) -> Match? {
        let text = text as NSString
        return expression.firstMatch(in: text as String, range: NSRange(location: 0, length: text.length)).map { Match(text: text, result: $0) }
    }
    func found(_ text: String) -> Bool { first(text) != nil }
    /// The whole text, like Python's fullmatch.
    func whole(_ text: String) -> Match? { Self.first(complete, text) }
    func removed(from text: String) -> String { replaced(in: text, with: "") }
    /// $1 in the template is the first group.
    func replaced(in text: String, with template: String) -> String {
        expression.stringByReplacingMatches(in: text, range: NSRange(location: 0, length: (text as NSString).length), withTemplate: template)
    }
    /// Like Python's re.split, for patterns without groups.
    func split(_ text: String) -> [String] {
        let whole = text as NSString
        var parts: [String] = [], from = 0
        for match in all(text) {
            parts.append(whole.substring(with: NSRange(location: from, length: match.start - from)))
            from = match.end
        }
        return parts + [whole.substring(from: from)]
    }
}

/// Reads bank messages on the phone. This is the Swift copy of ai-service/sms_parser.py and the files it uses.
/// Change both together, then run make-examples.py: the tests compare the two.
/// Messages that are unknown or can be read in two ways are refused, never guessed.
enum SmsReader {
    static let unknown = "UNKNOWN MERCHANT"

    static func read(_ body: String, sender: String? = nil, received: Date?, now: Date = .now) throws -> ReadPayment {
        let text = joined(body)
        if let sender, !sender.isEmpty, phoneNumber.whole(sender.filter { !$0.isWhitespace && $0 != "-" }) != nil { throw Rejected("PERSONAL_SENDER") }
        if notATransaction.found(text) || badBody.found(text) { throw Rejected("NOT_A_TRANSACTION") }
        let ids = identifiers(text)
        var payment: ReadPayment
        if let known = try fromTemplate(text, received, ids) {
            payment = known
        } else {
            // Without a masked account or card it may be an advertisement.
            guard ids.last4 != nil else { throw Rejected("NO_ACCOUNT") }
            payment = try generic(text, received, ids)
        }
        if payment.date > now.addingTimeInterval(86400) { throw Rejected("FUTURE_DATE") }
        payment.category = Categorizer.category(payment.merchant, body, payment.method, credit: payment.credit)
        return payment
    }

    static func joined(_ text: String) -> String {
        text.unicodeScalars.split { $0.properties.isWhitespace }.map { String($0) }.joined(separator: " ")
    }

    // MARK: Known layouts

    private static let phoneNumber = Pattern(#"\+?\d{10,13}"#)
    private static let notATransaction = Pattern(
        #"\b(?:otp|one[\s-]time password|verification code)\s*(?:is|:|for|to)\b|"#
        + #"\bis\s+(?:your|the)\s+(?:\w+\s+){0,3}(?:otp|one[\s-]time password|code)\b|"#
        + #"\b(?:has\s+)?request(?:ed|ing)\s+(?:money|payment|rs|inr|₹)|\bcollect request\b|"#
        + #"\b(?:failed|declined|unsuccessful)\b|"#
        + #"\b(?:payment|amount|bill|emi|minimum|total)\s+(?:amount\s+)?(?:is\s+)?due\b|\bdue (?:on|date|by)\b|"#
        + #"\bpre-?approved\b|\bapply now\b|\bcongratulations\b"#)

    private static let rupees = #"(?:INR|Rs\.?|₹)\s*"#
    private static let amt = #"(?<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]*\d)"#
    private static let mask = #"(?:no\.?\s*)?(?:ending\s+)?[x*]*\s?\d{3,6}"#
    private static let acct = #"(?:a/c|ac|acct|account)\.?\s*"# + mask
    private static let when = #"(?<date>\d{4}-\d{2}-\d{2}|\d{1,2}[-/]\d{1,2}[-/]\d{2,4}|\d{1,2}[- ]?[A-Za-z]{3}[- ]?\d{2,4})"#
        + #"(?:[\s,:]+(?:at\s+)?(?<time>\d{1,2}:\d{2}(?::\d{2})?(?:\s?[AP]M)?))?(?:\s*IST)?"#
    private static let who = #"(?<merchant>.{1,120}?)"#
    private static let stop = #"(?=\s*(?:\.\s|\.?$|\(|;|,|\bref|\bUPI\b|\bavl|\bavail|\bnot you|\bif not|\bcall\b|\bsms\b|-SBI))"#

    private struct Template: Sendable {
        let credit: Bool
        let method: String
        let pattern: Pattern
        init(_ credit: Bool, _ method: String, _ pattern: String) { (self.credit, self.method, self.pattern) = (credit, method, Pattern(pattern)) }
    }

    private static let templates = [
        Template(false, "UPI", #"\bsent\s+\#(rupees)\#(amt)\s+from\s+.{2,40}?\#(acct)\s+to\s+\#(who)\s+on\s+\#(when)"#),
        Template(false, "CARD", #"\#(rupees)\#(amt)\s+spent\s+(?:on|using|via|from)\s+.{0,40}?card\s*\#(mask)\s+at\s+\#(who)\s+on\s+\#(when)"#),
        Template(false, "CARD", #"\#(rupees)\#(amt)\s+spent\s+(?:on|using|via|from)\s+.{0,40}?card\s*\#(mask)\s+on\s+\#(when)\s+(?:at|on)\s+\#(who)\#(stop)"#),
        Template(false, "CARD", #"\bspent\s+\#(rupees)\#(amt)\s+.{0,30}?card\s*\#(mask)\s+\#(when)\s+\#(who)\#(stop)"#),
        Template(false, "UPI", #"\b\#(acct)\s+(?:is\s+)?debited\s+(?:for|with)\s+\#(rupees)\#(amt)\s+on\s+\#(when)\s*[;,&]\s*(?:and\s+)?\#(who)\s+credited\b"#),
        Template(false, "UPI", #"\b\#(acct)[\s-]*debited\s+by\s+(?:\#(rupees))?\#(amt)\s+on\s+(?:date\s+)?\#(when)\s+(?:trf|transfer(?:red)?)\s+to\s+\#(who)\#(stop)"#),
        Template(true, "UPI", #"\b\#(acct)[\s-]*credited\s+by\s+(?:\#(rupees))?\#(amt)\s+on\s+(?:date\s+)?\#(when)\s+(?:trf|transfer(?:red)?)\s+from\s+\#(who)\#(stop)"#),
        Template(false, "UPI", #"\#(rupees)\#(amt)\s+debited\s+(?:from\s+)?\#(acct)\s+\#(when)\s+UPI/P2[AM]/\d+/\#(who)\#(stop)"#),
        Template(true, "UPI", #"\#(rupees)\#(amt)\s+credited\s+(?:to\s+)?\#(acct)\s+\#(when)\s+UPI/P2[AM]/\d+/\#(who)\#(stop)"#),
        Template(true, "UPI", #"\#(rupees)\#(amt)\s+credited\s+to\s+.{0,40}?\#(acct)\s+on\s+\#(when)\s+(?:from|by)\s+(?:VPA\s+)?\#(who)\#(stop)"#),
        Template(true, "UPI", #"\b\#(acct)\s+is\s+credited\s+with\s+\#(rupees)\#(amt)\s+on\s+\#(when)\s+from\s+\#(who)\#(stop)"#),
    ]

    private static func fromTemplate(_ text: String, _ received: Date?, _ ids: Identifiers) throws -> ReadPayment? {
        var found: [NSRange: (Template, Pattern.Match)] = [:]
        for template in templates {
            for match in template.pattern.all(text) where found[match.range("amount")] == nil { found[match.range("amount")] = (template, match) }
        }
        guard let (template, match) = found.first?.value else { return nil }
        if found.count > 1 { throw Rejected("AMBIGUOUS") }
        guard let day = day(match["date"]!) else { throw Rejected("DATE_INVALID") }
        let date: Date, source: String
        if let time = match["time"] {
            guard let clock = clock(time) else { throw Rejected("TIME_INVALID") }
            (date, source) = (day.addingTimeInterval(clock), "BANK_REPORTED")
        } else {
            (date, source) = timeFor(day, received)
        }
        return ReadPayment(amount: try amount(match["amount"]!), credit: template.credit, merchant: cleanName(match["merchant"]!) ?? unknown, date: date, timeSource: source,
                           method: templateMethod(template.method, text), category: "", upiId: ids.upiId, reference: ids.reference, last4: ids.last4, amountCertain: true)
    }

    private static let upiHint = Pattern(#"\bupi\b|@"#), transfer = Pattern(#"\b(?:NEFT|IMPS|RTGS)\b"#), debitCard = Pattern(#"\bdebit\s+card\b"#)
    // Only credit cards report a remaining limit.
    private static let creditCard = Pattern(#"\bcredit\s+card\b|\b(?:avl|available|avail)\.?\s*(?:cr(?:edit)?\s*)?(?:limit|lmt)\b"#)

    private static func templateMethod(_ method: String, _ text: String) -> String {
        if method == "UPI", !upiHint.found(text), transfer.found(text) { return "BANK_TRANSFER" }
        if method != "CARD" { return method }
        return debitCard.found(text) ? "DEBIT_CARD" : creditCard.found(text) ? "CREDIT_CARD" : "CARD"
    }

    // MARK: Any other bank

    private static let genericAmount = #"(?:INR\b|Rs\.?\s*|₹)\s*(?<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]|\.\d)"#
    private static let action = #"(?<action>debited|credited|spent|paid|received|withdrawn|transferred)"#
    private static let events = [
        Pattern(genericAmount + #"\s+(?:(?:has been|was|is)\s+)?"# + action + #"\b"#),
        Pattern(action + #"\s+(?:(?:by|with|for|of|amount of)\s+)?"# + genericAmount),
    ]
    private static let badBody = Pattern(
        #"\b(?:transaction|payment|transfer)\s+(?:(?:has|was|is)\s+)?(?:been\s+)?(?:failed|declined|unsuccessful|pending)\b|"#
        + #"\b(?:will be|to be)\s+(?:debited|credited)\b|\byour (?:otp|one.time password)\s+is\b"#)
    private static let instrument = Pattern(#"\b(?:UPI|NEFT|IMPS|RTGS|bank account|account|a/c|credit card|debit card|card ending|card no|ATM)\b"#)
    private static let you = Pattern(#"\byou\s+(?:have\s+)?$"#)
    private static let intoAccount = Pattern(#"^\s+(?:in|into|to)\s+your\s+(?:bank\s+)?account\b"#)
    private static let intoCard = Pattern(#"^\s+(?:on|to|towards|for|against)\s+your\s+(?:\w+\s+){0,3}credit\s+card\b"#)
    private static let fromAccount = Pattern(#"^\s+from\s+your\s+(?:bank\s+)?account\b"#)

    private static func generic(_ text: String, _ received: Date?, _ ids: Identifiers) throws -> ReadPayment {
        let matches = events.flatMap { $0.all(text) }
        guard let match = matches.first else { throw Rejected("NO_AMOUNT") }
        if matches.count > 1 { throw Rejected("AMBIGUOUS") }
        let whole = text as NSString
        func piece(_ from: Int, _ to: Int) -> String {
            let from = max(0, from)
            return whole.substring(with: NSRange(location: from, length: max(0, min(to, whole.length) - from)))
        }
        let context = piece(match.start - 100, match.end + 240)
        guard instrument.found(context) else { throw Rejected("NO_PAYMENT_CONTEXT") }

        let action = match["action"]!.lowercased()
        let credit: Bool
        if ["paid", "received", "transferred"].contains(action) {
            let after = piece(match.end, match.end + 80)
            let byYou = you.found(piece(match.start - 30, match.start))
            // The second one is a bill payment that the card issuer has received.
            if intoAccount.found(after) || (action == "received" && !byYou && intoCard.found(after)) {
                if byYou && action != "received" { throw Rejected("AMBIGUOUS_DIRECTION") }
                credit = true
            } else if fromAccount.found(after) {
                if action == "received" { throw Rejected("AMBIGUOUS_DIRECTION") }
                credit = false
            } else if byYou {
                credit = action == "received"
            } else {
                throw Rejected("AMBIGUOUS_DIRECTION")
            }
        } else {
            credit = action == "credited"
        }

        let rest = piece(match.end, match.end + 240)
        guard let (date, source) = transactionTime(rest, received) ?? received.map({ ($0, "MESSAGE_RECEIVED") }) else { throw Rejected("NO_DATE") }
        let value = try amount(match["amount"]!)
        return ReadPayment(amount: value, credit: credit, merchant: counterparty(rest, credit: credit), date: date, timeSource: source, method: genericMethod(context),
                           category: "", upiId: ids.upiId, reference: ids.reference, last4: ids.last4, amountCertain: certain(text, value))
    }

    private static let methods = [(Pattern(#"\b(?:UPI|VPA)\b"#), "UPI"), (Pattern(#"\b(?:NEFT|IMPS|RTGS|bank transfer)\b"#), "BANK_TRANSFER"),
                                  (Pattern(#"\bcredit\s+card\b"#), "CREDIT_CARD"), (Pattern(#"\b(?:debit\s+card|ATM)\b"#), "DEBIT_CARD")]
    private static func genericMethod(_ text: String) -> String { methods.first { $0.0.found(text) }?.1 ?? "OTHER" }

    // MARK: Amounts

    private static let validAmount = Pattern(#"(?:\d+|\d{1,3}(?:,\d{3})+|\d{1,2}(?:,\d{2})*,\d{3})(?:\.\d{1,2})?"#)

    private static func amount(_ text: String) throws -> Decimal {
        guard validAmount.whole(text) != nil, text.allSatisfy(\.isASCII), let value = Decimal(string: text.replacingOccurrences(of: ",", with: ""), locale: Locale(identifier: "en_US_POSIX")),
              value > 0, value < 10_000_000_000_000 else { throw Rejected("AMOUNT_INVALID") }
        return value
    }

    private static let evidence: [Pattern] = {
        let currency = #"(?:INR\b|Rs\.?|₹)"#, amount = #"(?<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]|\.\d)"#
        let action = "(?:debited|credited|spent|paid|received|withdrawn|transferred)"
        return [
            Pattern(#"\#(currency)\s*\#(amount)\s+(?:(?:has been|was|is)\s+)?\#(action)\b"#),
            Pattern(#"\b\#(action)\s+(?:(?:by|with|for|of|amount of)\s+)?\#(currency)\s*\#(amount)"#),
            Pattern(#"\bhas been used for a transaction of\s+\#(currency)\s*\#(amount)"#),
        ]
    }()

    private static func certain(_ text: String, _ value: Decimal) -> Bool {
        let found = evidence.flatMap { $0.all(text) }
        guard Set(found.map { $0.range("amount") }).count == 1 else { return false }
        return (try? amount(found[0]["amount"]!)) == value
    }

    // MARK: Dates and times

    private static let datePattern = Pattern(
        #"\b(?:on\s+|(?:transaction\s+)?date\s*:\s*)(?<date>(?:\d{4}-\d{1,2}-\d{1,2}|\d{1,2}[-/]\d{1,2}[-/](?:\d{4}|\d{2})|"#
        + #"[A-Za-z]{3,9}\s+\d{1,2},?\s+\d{4}|\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4}|\d{1,2}[- ]?[A-Za-z]{3}[- ]?(?:\d{4}|\d{2})))(?![\w/-])"#
        + #"(?:\s+(?:(?:at\s+)|(?:time\s*:\s*))?(?<time>\d{1,2}:\d{2}(?::\d{2})?(?:\s*[AP]M)?)(?:\s*(?<zone>IST|UTC|GMT|Z|[+-]\d{2}:?\d{2}))?)?"#)

    private static func transactionTime(_ text: String, _ received: Date?) -> (Date, String)? {
        guard let match = datePattern.first(text), let day = day(match["date"]!) else { return nil }
        guard let time = match["time"] else { return timeFor(day, received) }
        guard let clock = clock(time) else { return nil }
        var offset = 19800
        let zone = (match["zone"] ?? "IST").uppercased()
        if ["UTC", "GMT", "Z"].contains(zone) { offset = 0 } else if zone != "IST" {
            let digits = zone.filter(\.isNumber)
            guard let hours = Int(digits.prefix(2)), let minutes = Int(digits.suffix(2)), hours < 24, minutes < 60 else { return nil }
            offset = (hours * 3600 + minutes * 60) * (zone.hasPrefix("-") ? -1 : 1)
        }
        return (day.addingTimeInterval(clock + Double(19800 - offset)), "BANK_REPORTED")
    }

    /// The message has a date but no time. Its arrival time counts only if it arrived on that day.
    private static func timeFor(_ day: Date, _ received: Date?) -> (Date, String) {
        if let received, istCalendar.isDate(received, inSameDayAs: day) { return (received, "MESSAGE_RECEIVED") }
        return (day, "DATE_ONLY")
    }

    private static let months = ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"]
    private static let dayForms: [Pattern] = [
        Pattern(#"(?<y>\d{4})-(?<m>\d{1,2})-(?<d>\d{1,2})"#),
        Pattern(#"(?<d>\d{1,2})(?<s>[-/])(?<m>\d{1,2})\k<s>(?<y>\d{4}|\d{2})"#),
        Pattern(#"(?<n>[a-z]{3,9})\s+(?<d>\d{1,2}),?\s+(?<y>\d{4})"#),
        Pattern(#"(?<d>\d{1,2})\s+(?<n>[a-z]{3,9})\s+(?<y>\d{4})"#),
        Pattern(#"(?<d>\d{1,2})(?<s>[- ]?)(?<n>[a-z]{3})\k<s>(?<y>\d{4}|\d{2})"#),
    ]

    /// Midnight in India on that day, or nil when the date does not exist.
    private static func day(_ text: String) -> Date? {
        for form in dayForms {
            guard let match = form.whole(text), var year = Int(match["y"]!), let number = Int(match["d"]!) else { continue }
            var month = 0
            if match.range("n").location != NSNotFound {
                let name = match["n"]!.lowercased()
                month = (months.firstIndex { $0 == name || $0.prefix(3) == name } ?? -1) + 1
            } else {
                month = Int(match["m"]!) ?? 0
            }
            if match["y"]!.count == 2 { year += year < 69 ? 2000 : 1900 }
            guard year > 0, (1...12).contains(month), number > 0 else { return nil }
            let wanted = DateComponents(year: year, month: month, day: number)
            guard let date = istCalendar.date(from: wanted), istCalendar.dateComponents([.year, .month, .day], from: date) == wanted else { return nil }
            return date
        }
        return nil
    }

    private static let clockForm = Pattern(#"(?<h>\d{1,2}):(?<m>\d{2})(?::(?<s>\d{2}))?\s*(?<half>[AP]M)?"#)

    /// Seconds since midnight.
    private static func clock(_ text: String) -> Double? {
        guard let match = clockForm.whole(text), var hour = Int(match["h"]!), let minute = Int(match["m"]!), let second = Int(match["s"] ?? "0"), minute < 60, second < 60 else { return nil }
        if let half = match["half"]?.uppercased() {
            guard (1...12).contains(hour) else { return nil }
            hour = hour % 12 + (half == "PM" ? 12 : 0)
        }
        return hour < 24 ? Double(hour * 3600 + minute * 60 + second) : nil
    }

    // MARK: Names

    private static let nameEnd = #"(?=\s+(?:on|at|via|using|through|ref(?:erence)?|txn|utr|date|time|available balance|balance|UPI (?:ID|transaction)|VPA|"#
        + #"merchant\s*(?:name|:)|payee\s*(?:name|:)|beneficiary\s*(?:name|:)|recipient\s*(?:name|:)|remitter\s*(?:name|:)|sender\s*(?:name|:)|"#
        + #"important note|if you)\b|[;|]|\.(?:\s|$)|$)"#
    private static let idInBrackets = Pattern(#"\s*\([^()]*@[^()]*\)\s*$"#)
    private static let masked = Pattern(#"\*{2,}|\bX{3,}\w*\b"#), letter = Pattern("[A-Za-z]")
    private static let notAName = Pattern(#"^(?:your\b|a/c\b|account\b|card\b|bank account\b|VPA\b|UPI\b|XX+\d|\d{1,2}:\d{2})"#)
    private static let idFirst = Pattern(#"^(?:VPA\s+)?\S+@\S+\s+"#)

    private static func cleanName(_ value: String) -> String? {
        let name = idInBrackets.removed(from: value.trimmingCharacters(in: CharacterSet(charactersIn: " .,:;-"))).trimmingCharacters(in: .whitespacesAndNewlines)
        if name.isEmpty || name.unicodeScalars.count > 255 || name.contains("@") || masked.found(name) || !letter.found(name) || notAName.found(name)
            || ["UNKNOWN", unknown, "NA", "N/A"].contains(name.uppercased()) { return nil }
        return name
    }

    private struct Names: Sendable { let labels: [Pattern]; let link: Pattern }
    private static let senders = Names(labels: [#"(?:remitter|sender|payer)(?:\s+name)?\s*:"#, #"(?:received\s+from|credited\s+from)"#].map { Pattern(#"\b"# + $0 + #"\s*(.+?)"# + nameEnd) },
                                       link: Pattern(#"\bfrom\s+(.+?)"# + nameEnd))
    private static let payees = Names(labels: [#"(?:merchant|payee|beneficiary|recipient)(?:\s+name)?\s*:"#, #"(?:info\s*:|paid\s+to)"#].map { Pattern(#"\b"# + $0 + #"\s*(.+?)"# + nameEnd) },
                                      link: Pattern(#"\b(?:to|at)\s+(.+?)"# + nameEnd))

    private static func counterparty(_ text: String, credit: Bool) -> String {
        let names = credit ? senders : payees
        for label in names.labels {
            let matches = label.all(text)
            if matches.isEmpty { continue }
            let distinct = Set(matches.compactMap { cleanName($0[1]!) })
            return distinct.count == 1 ? distinct.first! : unknown
        }
        for match in names.link.all(text) {
            let candidate = match[1]!
            // "to VPA shop@bank SHOP NAME": the name follows the UPI ID.
            if let name = cleanName(idFirst.removed(from: candidate)) { return name }
            if candidate.contains("@") || candidate.contains("*") { return unknown }
        }
        return unknown
    }

    // MARK: UPI ID, reference and account digits. Each counts only when the text has exactly one.

    struct Identifiers: Equatable { let upiId, reference, last4: String? }
    static let upiPattern = Pattern(#"(?<![\w.@-])([A-Za-z0-9][\w.\-]{1,190}@[A-Za-z][A-Za-z0-9]{1,60})(?![\w@-]|\.[A-Za-z0-9])"#)
    private static let referencePattern = Pattern(#"\b(?:refno|ref(?:erence)?|rrn|utr|upi|imps|neft|rtgs)\b[\s.:#/-]*"#
        + #"(?:(?:no|number|id|ref|refno|reference|transaction|txn|is|p2[am])\b[\s.:#/-]*){0,4}([A-Z]{0,6}\d[A-Z0-9]{7,21})\b"#)
    private static let accountPattern = Pattern(#"\b(?:a/c|ac|acct|account|card)\b\.?\s*(?:(?:no|number|ending|with|in|is)\b\.?\s*){0,3}"#
        + #"(?:[x*]+[\s-]*\d{0,14}?(\d{3,4})|(\d{4}))(?!\d|[.,]\d)\b"#)

    static func identifiers(_ text: String) -> Identifiers {
        func only(_ values: [String]) -> String? { Set(values).count == 1 ? values[0] : nil }
        return Identifiers(upiId: only(upiPattern.all(text).map { $0[1]!.lowercased() }), reference: only(referencePattern.all(text).map { $0[1]!.uppercased() }),
                           last4: only(accountPattern.all(text).map { ($0[1] ?? $0[2])! }))
    }
}

/// The Swift copy of ai-service/transaction_categorizer.py.
enum Categorizer {
    private static let rules: [(String, [String])] = [
        ("GROCERIES", ["AMAZON PAY IN GROCERY", "AMAZON FRESH", "INSTAMART", "BLINKIT", "ZEPTO", "BIGBASKET", "DMART"]),
        ("FOOD_AND_DINING", ["SWIGGY", "ZOMATO", "KFC", "DOMINOS", "MCDONALDS"]),
        ("SHOPPING", ["AMAZON PAY IN E COMMERCE", "FLIPKART", "MYNTRA", "AJIO"]),
        ("FUEL", ["INDIAN OIL", "HPCL", "BPCL", "NAYARA"]),
        ("TRANSPORT", ["UBER", "OLA", "RAPIDO"]),
        ("TRAVEL", ["IRCTC", "MAKEMYTRIP", "EASEMYTRIP"]),
        ("ENTERTAINMENT", ["NETFLIX", "SPOTIFY", "BOOKMYSHOW"]),
        ("UTILITIES", ["CESC", "WBSEDCL"]),
        ("HEALTHCARE", ["APOLLO PHARMACY", "MEDPLUS"]),
    ]
    private static let selfTransfer = Pattern(#"\bself[\s-]+transfer\b|\btransfer(?:red)?\s+to\s+(?:your|my)\s+own\s+(?:bank\s+)?account\b|\btransfer\s+between\s+(?:your|my)\s+own\s+accounts\b"#)
    private static let transfer = Pattern(#"\bp2p\s+(?:transfer|payment)\b|\bperson[\s-]+to[\s-]+person\s+(?:transfer|payment)\b|\bpersonal\s+transfer\b"#)
    private static let fund = Pattern(#"\b(?:MUTUAL FUND|MIRAE ASSET|MOTILAL OSWAL|NIPPON INDIA|QUANT MF|SBI MF)\b"#, ignoreCase: false)
    private static let purchase = Pattern(#"\b(?:SIP|SYSTEMATIC INVESTMENT PLAN|MUTUAL FUND PURCHASE|MF PURCHASE)\b"#), redemption = Pattern(#"\b(?:REDEMPTION|REDEEMED)\b"#)
    private static let billMerchant = Pattern(#"^CRED(?: CLUB)?$|\bCREDIT CARD\b|\bCC (?:BILL|PAYMENT)\b"#, ignoreCase: false)
    private static let billDebit = Pattern(#"(?:INR|Rs\.?|₹)\s*\d[\d,.]*.{0,140}?(?:\b(?:towards|for)\s+(?:your\s+|the\s+)?(?:\w+\s+)?(?:bank\s+)?credit\s+card\b|\bcredit\s+card\s+(?:bill|dues|outstanding)\b)"#)
    private static let billCredit = Pattern(#"\bpayment\b.{0,100}?\b(?:received|credited)\b|\b(?:received|credited)\b.{0,60}?\bpayment\b"#)
    private static let cardPurchase = Pattern(#"\bspent\b|\bused for a transaction\b|\bpurchase\b"#)
    private static let notABill = Pattern(#"\b(?:refund(?:ed)?|revers(?:al|ed)|cashback|reward)\b"#)

    static func category(_ merchant: String, _ body: String, _ method: String, credit: Bool) -> String {
        let name = merchant.uppercased().split { !$0.isASCII || !($0.isLetter || $0.isNumber) }.joined(separator: " ")
        // A payment to a credit card moves money you already spent; it is not a new expense.
        if isCardBill(name, SmsReader.joined(body), method, credit) { return "CARD_BILL_PAYMENT" }
        let bankTransfer = method == "UPI" || method == "BANK_TRANSFER"
        if bankTransfer {
            if selfTransfer.found(body) { return "SELF_TRANSFER" }
            // Only an identified fund together with explicit words.
            if fund.found(name) {
                if !credit && purchase.found(body) { return "INVESTMENT_PURCHASE" }
                if credit && redemption.found(body) { return "INVESTMENT_REDEMPTION" }
            }
        }
        let words = " " + name + " "
        if let rule = rules.first(where: { $0.1.contains { words.contains(" " + $0 + " ") } }) { return rule.0 }
        return bankTransfer && transfer.found(body) ? "TRANSFER" : "UNCATEGORIZED"
    }

    private static func isCardBill(_ name: String, _ body: String, _ method: String, _ credit: Bool) -> Bool {
        if notABill.found(body) { return false }
        if credit { return method == "CREDIT_CARD" && billCredit.found(body) }
        return !cardPurchase.found(body) && (billMerchant.found(name) || billDebit.found(body))
    }
}
