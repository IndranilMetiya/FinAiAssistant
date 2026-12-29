import Charts
import SwiftUI

enum Part: String, CaseIterable {
    case all = "Everything", debits = "Debits", credits = "Credits", investments = "Investments"
    func shows(_ part: Part) -> Bool { self == .all || self == part }
}

private struct Series { let name: String; let color: Color; let part: Part; let value: (MonthTotal) -> Decimal }
private let allSeries = [
    Series(name: "Credits", color: Color(0x86C9B8), part: .credits) { $0.recordedCredits },
    Series(name: "Expenses", color: .brand, part: .debits) { $0.totalExpenses },
    Series(name: "Investments", color: Color(0xE1A64A), part: .investments) { $0.investments ?? 0 },
]
// Same order as the website. Everything after the seventh category shares one neutral slice.
private let sliceColors: [Color] = [0x007B64, 0x67BFA8, 0xE1A64A, 0x627EE7, 0xA68BB5, 0x6C8192, 0xB4C5BB].map { Color($0) }

private func share(_ part: Decimal, _ whole: Decimal) -> Double { whole <= 0 ? 0 : min(max(NSDecimalNumber(decimal: part / whole).doubleValue, 0), 1) }

/// Tapping a month in the bar chart shows that month in the pie chart. A nil period means all time.
struct ChartsSection: View {
    @Environment(AppModel.self) private var model
    let trend: [MonthTotal]
    let categories: [CategoryTotal]
    let period: String?
    let part: Part
    @State private var selected: String?
    @State private var other: [CategoryTotal]?
    @State private var failed = false

    init(trend: [MonthTotal], categories: [CategoryTotal], period: String?, part: Part) {
        (self.trend, self.categories, self.period, self.part) = (trend, categories, period, part)
        _selected = State(initialValue: period)
    }

    private struct Wanted: Equatable { let month: String?; let categories: [CategoryTotal] }

    var body: some View {
        Panel {
            Heading("Monthly activity", part.shows(.debits) ? "Tap a month to see its spending below" : "Tap a month to see its amounts")
            Bars(trend: trend, part: part, selected: $selected)
        }
        // Totals change after a refresh, so another month's categories are read again.
        .task(id: Wanted(month: selected, categories: categories)) {
            other = nil
            failed = false
            guard let month = selected, month != period else { return }
            let found = await model.categories(month)
            if Task.isCancelled { return }
            other = found
            failed = found == nil
        }
        if part.shows(.debits) {
            Panel {
                HStack {
                    Heading("Spending breakdown", selected.map { Month($0).label } ?? "All time")
                    Spacer()
                    if selected != period { Button(period == nil ? "All time" : "Back") { selected = period }.fontWeight(.semibold) }
                }
                if selected == period { Donut(rows: categories) }
                else if let other { Donut(rows: other) }
                else if failed { Text("Could not load this month. Pull down to try again.").foregroundStyle(Color.danger) }
                else { Loading() }
            }
        }
    }
}

private struct Bars: View {
    let trend: [MonthTotal]
    let part: Part
    @Binding var selected: String?
    private let plot: CGFloat = 170

    var body: some View {
        let series = allSeries.filter { part.shows($0.part) }
        let highest = trend.flatMap { row in series.map { $0.value(row) } }.max() ?? 0
        if highest <= 0 {
            EmptyNote(icon: "chart.bar", title: "Nothing to show yet", text: "Reviewed transactions will appear here.")
        } else {
            let top = chartTop(highest)
            let years = Set(trend.map { $0.month.prefix(4) }).count > 1
            HStack(alignment: .top, spacing: 4) {
                VStack(alignment: .leading) {
                    Text(shortMoney(top)); Spacer(); Text(shortMoney(top / 2)); Spacer(); Text("₹0")
                }
                .font(.system(size: 10)).foregroundStyle(Color.muted).frame(width: 40, height: plot, alignment: .leading).accessibilityHidden(true)
                ScrollView(.horizontal) {
                    HStack(spacing: 0) {
                        ForEach(trend, id: \.month) { row in
                            column(row, series, top, years).containerRelativeFrame(.horizontal) { width, _ in max(width / CGFloat(trend.count), 48) }
                        }
                    }
                }
                .scrollIndicators(.hidden).defaultScrollAnchor(.trailing).scrollBounceBehavior(.basedOnSize, axes: .horizontal)
                .background(alignment: .top) {
                    VStack { rule; Spacer(); rule; Spacer(); rule }.padding(.vertical, 6).frame(height: plot)
                }
            }
            .padding(.top, 6)
            legend(series)
        }
    }

    private var rule: some View {
        Path { $0.move(to: .zero); $0.addLine(to: CGPoint(x: 2000, y: 0)) }.stroke(Color.line, style: StrokeStyle(lineWidth: 1, dash: [3, 3])).frame(height: 1).clipped()
    }

    private func column(_ row: MonthTotal, _ series: [Series], _ top: Decimal, _ years: Bool) -> some View {
        let chosen = selected == row.month
        return Button { selected = row.month } label: {
            VStack(spacing: 2) {
                HStack(alignment: .bottom, spacing: 2) {
                    ForEach(series, id: \.name) { item in
                        let amount = item.value(row)
                        UnevenRoundedRectangle(topLeadingRadius: 4, topTrailingRadius: 4).fill(item.color)
                            .frame(width: series.count == 1 ? 22 : 10, height: amount > 0 ? max((plot - 12) * share(amount, top), 2) : 0)
                    }
                }
                .frame(height: plot - 12, alignment: .bottom).padding(.vertical, 6).opacity(selected == nil || chosen ? 1 : 0.4)
                Text(Month(row.month).short + (years ? " " + row.month.prefix(4).suffix(2) : "")).font(.system(size: 11, weight: chosen ? .bold : .regular))
                    .foregroundStyle(chosen ? Color.brand : .muted).lineLimit(1)
            }
            .frame(maxWidth: .infinity).contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Month(row.month).label + ": " + series.map { "\($0.name) \(money($0.value(row)))" }.joined(separator: ", "))
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }

    /// Also shows the exact amounts of the chosen month.
    private func legend(_ series: [Series]) -> some View {
        let shown = trend.first { $0.month == selected }
        return HStack(alignment: .top) {
            ForEach(series, id: \.name) { item in
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Circle().fill(item.color).frame(width: 8, height: 8)
                    VStack(alignment: .leading) {
                        Text(item.name).font(.caption).foregroundStyle(Color.muted)
                        if let shown { Text(money(item.value(shown))).font(.footnote.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.7) }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }
}

private struct Donut: View {
    private struct Slice: Identifiable { let id: Int; let name: String; let amount: Decimal; let color: Color }
    let rows: [CategoryTotal]
    @State private var chosen: Int?
    @State private var angle: Double?

    init(rows: [CategoryTotal]) { self.rows = rows.filter { $0.amount > 0 } }

    private var slices: [Slice] {
        let named = rows.count <= sliceColors.count ? rows : Array(rows.prefix(sliceColors.count - 1))
        let rest = rows.dropFirst(named.count)
        return named.enumerated().map { Slice(id: $0, name: human($1.category), amount: $1.amount, color: sliceColors[$0]) }
            + (rest.isEmpty ? [] : [Slice(id: named.count, name: "\(rest.count) smaller ones", amount: rest.map(\.amount).reduce(0, +), color: Color(0xDDE3DF))])
    }

    var body: some View {
        if rows.isEmpty {
            EmptyNote(icon: "wallet.bifold", title: "No expenses in this period", text: "Only approved transactions are counted. Check whether some are still waiting for review.")
        } else {
            let slices = slices
            let total = rows.map(\.amount).reduce(0, +)
            let focus = chosen.flatMap { index in slices.first { $0.id == index } }
            Chart(slices) { slice in
                SectorMark(angle: .value(slice.name, slice.amount), innerRadius: .ratio(0.68), outerRadius: .inset(chosen == slice.id ? 0 : 5), angularInset: slices.count > 1 ? 1 : 0)
                    .foregroundStyle(slice.color).opacity(chosen == nil || chosen == slice.id ? 1 : 0.35)
            }
            .chartLegend(.hidden).chartAngleSelection(value: $angle)
            .onChange(of: angle) {
                guard let angle else { return }
                var end = 0.0
                chosen = slices.first { end += NSDecimalNumber(decimal: $0.amount).doubleValue; return angle <= end }?.id
            }
            .frame(width: 210, height: 210)
            .overlay {
                VStack(spacing: 1) {
                    Text(focus?.name ?? "Total spend").font(.caption).foregroundStyle(Color.muted).lineLimit(2).multilineTextAlignment(.center)
                    Text(shortMoney(focus?.amount ?? total)).font(.title2.bold()).tracking(-0.6)
                    if let focus { Text(percent(focus.amount, of: total)).font(.caption).foregroundStyle(Color.muted) }
                }
                .frame(width: 116, height: 116).contentShape(.circle).onTapGesture { chosen = nil }
            }
            .frame(maxWidth: .infinity).padding(.vertical, 6).accessibilityHidden(true)
            VStack(spacing: 0) {
                ForEach(Array(rows.enumerated()), id: \.element.category) { index, row in
                    let slice = slices[min(index, slices.count - 1)]
                    Button { chosen = chosen == slice.id ? nil : slice.id } label: {
                        HStack(spacing: 10) {
                            Circle().fill(slice.color).frame(width: 10, height: 10)
                            Text(human(row.category)).lineLimit(1)
                            Spacer()
                            Text(money(row.amount)).fontWeight(.semibold)
                            Text(percent(row.amount, of: total)).font(.caption).foregroundStyle(Color.muted).frame(width: 38, alignment: .trailing)
                        }
                        .font(.subheadline).padding(.horizontal, 6).padding(.vertical, 9)
                        .background(chosen == slice.id ? Color.paleGreen : .clear, in: .rect(cornerRadius: 8)).contentShape(.rect)
                    }
                    .buttonStyle(.plain).accessibilityElement(children: .combine)
                }
            }
        }
    }
}
