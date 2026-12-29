import SwiftUI
import UniformTypeIdentifiers

private enum Tab: String, CaseIterable {
    case overview = "Overview", allTime = "All time", activity = "Activity", review = "Review", settings = "Settings"
    var icon: String {
        switch self {
        case .overview: "square.grid.2x2"
        case .allTime: "chart.bar"
        case .activity: "list.bullet"
        case .review: "tray"
        case .settings: "gearshape"
        }
    }
}

struct MainView: View {
    @Environment(AppModel.self) private var model
    @State private var tab = Tab.overview
    @State private var part = Part.all

    var body: some View {
        TabView(selection: $tab) {
            ForEach(Tab.allCases, id: \.self) { item in
                page(item).safeAreaInset(edge: .top, spacing: 0) { header }
                    .tabItem { Label(item.rawValue, systemImage: item.icon) }
                    .badge(item == .review ? model.book.waiting.count : 0).tag(item)
            }
        }
        .overlay(alignment: .bottom) { toast }
    }

    private var header: some View {
        HStack {
            Logo()
            Spacer()
            Label("On this iPhone", systemImage: "lock").font(.caption.weight(.medium)).foregroundStyle(Color.muted)
        }
        .padding(.horizontal, 16).frame(height: 56).background(.white).overlay(alignment: .bottom) { Color.line.frame(height: 1) }
    }

    @ViewBuilder private func page(_ item: Tab) -> some View {
        switch item {
        case .overview: OverviewPage(part: $part, openReview: { tab = .review }, openAll: { tab = .activity }, openSettings: { tab = .settings })
        case .allTime: AllTimePage(part: $part)
        case .activity: ActivityPage()
        case .review: ReviewPage()
        case .settings: SettingsPage(openReview: { tab = .review })
        }
    }

    @ViewBuilder private var toast: some View {
        if let message = model.message {
            Text(message).font(.subheadline).foregroundStyle(.white).padding(14).frame(maxWidth: .infinity, alignment: .leading)
                .background(Color(0x26352F), in: .rect(cornerRadius: 12)).padding(.horizontal, 16).padding(.bottom, 70)
                .onTapGesture { model.message = nil }
                .task(id: message) {
                    AccessibilityNotification.Announcement(message).post()
                    try? await Task.sleep(for: .seconds(4))
                    if !Task.isCancelled { model.message = nil }
                }
        }
    }
}

private struct Page<Content: View>: View {
    @Environment(AppModel.self) private var model
    @ViewBuilder var content: Content
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if let problem = model.problem { Notice(title: problem, action: "Try again", icon: "arrow.clockwise") { model.load() } }
                content
            }
            .padding(16).frame(maxWidth: 700).frame(maxWidth: .infinity)
        }
        .background(Color.page).scrollDismissesKeyboard(.interactively)
    }
}

private struct PartPicker: View {
    @Binding var part: Part
    var body: some View {
        ScrollView(.horizontal) { HStack(spacing: 8) { ForEach(Part.allCases, id: \.self) { item in Chip(label: item.rawValue, selected: part == item) { part = item } } }.padding(1) }
            .scrollIndicators(.hidden)
    }
}

private struct MonthPicker: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        HStack(spacing: 0) {
            step(-1, "chevron.left", "Previous month")
            Text(model.month.short + " " + model.month.year).fontWeight(.semibold).lineLimit(1).frame(maxWidth: .infinity).accessibilityLabel(model.month.label)
            step(1, "chevron.right", "Next month").disabled(model.month >= Month())
        }
        .frame(height: 46).background(.white, in: .rect(cornerRadius: 11)).overlay(RoundedRectangle(cornerRadius: 11).stroke(Color(0xDCE5DF)))
    }
    private func step(_ by: Int, _ icon: String, _ label: String) -> some View {
        Button { model.show(model.month.moved(by: by)) } label: { Image(systemName: icon).fontWeight(.semibold).frame(width: 44, height: 44) }.accessibilityLabel(label)
    }
}

private struct OverviewPage: View {
    @Environment(AppModel.self) private var model
    @Binding var part: Part
    let openReview, openAll, openSettings: () -> Void

    var body: some View {
        Page {
            PageTitle(over: "Your finances", title: "Overview", detail: "Here’s your financial snapshot for \(model.month.label).")
            if model.book.payments.isEmpty {
                Panel {
                    EmptyNote(icon: "message", title: "Start with your bank", text: "Add bank messages or a PDF statement. Everything stays on this iPhone.")
                    Button("Add payments", action: openSettings).buttonStyle(Filled(wide: true))
                }
            } else {
                MonthPicker()
                PartPicker(part: $part)
                content
            }
        }
    }

    @ViewBuilder private var content: some View {
        let rows = model.book.approved(in: model.month), waiting = model.book.waiting.count
        let sum = Totals(rows)
        Cards(cards: [
            part.shows(.credits) ? Metric(label: "Credits", value: money(sum.credits), detail: "Excludes refunds and card bills", icon: "arrow.down.left", tone: .good) : nil,
            part.shows(.debits) ? Metric(label: "Expenses", value: money(sum.expenses), detail: sum.refunds > 0 ? "After \(money(sum.refunds)) in refunds" : "Excludes transfers, investments and card bills", icon: "arrow.up.right") : nil,
            part.shows(.investments) ? Metric(label: "Invested", value: money(sum.investments), detail: "Confirmed bank debits", icon: "wallet.bifold") : nil,
            part == .all ? Metric(label: "Net cash flow", value: money(sum.netCashFlow), detail: "Credits less debits", icon: "waveform.path.ecg", tone: sum.netCashFlow < 0 ? .bad : .normal)
                : Metric(label: "Awaiting review", value: "\(waiting)", detail: "Not included in totals", icon: "tray"),
        ].compactMap { $0 })
        if waiting > 0 {
            Notice(title: "\(waiting) \(waiting == 1 ? "transaction" : "transactions") waiting for review", detail: "Not counted in your dashboard yet.", action: "Review", icon: "tray", run: openReview)
        }
        ChartsSection(trend: Totals.trend(model.book.approved, from: model.month.moved(by: -5), to: model.month), categories: sum.categories, period: model.month.text, part: part).id(model.month)
        if part != .investments {
            Panel {
                Heading("Transfers and card bills", "Shown separately from expenses")
                if part.shows(.credits) { amount("Transfers in", sum.transfersIn) }
                if part.shows(.debits) { amount("Transfers out", sum.transfersOut); amount("Card bills paid", sum.cardBills) }
            }
        }
        let recent = Array(rows.filter { part == .all || part == kind($0) }.prefix(5))
        if !recent.isEmpty {
            Panel {
                HStack { Heading("Recent transactions"); Spacer(); Button("See all", action: openAll).fontWeight(.semibold) }
                Payments(rows: recent)
            }
        }
        Text("Based on confirmed INR transactions only, not your complete bank balance.").font(.footnote).foregroundStyle(Color.muted)
    }

    private func amount(_ label: String, _ value: Decimal) -> some View {
        HStack { Text(label).foregroundStyle(Color.muted); Spacer(); Text(money(value)).fontWeight(.semibold) }.font(.subheadline)
    }
    private func kind(_ row: Payment) -> Part { row.category.hasPrefix("INVESTMENT_") ? .investments : row.credit ? .credits : .debits }
}

private struct AllTimePage: View {
    @Environment(AppModel.self) private var model
    @Binding var part: Part

    var body: some View {
        Page {
            PageTitle(over: "Your finances", title: "All time", detail: "Every confirmed transaction so far.")
            let rows = model.book.approved
            if let first = rows.map(\.date).min(), let last = rows.map(\.date).max() { content(rows, Month(of: first), Month(of: last)) }
            else { Panel { EmptyNote(icon: "tray", title: "No confirmed transactions", text: "Approve transactions to build your history.") } }
        }
    }

    @ViewBuilder private func content(_ rows: [Payment], _ first: Month, _ last: Month) -> some View {
        let sum = Totals(rows), trend = Totals.trend(rows, from: first, to: last)
        let active = trend.filter { $0.expenses > 0 }
        let average = active.isEmpty ? 0 : active.map(\.expenses).reduce(0, +) / Decimal(active.count)
        PartPicker(part: $part)
        Cards(cards: [
            part.shows(.credits) ? Metric(label: "Credits", value: money(sum.credits), detail: "Excludes refunds and card bills", icon: "arrow.down.left", tone: .good) : nil,
            part.shows(.debits) ? Metric(label: "Expenses", value: money(sum.expenses), detail: "After refunds", icon: "arrow.up.right") : nil,
            part.shows(.investments) ? Metric(label: "Invested", value: money(sum.investments), detail: "Confirmed bank debits", icon: "wallet.bifold") : nil,
            part.shows(.debits) ? Metric(label: "Monthly average", value: wholeMoney(average),
                detail: active.max { $0.expenses < $1.expenses }.map { "Highest: \(money($0.expenses)) in \(Month($0.month).label)" } ?? "No spending yet", icon: "calendar") : nil,
        ].compactMap { $0 })
        ChartsSection(trend: trend, categories: sum.categories, period: nil, part: part)
        if part.shows(.debits), !sum.merchants.isEmpty {
            Panel {
                Heading("Where you spend the most", "Top merchants after refunds")
                ForEach(sum.merchants, id: \.merchant) { row in
                    if row != sum.merchants.first { Divider() }
                    HStack(spacing: 12) {
                        Avatar(name: row.merchant)
                        VStack(alignment: .leading) {
                            Text(row.merchant).fontWeight(.semibold).lineLimit(1)
                            Text("\(row.count) \(row.count == 1 ? "transaction" : "transactions")").font(.footnote).foregroundStyle(Color.muted)
                        }
                        Spacer()
                        Text(money(row.amount)).fontWeight(.bold)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
        Text("\(rows.count) confirmed \(rows.count == 1 ? "transaction" : "transactions"), \(first.label) to \(last.label)").font(.footnote).foregroundStyle(Color.muted)
    }
}

private struct ActivityPage: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var show = "All"
    @State private var adding = false

    var body: some View {
        Page {
            HStack(alignment: .top) {
                PageTitle(over: "Activity", title: "Transactions", detail: "Tap one to edit it, delete it or move it back to Review.")
                Spacer(minLength: 0)
                Button { adding = true } label: { Label("Add", systemImage: "plus") }.buttonStyle(Filled()).accessibilityLabel("Add a payment by hand")
            }
            MonthPicker()
            HStack { Image(systemName: "magnifyingglass").foregroundStyle(Color.muted); TextField("Search store or category", text: $search).autocorrectionDisabled() }.field()
            HStack(spacing: 8) { ForEach(["All", "Debits", "Credits"], id: \.self) { item in Chip(label: item, selected: show == item) { show = item } } }
            let all = model.book.approved(in: model.month)
            let words = search.trimmingCharacters(in: .whitespaces)
            let rows = all.filter { row in
                (show == "All" || row.credit == (show == "Credits")) && (words.isEmpty || row.merchant.localizedCaseInsensitiveContains(words) || human(row.category).localizedCaseInsensitiveContains(words))
            }
            Panel {
                if rows.isEmpty { EmptyNote(icon: "list.bullet", title: all.isEmpty ? "No transactions yet" : "Nothing matches", text: all.isEmpty ? "Approved transactions of this month appear here." : "Change your search or filter.") }
                else { Payments(rows: rows) }
            }
        }
        .sheet(isPresented: $adding) { EditForm(row: nil) { model.addByHand($0) } }
    }
}

private struct Payments: View {
    let rows: [Payment]
    @State private var opened: Payment?
    var body: some View {
        LazyVStack(spacing: 0) {
            ForEach(rows) { row in
                if row.id != rows.first?.id { Divider() }
                Button { opened = row } label: { PaymentText(row: row).padding(.vertical, 10).contentShape(.rect) }.buttonStyle(.plain)
            }
        }
        .sheet(item: $opened) { ConfirmedActions(row: $0) }
    }
}

private struct ConfirmedActions: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let row: Payment
    @State private var editing = false
    @State private var deleting = false

    var body: some View {
        if editing {
            EditForm(row: row) { model.editApproved(row, $0) }
        } else {
            VStack(alignment: .leading, spacing: 12) {
                PaymentText(row: row)
                Text([human(row.method), row.source, row.automatic ? "Approved automatically" : "", row.details].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.footnote).foregroundStyle(Color.muted)
                Button("Edit") { editing = true }.buttonStyle(Filled(wide: true))
                if row.fromBank { Button("Move back to Review") { if model.returnToReview(row) { dismiss() } }.buttonStyle(Outlined(wide: true)) }
                Button("Delete", role: .destructive) { deleting = true }.frame(maxWidth: .infinity, minHeight: 44)
                    .confirmationDialog("Delete this transaction? It will not be counted any more.", isPresented: $deleting, titleVisibility: .visible) {
                        Button("Delete", role: .destructive) { if model.delete(row) { dismiss() } }
                    }
                Spacer(minLength: 0)
            }
            .padding(20).padding(.top, 12).presentationDetents([.medium]).presentationDragIndicator(.visible).presentationBackground(.white)
        }
    }
}

private struct ReviewPage: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        let rows = model.book.waiting
        Page {
            PageTitle(over: "Transaction imports", title: "Review", detail: "Give a store a category once. After that, FinPilot can approve its payments for you.")
            if rows.isEmpty { Panel { EmptyNote(icon: "checkmark.circle", title: "You're all caught up", text: "New payments appear here.") } }
            LazyVStack(spacing: 12) { ForEach(rows) { ReviewCard(row: $0) } }
        }
    }
}

private struct ReviewCard: View {
    @Environment(AppModel.self) private var model
    let row: Payment
    @State private var editing = false
    @State private var rejecting = false

    var body: some View {
        Panel {
            PaymentText(row: row)
            Text([human(row.method), row.details].filter { !$0.isEmpty }.joined(separator: " · ")).font(.footnote).foregroundStyle(Color.muted)
            if let match = model.book.duplicate(of: row) {
                VStack(alignment: .leading, spacing: 3) {
                    Label("You may already have this payment", systemImage: "doc.on.doc").font(.subheadline.weight(.semibold))
                    Text("\(match.merchant) · \(money(match.amount)) · \(dateLabel(match.date)) · \(match.source)").font(.footnote)
                }
                .padding(12).frame(maxWidth: .infinity, alignment: .leading).background(Color(0xFFF8EA), in: .rect(cornerRadius: 10))
                HStack { Button("Same payment") { model.same(row) }; Button("Different payment") { model.different(row) } }.buttonStyle(Outlined(wide: true))
            } else {
                HStack(spacing: 8) {
                    Button("Approve") { model.approve(row) }.buttonStyle(Filled(wide: true))
                    Button("Edit") { editing = true }.buttonStyle(Outlined())
                    Button("Reject", role: .destructive) { rejecting = true }.font(.subheadline.weight(.semibold)).frame(minHeight: 44).padding(.horizontal, 6)
                        .confirmationDialog("Reject this? It will not be counted.", isPresented: $rejecting, titleVisibility: .visible) {
                            Button("Reject", role: .destructive) { model.reject(row) }
                        }
                }
            }
        }
        .sheet(isPresented: $editing) { EditForm(row: row) { model.editWaiting(row, $0) } }
    }
}

/// Edits a payment, or adds one by hand when there is no row.
private struct EditForm: View {
    @Environment(\.dismiss) private var dismiss
    let row: Payment?
    /// Returns true when it was saved.
    let save: (PaymentEdit) -> Bool
    @State private var merchant: String
    @State private var amount: String
    @State private var category: String
    @State private var method: String
    @State private var credit: Bool
    @State private var day: Date

    init(row: Payment?, save: @escaping (PaymentEdit) -> Bool) {
        (self.row, self.save) = (row, save)
        _merchant = State(initialValue: row?.merchant ?? "")
        _amount = State(initialValue: row.map { "\($0.amount)" } ?? "")
        _category = State(initialValue: row?.category ?? Book.none)
        _method = State(initialValue: row?.method ?? "CASH")
        _credit = State(initialValue: row?.credit ?? false)
        _day = State(initialValue: row?.date ?? .now)
    }

    var body: some View {
        let value = parseAmount(amount)
        let name = merchant.trimmingCharacters(in: .whitespaces)
        NavigationStack {
            Form {
                Section { TextField("Store or person", text: $merchant).autocorrectionDisabled() } header: { Text("Store or person") } footer: { if name.isEmpty, row != nil { Text("Enter a name").foregroundStyle(Color.danger) } }
                Section { TextField("Amount", text: $amount).keyboardType(.decimalPad) } header: { Text("Amount in ₹") } footer: { if value == nil, !amount.isEmpty || row != nil { Text("Enter an amount such as 250 or 250.50").foregroundStyle(Color.danger) } }
                Section {
                    Picker("Category", selection: $category) { ForEach(categories, id: \.self) { Text(human($0)) } }
                    Picker("Payment method", selection: $method) { ForEach(paymentMethods, id: \.self) { Text(human($0)) } }
                    Picker("Direction", selection: $credit) { Text("Money out").tag(false); Text("Money in").tag(true) }.pickerStyle(.segmented)
                    DatePicker("Date", selection: $day, in: ...max(Date.now, row?.date ?? .now), displayedComponents: .date).environment(\.calendar, istCalendar).environment(\.timeZone, ist)
                }
            }
            .navigationTitle(row == nil ? "Add payment" : "Edit payment").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        guard let value else { return }
                        if save(PaymentEdit(merchant: String(name.prefix(255)), amount: value, category: category, date: row.map { onDay($0.date, day) } ?? day, credit: credit, method: method)) { dismiss() }
                    }
                    .disabled(value == nil || name.isEmpty)
                }
            }
        }
        .presentationDetents([.large])
    }
}

private struct SettingsPage: View {
    let openReview: () -> Void
    var body: some View {
        Page {
            PageTitle(over: "On this iPhone", title: "Settings", detail: "Bank messages, statements, automatic approval and your backup.")
            MessagesPanel()
            StatementPanel(openReview: openReview)
            KnownStores()
            BackupPanel()
            Text("FinPilot has no account and does not use the internet. Messages and statements are read on this iPhone, and their text is not kept.").font(.footnote).foregroundStyle(Color.muted)
        }
    }
}

/// iOS 27 moved automations into the shortcut editor.
private var shortcutSteps: [String] {
    if #available(iOS 27, *) {
        [
            "In Shortcuts, open Automation and tap +. If you are asked to describe a shortcut, tap Edit.",
            "Tap Automation above the list and choose Message.",
            "Tap Sender and change it to Message. Then tap Text and enter Rs.",
            "Search for “Add bank message” and add it. It has the FinPilot icon.",
            "Tap Message in that action, then Select Variable, and choose the Message bubble under the first card.",
            "Go back. The automation is on. Repeat with INR if your bank writes amounts that way.",
        ]
    } else {
        [
            "In Shortcuts, open Automation, tap + and choose Message.",
            "In Message Contains, enter Rs. Choose Run Immediately, then Next.",
            "Choose New Blank Automation, search for FinPilot Local and add “Add bank message”.",
            "Tap Message in the action and choose Shortcut Input. Then tap Done.",
            "Repeat with INR if your bank writes amounts that way.",
        ]
    }
}

private struct MessagesPanel: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @State private var text = ""
    @State private var outcome: (text: String, added: Bool)?
    @State private var steps = false
    @FocusState private var typing: Bool

    var body: some View {
        Panel {
            HStack(spacing: 12) { IconTile(icon: "message", background: .paleGreen, tint: .brand, size: 40); Heading("Bank SMS", "Copy a bank message and paste it here") }
            TextField("Paste a bank message", text: $text, axis: .vertical).lineLimit(2...6).focused($typing).padding(.vertical, 10).field()
            HStack(spacing: 8) {
                if text.isEmpty { PasteButton(payloadType: String.self) { if let first = $0.first { Task { @MainActor in text = first } } }.buttonBorderShape(.roundedRectangle(radius: 11)) }
                else {
                    Button("Add message") {
                        // Its arrival time is unknown, so only the date in the text counts. Pasting it again adds nothing.
                        let result = model.add(text.trimmingCharacters(in: .whitespacesAndNewlines), sender: nil, received: nil)
                        outcome = result
                        AccessibilityNotification.Announcement(result.text).post()
                        if result.added { text = ""; typing = false }
                    }
                    .buttonStyle(Filled())
                    Button("Clear") { text = ""; outcome = nil }.buttonStyle(Outlined())
                }
            }
            if let outcome { Text(outcome.text).font(.subheadline.weight(.medium)).foregroundStyle(outcome.added ? Color.good : .danger) }
            DisclosureGroup("Add them automatically", isExpanded: $steps) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Apple does not let apps read messages, but the Shortcuts app can pass them on. Set it up once:")
                    ForEach(Array(shortcutSteps.enumerated()), id: \.offset) { Text("\($0 + 1). \($1)") }
                    Text("OTPs and messages that are not about a payment are ignored.").foregroundStyle(Color.muted)
                    Button("Open Shortcuts") { openURL(URL(string: "shortcuts://")!) }.buttonStyle(Outlined())
                }
                .font(.footnote).frame(maxWidth: .infinity, alignment: .leading).padding(.top, 8)
            }
            .font(.subheadline.weight(.semibold))
        }
    }
}

private struct StatementPanel: View {
    @Environment(AppModel.self) private var model
    let openReview: () -> Void
    @State private var choosing = false
    @State private var file: (name: String, data: Data)?
    @State private var password = ""
    @State private var reading = false
    @State private var problem: String?
    @State private var result: (statement: Statement, added: Book.Imported)?
    @FocusState private var typing: Bool

    var body: some View {
        Panel {
            HStack(spacing: 12) { IconTile(icon: "doc.text", background: .paleGreen, tint: .brand, size: 40); Heading("PDF statement", "For payments your bank sends no message about") }
            Text("Choose the PDF statement of a bank account or credit card. Payments you already have are not added again. The file and its password are not kept.").font(.footnote)
            Button(file?.name ?? "Choose PDF") { choosing = true }.buttonStyle(Outlined(wide: true)).lineLimit(1).truncationMode(.middle).disabled(reading)
                .fileImporter(isPresented: $choosing, allowedContentTypes: [.pdf]) { choose($0) }
            if file != nil {
                SecureField("Password, if it has one", text: $password).focused($typing).submitLabel(.go).onSubmit(read).field().disabled(reading)
                Button(reading ? "Reading statement…" : "Read statement", action: read).buttonStyle(Filled(wide: true)).disabled(reading)
            }
            if let problem { Text(problem).font(.subheadline.weight(.medium)).foregroundStyle(Color.danger) }
            if let result { outcome(result.statement, result.added) }
        }
    }

    @ViewBuilder private func outcome(_ statement: Statement, _ added: Book.Imported) -> some View {
        let waiting = added.review + added.possibleDuplicates
        VStack(alignment: .leading, spacing: 6) {
            Text([statement.bank ?? "Statement", statement.card ? "card" : "account", statement.last4.map { "ending \($0)" }].compactMap { $0 }.joined(separator: " ")).fontWeight(.semibold)
            Text("\(dateLabel(statement.from)) to \(dateLabel(statement.to))").foregroundStyle(Color.muted)
            count("New, to review", added.review)
            count("Approved, known stores", added.approved)
            count("Possible duplicates", added.possibleDuplicates)
            count("Already recorded", added.known)
            if !statement.verified { Text("These payments do not add up to the printed totals. Compare the amounts with your statement before approving.").foregroundStyle(Color.danger) }
        }
        .font(.subheadline)
        if !statement.unread.isEmpty {
            DisclosureGroup("\(statement.unread.count) \(statement.unread.count == 1 ? "row was" : "rows were") not added") {
                VStack(alignment: .leading, spacing: 6) {
                    Text("The running balance did not confirm these. Check them in your statement, and the payment just before each one too. Add what is missing by hand in Activity.")
                    ForEach(Array(statement.unread.enumerated()), id: \.offset) { Text("\(dateLabel($1.day)): \($1.text)").foregroundStyle(Color.muted) }
                }
                .font(.footnote).frame(maxWidth: .infinity, alignment: .leading).padding(.top, 8)
            }
            .font(.subheadline.weight(.semibold)).tint(.danger)
        }
        if waiting > 0 { Button("Review \(waiting) \(waiting == 1 ? "payment" : "payments")", action: openReview).buttonStyle(Outlined(wide: true)) }
    }

    private func count(_ label: String, _ value: Int) -> some View { HStack { Text(label); Spacer(); Text("\(value)").fontWeight(.semibold) }.accessibilityElement(children: .combine) }

    private func choose(_ chosen: Result<URL, Error>) {
        guard case .success(let url) = chosen else { return }
        (file, problem, result, password) = (nil, nil, nil, "")
        let opened = url.startAccessingSecurityScopedResource()
        defer { if opened { url.stopAccessingSecurityScopedResource() } }
        if let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size > StatementReader.maxBytes { problem = "The statement must be smaller than 5 MB."; return }
        guard let data = try? Data(contentsOf: url) else { problem = "Could not open the file. Choose it again."; return }
        file = (url.lastPathComponent, data)
    }

    private func read() {
        guard let file, !reading else { return }
        let password = password
        (reading, problem, result, typing) = (true, nil, nil, false)
        Task {
            defer { reading = false }
            do {
                let statement = try await Task.detached(priority: .userInitiated) { try StatementReader.read(file.data, password: password) }.value
                result = (statement, try model.add(statement))
                (self.file, self.password) = (nil, "")
                AccessibilityNotification.Announcement("Statement read.").post()
            } catch {
                let text = (error as? StatementProblem)?.rawValue ?? (error as? Problem)?.message ?? "Something went wrong. Please try again."
                problem = text
                AccessibilityNotification.Announcement(text).post()
                if [.passwordRequired, .passwordWrong].contains(error as? StatementProblem) { typing = true }
            }
        }
    }
}

private struct KnownStores: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        Panel {
            HStack(spacing: 12) { IconTile(icon: "checkmark.circle", background: .paleGreen, tint: .brand, size: 40); Heading("Known stores", "Skip Review for stores you gave a category") }
            Toggle("Approve automatically", isOn: Binding { model.book.approveKnownStores } set: { model.setKnownStores($0) }).font(.subheadline)
            if model.book.approveKnownStores {
                HStack {
                    Text("Up to").font(.subheadline)
                    Spacer()
                    Picker("Up to", selection: Binding { model.book.approvalLimit } set: { model.setLimit($0) }) { ForEach([500, 1000, 2000, 5000, 10000] as [Decimal], id: \.self) { Text(money($0)) } }
                }
            }
        }
    }
}

private struct BackupFile: FileDocument {
    static let readableContentTypes = [UTType.json]
    let data: Data
    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws { data = configuration.file.regularFileContents ?? Data() }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}

private struct BackupPanel: View {
    @Environment(AppModel.self) private var model
    @State private var backup: BackupFile?
    @State private var choosing = false
    @State private var chosen: Data?

    var body: some View {
        Panel {
            HStack(spacing: 12) { IconTile(icon: "externaldrive", background: .paleGreen, tint: .brand, size: 40); Heading("Backup", "Deleting the app deletes your payments") }
            Text("Save a copy to Files or iCloud Drive now and then. The file is not encrypted, so keep it somewhere private.").font(.footnote)
            HStack(spacing: 8) {
                Button("Save backup") { backup = (try? model.book.encoded()).map(BackupFile.init) }.buttonStyle(Filled()).disabled(model.problem != nil || model.book.payments.isEmpty)
                    .fileExporter(isPresented: Binding { backup != nil } set: { if !$0 { backup = nil } }, document: backup, contentType: .json, defaultFilename: "FinPilot \(dateLabel(.now))") { result in
                        switch result {
                        case .success: model.message = "Backup saved."
                        case .failure: model.message = "Could not save the backup."
                        }
                    }
                Button("Restore") { choosing = true }.buttonStyle(Outlined())
                    .fileImporter(isPresented: $choosing, allowedContentTypes: [.json]) { result in
                        guard case .success(let url) = result else { return }
                        let opened = url.startAccessingSecurityScopedResource()
                        defer { if opened { url.stopAccessingSecurityScopedResource() } }
                        chosen = try? Data(contentsOf: url)
                        if chosen == nil { model.message = "Could not open the file. Choose it again." }
                    }
            }
        }
        .confirmationDialog("Replace all \(model.book.approved.count + model.book.waiting.count) payments on this iPhone with the ones in this backup?", isPresented: Binding { chosen != nil } set: { if !$0 { chosen = nil } }, titleVisibility: .visible, presenting: chosen) { data in
            Button("Replace", role: .destructive) { model.restore(data) }
        }
    }
}
