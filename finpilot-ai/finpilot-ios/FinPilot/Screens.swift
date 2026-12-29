import SwiftUI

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
    @State private var bell = false

    var body: some View {
        @Bindable var model = model
        Group {
            if model.signedIn {
                TabView(selection: $tab) {
                    ForEach(Tab.allCases, id: \.self) { item in
                        page(item).safeAreaInset(edge: .top, spacing: 0) { header }
                            .tabItem { Label(item.rawValue, systemImage: item.icon) }
                            .badge(item == .review ? model.waiting?.count ?? 0 : 0).tag(item)
                    }
                }
            } else {
                SignInPage().onAppear { tab = .overview; part = .all; bell = false }
            }
        }
        .overlay(alignment: .bottom) { toast }
        .sheet(isPresented: $bell, onDismiss: { model.alertResult = nil }) { Alerts().environment(model) }
    }

    private var header: some View {
        HStack {
            Logo()
            Spacer()
            if model.user?.gmail == true {
                Button { bell = true } label: {
                    Image(systemName: "bell").font(.system(size: 19)).frame(width: 44, height: 44)
                        .overlay(alignment: .topTrailing) {
                            if !model.alerts.isEmpty {
                                Text("\(model.alerts.count)").font(.system(size: 11, weight: .bold)).foregroundStyle(.white).frame(minWidth: 18, minHeight: 18).background(Color.danger, in: .capsule)
                            }
                        }
                }
                .foregroundStyle(Color.ink).accessibilityLabel(model.alerts.isEmpty ? "Notifications" : "\(model.alerts.count) statements need attention")
            }
            Avatar(name: model.user?.name ?? "")
        }
        .padding(.horizontal, 16).frame(height: 56).background(.white).overlay(alignment: .bottom) { Color.line.frame(height: 1) }
    }

    @ViewBuilder private func page(_ item: Tab) -> some View {
        switch item {
        case .overview: OverviewPage(part: $part, openReview: { tab = .review }, openAll: { tab = .activity })
        case .allTime: AllTimePage(part: $part)
        case .activity: ActivityPage()
        case .review: ReviewPage()
        case .settings: SettingsPage()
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

/// A scrolling page. Pull down to load again.
private struct Page<Content: View>: View {
    @Environment(AppModel.self) private var model
    @ViewBuilder var content: Content
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if let error = model.error { Notice(title: error, action: "Try again", icon: "arrow.clockwise") { Task { await model.refresh() } } }
                content
            }
            .padding(16).frame(maxWidth: 700).frame(maxWidth: .infinity)
        }
        .background(Color.page).scrollDismissesKeyboard(.interactively).refreshable { await model.refresh() }
    }
}

private struct SignInPage: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Logo(light: true)
                Image(systemName: "chart.bar.xaxis").font(.system(size: 36)).foregroundStyle(Color(0xB4E1CF)).frame(width: 76, height: 76)
                    .overlay(RoundedRectangle(cornerRadius: 22).stroke(.white.opacity(0.22))).padding(.top, 56).accessibilityHidden(true)
                Text("Your money. \nIn focus. ").font(.system(size: 46, weight: .bold)).tracking(-2).padding(.top, 24)
                Text("Your bank messages and statements in one clear view.").font(.body).foregroundStyle(Color(0xC7DED4)).padding(.top, 14)
                VStack(alignment: .leading, spacing: 14) {
                    Label("Upload bank and card statements", systemImage: "doc.text")
                    Label("You review transactions before they count", systemImage: "checkmark.circle")
                    Label("Bank SMS, only if you add them", systemImage: "message")
                }
                .font(.subheadline).foregroundStyle(Color(0xD4E9DF)).padding(.top, 24)
                Button { model.signIn() } label: {
                    Text(model.signingIn ? "Signing in…" : "Continue with Google").font(.body.bold()).foregroundStyle(Color.deepGreen)
                        .frame(maxWidth: .infinity, minHeight: 54).background(.white.opacity(model.signingIn ? 0.7 : 1), in: .rect(cornerRadius: 12))
                }
                .buttonStyle(.plain).disabled(model.signingIn).padding(.top, 36)
                Text("Use the same Google account as on the website. FinPilot sees only your name and email address.").font(.caption).foregroundStyle(Color(0x9ABEB0)).padding(.top, 14)
            }
            .foregroundStyle(.white).padding(28).frame(maxWidth: 520).frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .background {
            GeometryReader { area in
                ForEach(0..<3) { step in
                    Circle().fill(.white.opacity(0.05)).frame(width: 380 + CGFloat(step) * 120).position(x: area.size.width, y: area.size.height * 0.96)
                }
                Circle().fill(.white.opacity(0.05)).frame(width: 300).position(x: 0, y: 0)
            }
            .background(Color.deepGreen).ignoresSafeArea()
        }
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
    let openReview, openAll: () -> Void

    var body: some View {
        Page {
            PageTitle(over: "Your finances", title: "Hello, " + ((model.user?.name ?? "").split(separator: " ").first.map(String.init) ?? "there"),
                      detail: "Here’s your financial snapshot for \(model.month.label).")
            HStack(spacing: 10) {
                MonthPicker()
                if model.user?.gmail == true {
                    Button { model.sync() } label: { Label(model.syncing ? "Syncing…" : "Sync now", systemImage: "arrow.triangle.2.circlepath") }
                        .buttonStyle(Filled()).disabled(model.syncing)
                }
            }
            if model.syncing { Text("A sync can take a few minutes. You can keep using the app.").font(.footnote).foregroundStyle(Color.muted) }
            PartPicker(part: $part)
            if let data = model.overview { content(data) } else if model.error == nil { Loading() }
        }
    }

    @ViewBuilder private func content(_ data: Overview) -> some View {
        let sum = data.summary
        let awaiting = sum.investmentsAwaitingDebit ?? 0
        Cards(cards: [
            part.shows(.credits) ? Metric(label: "Credits", value: money(sum.recordedCredits), detail: "Excludes refunds and card bills", icon: "arrow.down.left", tone: .good) : nil,
            part.shows(.debits) ? Metric(label: "Expenses", value: money(sum.totalExpenses), detail: sum.refunds > 0 ? "After \(money(sum.refunds)) in refunds" : "Excludes transfers, investments and card bills", icon: "arrow.up.right") : nil,
            part.shows(.investments) ? Metric(label: "Invested", value: money(sum.investmentsOut), detail: awaiting > 0 ? "Plus \(money(awaiting)) without a matched bank debit" : "Confirmed bank debits", icon: "wallet.bifold") : nil,
            part == .all ? Metric(label: "Net cash flow", value: money(sum.netCashFlow), detail: "Credits less debits", icon: "waveform.path.ecg", tone: sum.netCashFlow < 0 ? .bad : .normal)
                : Metric(label: "Awaiting review", value: "\(sum.pendingReviewCount)", detail: "Not included in totals", icon: "tray"),
        ].compactMap { $0 })
        if sum.pendingReviewCount > 0 {
            Notice(title: "\(sum.pendingReviewCount) \(sum.pendingReviewCount == 1 ? "transaction" : "transactions") waiting for review", detail: "Not counted in your dashboard yet.", action: "Review", icon: "tray", run: openReview)
        }
        ChartsSection(trend: data.trend, categories: data.categories, period: model.month.text, part: part).id(model.month)
        if part != .investments {
            Panel {
                Heading("Transfers and card bills", "Shown separately from expenses")
                if part.shows(.credits) { amount("Transfers in", sum.transfersIn) }
                if part.shows(.debits) { amount("Transfers out", sum.transfersOut); amount("Card bills paid", sum.cardBillPayments) }
            }
        }
        let recent = Array(data.payments.filter { part == .all || part == kind($0) }.prefix(5))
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
    private func kind(_ row: Payment) -> Part { row.group.hasPrefix("INVESTMENT_") ? .investments : row.credit ? .credits : .debits }
}

private struct AllTimePage: View {
    @Environment(AppModel.self) private var model
    @Binding var part: Part

    var body: some View {
        Page {
            PageTitle(over: "Your finances", title: "All time", detail: "Every confirmed transaction so far.")
            if let data = model.allTime {
                if let first = data.firstMonth, let last = data.lastMonth { content(data, Month(first), Month(last)) }
                else { Panel { EmptyNote(icon: "tray", title: "No confirmed transactions", text: "Approve transactions to build your history.") } }
            } else if model.error == nil { Loading() }
        }
    }

    @ViewBuilder private func content(_ data: AllTime, _ first: Month, _ last: Month) -> some View {
        let active = data.trend.filter { $0.totalExpenses > 0 }
        let average = active.isEmpty ? 0 : active.map(\.totalExpenses).reduce(0, +) / Decimal(active.count)
        PartPicker(part: $part)
        Cards(cards: [
            part.shows(.credits) ? Metric(label: "Credits", value: money(data.recordedCredits), detail: "Excludes refunds and card bills", icon: "arrow.down.left", tone: .good) : nil,
            part.shows(.debits) ? Metric(label: "Expenses", value: money(data.totalExpenses), detail: "After refunds", icon: "arrow.up.right") : nil,
            part.shows(.investments) ? Metric(label: "Invested", value: money(data.investments), detail: "Confirmed bank debits", icon: "wallet.bifold") : nil,
            part.shows(.debits) ? Metric(label: "Monthly average", value: wholeMoney(average),
                detail: active.max { $0.totalExpenses < $1.totalExpenses }.map { "Highest: \(money($0.totalExpenses)) in \(Month($0.month).label)" } ?? "No spending yet", icon: "calendar") : nil,
        ].compactMap { $0 })
        ChartsSection(trend: data.trend, categories: data.categories, period: nil, part: part)
        if part.shows(.debits), !data.merchants.isEmpty {
            Panel {
                Heading("Where you spend the most", "Top merchants after refunds")
                ForEach(data.merchants, id: \.merchant) { row in
                    if row != data.merchants.first { Divider() }
                    HStack(spacing: 12) {
                        Avatar(name: row.merchant)
                        VStack(alignment: .leading) {
                            Text(row.merchant).fontWeight(.semibold).lineLimit(1)
                            Text("\(row.transactionCount) \(row.transactionCount == 1 ? "transaction" : "transactions")").font(.footnote).foregroundStyle(Color.muted)
                        }
                        Spacer()
                        Text(money(row.amount)).fontWeight(.bold)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
        Text("\(data.transactionCount) confirmed transactions, \(first.label) to \(last.label)").font(.footnote).foregroundStyle(Color.muted)
    }
}

private struct ActivityPage: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var show = "All"

    var body: some View {
        Page {
            PageTitle(over: "Activity", title: "Transactions", detail: "Tap one to edit it, delete it or move it back to Review.")
            MonthPicker()
            HStack { Image(systemName: "magnifyingglass").foregroundStyle(Color.muted); TextField("Search store or category", text: $search).autocorrectionDisabled() }.field()
            HStack(spacing: 8) { ForEach(["All", "Debits", "Credits"], id: \.self) { item in Chip(label: item, selected: show == item) { show = item } } }
            if let all = model.overview?.payments {
                let words = search.trimmingCharacters(in: .whitespaces)
                let rows = all.filter { row in
                    (show == "All" || row.credit == (show == "Credits")) && (words.isEmpty || row.merchant.localizedCaseInsensitiveContains(words) || human(row.group).localizedCaseInsensitiveContains(words))
                }
                Panel {
                    if rows.isEmpty { EmptyNote(icon: "list.bullet", title: all.isEmpty ? "No transactions yet" : "Nothing matches", text: all.isEmpty ? "Approved transactions of this month appear here." : "Change your search or filter.") }
                    else { Payments(rows: rows) }
                }
                if all.count == 100 { Text("Showing the latest 100 transactions of this month.").font(.footnote).foregroundStyle(Color.muted) }
            } else if model.error == nil { Loading() }
        }
    }
}

private struct Payments: View {
    let rows: [Payment]
    @State private var opened: Payment?
    var body: some View {
        LazyVStack(spacing: 0) {
            ForEach(rows) { row in
                if row != rows.first { Divider() }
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
            EditForm(row: row, cancel: { editing = false }) { model.editConfirmed(row, $0) { dismiss() } }
        } else {
            VStack(alignment: .leading, spacing: 12) {
                PaymentText(row: row)
                Text([human(row.method), sourceNames(row.sources ?? row.source), row.automaticallyApproved == true ? "Approved automatically" : ""].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.footnote).foregroundStyle(Color.muted)
                Button("Edit") { editing = true }.buttonStyle(Filled(wide: true))
                if row.reviewable == true { Button("Move back to Review") { model.returnToReview(row) { dismiss() } }.buttonStyle(Outlined(wide: true)) }
                Button("Delete", role: .destructive) { deleting = true }.frame(maxWidth: .infinity, minHeight: 44)
                    .confirmationDialog("Delete this transaction? It will not be counted any more.", isPresented: $deleting, titleVisibility: .visible) {
                        Button("Delete", role: .destructive) { model.delete(row) { dismiss() } }
                    }
                Spacer(minLength: 0)
            }
            .disabled(model.saving).padding(20).padding(.top, 12).presentationDetents([.medium]).presentationDragIndicator(.visible).presentationBackground(.white)
        }
    }
}

private struct ReviewPage: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        Page {
            PageTitle(over: "Transaction imports", title: "Review", detail: "Give a store a category once. After that, FinPilot can approve its payments for you.")
            if let rows = model.waiting {
                if rows.isEmpty { Panel { EmptyNote(icon: "checkmark.circle", title: "You're all caught up", text: "New payments appear here.") } }
                LazyVStack(spacing: 12) { ForEach(rows) { item in ReviewCard(item: item).id("\(item.id)-\(item.row.version)") } }
            } else if model.error == nil { Loading() }
        }
    }
}

private struct ReviewCard: View {
    @Environment(AppModel.self) private var model
    let item: WaitingPayment
    @State private var editing = false
    @State private var rejecting = false

    var body: some View {
        let row = item.row
        Panel {
            PaymentText(row: row)
            Text([human(row.method), sourceNames(item.detail?.sources ?? row.source), row.details].filter { !$0.isEmpty }.joined(separator: " · ")).font(.footnote).foregroundStyle(Color.muted)
            Group {
                if let match = item.detail?.duplicate {
                    VStack(alignment: .leading, spacing: 3) {
                        Label("You may already have this payment", systemImage: "doc.on.doc").font(.subheadline.weight(.semibold))
                        Text("\(match.merchant) · \(money(match.amount)) · \(dateLabel(match.transactionDate)) · \(sourceNames(match.source))").font(.footnote)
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
            .disabled(model.saving)
        }
        .sheet(isPresented: $editing) { EditForm(row: row, cancel: { editing = false }) { model.editWaiting(row, $0) { editing = false } } }
    }
}

private struct EditForm: View {
    @Environment(AppModel.self) private var model
    let row: Payment
    let cancel: () -> Void
    let save: (PaymentEdit) -> Void
    @State private var merchant: String
    @State private var amount: String
    @State private var category: String
    @State private var method: String
    @State private var credit: Bool
    @State private var day: Date

    init(row: Payment, cancel: @escaping () -> Void, save: @escaping (PaymentEdit) -> Void) {
        (self.row, self.cancel, self.save) = (row, cancel, save)
        _merchant = State(initialValue: row.merchant)
        _amount = State(initialValue: "\(row.amount)")
        _category = State(initialValue: row.group)
        _method = State(initialValue: row.method)
        _credit = State(initialValue: row.credit)
        _day = State(initialValue: instant(row.transactionDate) ?? .now)
    }

    var body: some View {
        let value = parseAmount(amount)
        let name = merchant.trimmingCharacters(in: .whitespaces)
        NavigationStack {
            Form {
                Section { TextField("Store or person", text: $merchant).autocorrectionDisabled() } header: { Text("Store or person") } footer: { if name.isEmpty { Text("Enter a name").foregroundStyle(Color.danger) } }
                Section { TextField("Amount", text: $amount).keyboardType(.decimalPad) } header: { Text("Amount in ₹") } footer: { if value == nil { Text("Enter an amount such as 250 or 250.50").foregroundStyle(Color.danger) } }
                Section {
                    // A custom category made on the website stays available.
                    Picker("Category", selection: $category) { ForEach(categories.contains(row.group) ? categories : [row.group] + categories, id: \.self) { Text(human($0)) } }
                    Picker("Payment method", selection: $method) { ForEach(paymentMethods, id: \.self) { Text(human($0)) } }
                    Picker("Direction", selection: $credit) { Text("Money out").tag(false); Text("Money in").tag(true) }.pickerStyle(.segmented)
                    DatePicker("Date", selection: $day, displayedComponents: .date).environment(\.calendar, istCalendar).environment(\.timeZone, ist)
                }
            }
            .navigationTitle("Edit payment").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: cancel).disabled(model.saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(model.saving ? "Saving…" : "Save") {
                        guard let value else { return }
                        save(PaymentEdit(version: row.version, merchant: String(name.prefix(255)), amount: value, category: category, transactionDate: onDay(row.transactionDate, day),
                                         transactionType: credit ? "CREDIT" : "DEBIT", paymentMethod: method))
                    }
                    .disabled(model.saving || value == nil || name.isEmpty)
                }
            }
        }
        .presentationDetents([.large])
    }
}

private struct PasswordField: View {
    let label: String
    @Binding var password: String
    @Binding var keep: Bool
    var body: some View {
        // Not saved with the screen, so a password is never written to the phone.
        SecureField(label, text: $password).textContentType(.oneTimeCode).autocorrectionDisabled().textInputAutocapitalization(.never).field()
        if !password.isEmpty { Toggle("Save it for the next statements", isOn: $keep).font(.subheadline) }
    }
}

private struct Alerts: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Heading("Statements that need attention")
                if let result = model.alertResult { Text(result).fontWeight(.semibold) }
                if model.alerts.isEmpty { Text("Every statement found in Gmail has been read.").foregroundStyle(Color.muted) }
                ForEach(model.alerts) { AlertCard(alert: $0) }
            }
            .padding(20).padding(.top, 12)
        }
        .foregroundStyle(Color.ink).background(Color.page).presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
    }
}

private struct AlertCard: View {
    @Environment(AppModel.self) private var model
    let alert: StatementAlert
    @State private var password = ""
    @State private var keep = true
    var body: some View {
        Panel {
            Heading(alert.sender ?? "Bank statement", alert.receivedAt.map { dateLabel($0) })
            if let text = alert.message { Text(text).font(.subheadline) }
            if let hint = alert.passwordHint { Text("From the email: \(hint)").font(.footnote).foregroundStyle(Color.muted) }
            if alert.needsPassword { PasswordField(label: "Statement password", password: $password, keep: $keep) }
            HStack(spacing: 8) {
                Button(model.saving ? "Working…" : password.isEmpty ? "Try again" : "Open") { model.retry(alert, password: password, remember: keep) }.buttonStyle(Filled())
                Button("Dismiss") { model.dismiss(alert) }.buttonStyle(Outlined())
            }
            .disabled(model.saving)
        }
    }
}

private struct SettingsPage: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        Page {
            PageTitle(over: "Account settings", title: "Settings", detail: "Bank messages, statements and your account.")
            MessagesPanel()
            StatementUpload()
            if model.user?.gmail == true { gmail }
            Panel {
                HStack(spacing: 12) { Avatar(name: model.user?.name ?? "", size: 40); Heading(model.user?.name ?? "Account", model.user?.email) }
                Button { model.signOut() } label: { Label("Sign out", systemImage: "rectangle.portrait.and.arrow.right") }.buttonStyle(Outlined())
            }
            Text("Profile, past months and approval limits are on the website for now.").font(.footnote).foregroundStyle(Color.muted)
            if model.user?.gmail == false {
                HStack { Image(systemName: "envelope"); Text("Gmail sync · optional, by invitation"); Spacer(); Button("Enable") {}.disabled(true) }.font(.footnote).foregroundStyle(Color.muted)
            }
        }
    }

    private var gmail: some View {
        let sync = model.overview?.sync
        let broken = sync?.lastSyncStatus == "RECONNECT_REQUIRED"
        let detail = sync.map { sync in
            broken ? "Google needs you to connect Gmail again." : sync.syncEnabled ? "Connected. Last sync: " + (sync.lastSyncAt.map { dateLabel($0, time: true) } ?? "not yet") : "Not connected. Connect it to read bank alerts and statements."
        } ?? "Checking…"
        return Panel {
            HStack(spacing: 12) { IconTile(icon: "envelope", background: .paleGreen, tint: .brand, size: 40); Heading("Gmail", detail) }
            if let sync, broken || !sync.syncEnabled { Button("Connect Gmail") { model.signIn(connectGmail: true) }.buttonStyle(Filled()).disabled(model.signingIn) }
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
            "Choose New Blank Automation, search for FinPilot and add “Add bank message”.",
            "Tap Message in the action and choose Shortcut Input. Then tap Done.",
            "Repeat with INR if your bank writes amounts that way.",
        ]
    }
}

private struct MessagesPanel: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @State private var text = ""
    @State private var steps = false
    @FocusState private var typing: Bool

    var body: some View {
        Panel {
            HStack(spacing: 12) { IconTile(icon: "message", background: .paleGreen, tint: .brand, size: 40); Heading("Bank SMS", "Copy a bank message and paste it here") }
            TextField("Paste a bank message", text: $text, axis: .vertical).lineLimit(2...6).focused($typing).padding(.vertical, 10).field()
            HStack(spacing: 8) {
                if text.isEmpty { PasteButton(payloadType: String.self) { if let first = $0.first { Task { @MainActor in text = first } } }.buttonBorderShape(.roundedRectangle(radius: 11)) }
                else {
                    Button(model.saving ? "Adding…" : "Add message") { model.paste(text) { text = ""; typing = false } }.buttonStyle(Filled())
                    Button("Clear") { text = "" }.buttonStyle(Outlined())
                }
            }
            .disabled(model.saving)
            if model.unsentMessages > 0 { Text("\(model.unsentMessages) waiting to be sent when FinPilot can be reached.").font(.footnote).foregroundStyle(Color.muted) }
            DisclosureGroup("Add them automatically", isExpanded: $steps) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Apple does not let apps read messages, but the Shortcuts app can pass them on. Set it up once:")
                    ForEach(Array(shortcutSteps.enumerated()), id: \.offset) { Text("\($0 + 1). \($1)") }
                    Text("OTPs and messages that are not about a payment are ignored on this iPhone and never sent.").foregroundStyle(Color.muted)
                    Button("Open Shortcuts") { openURL(URL(string: "shortcuts://")!) }.buttonStyle(Outlined())
                }
                .font(.footnote).frame(maxWidth: .infinity, alignment: .leading).padding(.top, 8)
            }
            .font(.subheadline.weight(.semibold))
        }
    }
}

private struct StatementUpload: View {
    @Environment(AppModel.self) private var model
    @State private var file: URL?
    @State private var password = ""
    @State private var keep = true
    @State private var picking = false

    var body: some View {
        Panel {
            HStack(spacing: 12) { IconTile(icon: "doc.text", background: .paleGreen, tint: .brand, size: 40); Heading("Bank and card statements", "Add payments from a PDF statement") }
            Text("Payments you already have are matched, not added again. FinPilot does not keep the file.").font(.footnote)
            if let file {
                Label(file.lastPathComponent, systemImage: "doc").font(.subheadline.weight(.semibold)).lineLimit(1)
                PasswordField(label: "Password, if it has one", password: $password, keep: $keep)
            }
            HStack(spacing: 8) {
                if let file {
                    Button(model.saving ? "Reading…" : "Read statement") { model.upload(file, password: password, remember: keep) { self.file = nil; password = "" } }.buttonStyle(Filled())
                }
                Button(file == nil ? "Choose PDF" : "Choose another") { picking = true }.buttonStyle(Outlined())
            }
            .disabled(model.saving)
            if let problem = model.uploadProblem { Text(problem).font(.footnote).foregroundStyle(Color.danger) }
            if let result = model.uploaded {
                if result.read {
                    let known = result.autoApproved ?? 0, unread = result.unread?.count ?? 0
                    Text(result.name).font(.subheadline.weight(.semibold))
                    Text(["\((result.added ?? 0) + (result.possibleDuplicates ?? 0)) to review", known > 0 ? "\(known) approved" : nil, "\(result.alreadyRecorded ?? 0) already recorded",
                          unread > 0 ? "\(unread) not read" : nil].compactMap { $0 }.joined(separator: " · ")).font(.subheadline)
                }
                // A statement that was read has something to say only when its total did not add up.
                if !result.read || result.verified == false, let text = result.message { Text(text).font(.footnote).foregroundStyle(result.read ? Color.muted : .danger) }
            }
        }
        .fileImporter(isPresented: $picking, allowedContentTypes: [.pdf]) { chosen in
            if case .success(let url) = chosen { (file, password, model.uploaded, model.uploadProblem) = (url, "", nil, nil) }
        }
    }
}
