import CryptoKit
import Foundation

let ist = TimeZone(identifier: "Asia/Kolkata")!
let istCalendar: Calendar = {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = ist
    calendar.locale = Locale(identifier: "en_IN")
    return calendar
}()

// The same lists as the website.
let categories = [
    "FOOD_AND_DINING", "GROCERIES", "SHOPPING", "FUEL", "TRANSPORT", "TRAVEL", "ENTERTAINMENT", "UTILITIES", "HEALTHCARE",
    "ELECTRONICS", "EDUCATION", "PERSONAL_CARE", "OTHER", "INVESTMENT_PURCHASE", "INVESTMENT_REDEMPTION", "CARD_BILL_PAYMENT",
    "TRANSFER", "SELF_TRANSFER", "UNCATEGORIZED",
]
let paymentMethods = ["UPI", "CREDIT_CARD", "DEBIT_CARD", "BANK_TRANSFER", "WALLET", "CASH", "OTHER", "CARD", "NET_BANKING", "UNKNOWN"]

private func rounded(_ value: Decimal, _ places: Int) -> Decimal {
    var from = value, to = Decimal()
    NSDecimalRound(&to, &from, places, .plain)
    return to
}

private func digits(_ value: Decimal, _ smallest: Int, _ largest: Int) -> String {
    let formatter = NumberFormatter()
    formatter.locale = Locale(identifier: "en_IN")
    formatter.numberStyle = .decimal
    formatter.minimumFractionDigits = smallest
    formatter.maximumFractionDigits = largest
    return formatter.string(from: value as NSDecimalNumber) ?? "\(value)"
}

private func size(_ value: Decimal) -> Decimal { value < 0 ? -value : value }

/// 1234567.5 becomes ₹12,34,567.50.
func money(_ value: Decimal) -> String {
    let amount = rounded(size(value), 2)
    return (value < 0 ? "−₹" : "₹") + digits(amount, amount == rounded(amount, 0) ? 0 : 2, 2)
}

/// For averages, where paise do not matter.
func wholeMoney(_ value: Decimal) -> String { money(rounded(value, 0)) }

/// 1250000 becomes ₹12.5L, as on the website.
func shortMoney(_ value: Decimal) -> String {
    let amount = size(value)
    let (unit, name): (Decimal, String) = amount >= 10_000_000 ? (10_000_000, "Cr") : amount >= 100_000 ? (100_000, "L") : amount >= 1000 ? (1000, "k") : (1, "")
    return (value < 0 ? "−₹" : "₹") + digits(rounded(amount / unit, 1), 0, 1) + name
}

/// The first round number at or above the value, for the top of a chart.
func chartTop(_ value: Decimal) -> Decimal {
    guard value > 0 else { return 1 }
    var power: Decimal = 1
    while power * 10 <= value { power *= 10 }
    while power > value { power /= 10 }
    return [1, 2, 4, 6, 8, 10].map { power * $0 }.first { $0 >= value }!
}

func percent(_ part: Decimal, of whole: Decimal) -> String {
    guard whole > 0 else { return "0%" }
    let share = part * 100 / whole
    return share > 0 && share < 1 ? "<1%" : digits(rounded(share, 0), 0, 0) + "%"
}

func human(_ value: String) -> String {
    value == "UPI" ? value : value.split(separator: "_").map { $0.prefix(1).uppercased() + $0.dropFirst().lowercased() }.joined(separator: " ")
}

private func formatter(_ pattern: String) -> DateFormatter {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "en_US_POSIX")
    formatter.calendar = istCalendar
    formatter.timeZone = ist
    formatter.dateFormat = pattern
    return formatter
}

func dateLabel(_ date: Date, time: Bool = false) -> String { formatter(time ? "d MMM yyyy, h:mm a" : "d MMM yyyy").string(from: date) }

/// Moves a payment to another day and keeps its time.
func onDay(_ old: Date, _ day: Date) -> Date {
    if istCalendar.isDate(old, inSameDayAs: day) { return old }
    return istCalendar.startOfDay(for: day).addingTimeInterval(old.timeIntervalSince(istCalendar.startOfDay(for: old)))
}

/// A calendar month, written as 2026-12.
struct Month: Hashable, Comparable {
    let text: String
    init(_ text: String) { self.text = text }
    init(of date: Date = .now) {
        let parts = istCalendar.dateComponents([.year, .month], from: date)
        text = String(format: "%04d-%02d", parts.year!, parts.month!)
    }
    private var start: Date { formatter("yyyy-MM").date(from: text) ?? .now }
    var label: String { formatter("MMMM yyyy").string(from: start) }
    var short: String { formatter("MMM").string(from: start) }
    var year: String { String(text.prefix(4)) }
    func moved(by months: Int) -> Month { Month(of: istCalendar.date(byAdding: .month, value: months, to: start)!) }
    static func < (a: Month, b: Month) -> Bool { a.text < b.text }
}

/// Returns nil unless it is a positive amount.
func parseAmount(_ text: String) -> Decimal? {
    let text = text.trimmingCharacters(in: .whitespaces)
    guard text.range(of: #"^[0-9]{1,13}(\.[0-9]{1,2})?$"#, options: .regularExpression) != nil,
          let value = Decimal(string: text, locale: Locale(identifier: "en_US_POSIX")), value > 0 else { return nil }
    return value
}

func sha256(_ value: String) -> String { SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined() }
