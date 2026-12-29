package com.finpilot.app

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

private enum class Tab(val label: String, val icon: Int) {
    OVERVIEW("Overview", R.drawable.ic_dashboard), ALL_TIME("All time", R.drawable.ic_chart), TRANSACTIONS("Activity", R.drawable.ic_list),
    REVIEW("Review", R.drawable.ic_inbox), SETTINGS("Settings", R.drawable.ic_settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinPilot(model: AppModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model.message) {
        model.message?.let { snackbar.showSnackbar(it, duration = SnackbarDuration.Short); if (model.message == it) model.message = null }
    }
    // Light clock and battery icons on the dark sign-in page.
    val window = LocalActivity.current?.window
    LaunchedEffect(window, model.signedIn) {
        if (window != null) WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = model.signedIn
    }
    if (!model.signedIn) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = DeepGreen, contentColor = Color.White) { SignIn(model, it) }
        return
    }
    var tab by rememberSaveable { mutableStateOf(Tab.OVERVIEW) }
    var bell by rememberSaveable { mutableStateOf(false) }
    var view by rememberSaveable { mutableStateOf(View.ALL) }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Logo() }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White, scrolledContainerColor = Color.White),
                    actions = {
                        if (model.user?.gmail == true) IconButton(onClick = { bell = true }) {
                            BadgedBox(badge = { if (model.alerts.isNotEmpty()) Badge { Text("${model.alerts.size}") } }) {
                                Symbol(R.drawable.ic_bell, "Statements that need attention", 22.dp)
                            }
                        }
                        Box(Modifier.padding(start = 4.dp, end = 12.dp)) { Avatar(model.user?.name.orEmpty()) }
                    },
                )
                HorizontalDivider()
            }
        },
        bottomBar = {
            Column {
                HorizontalDivider()
                NavigationBar(containerColor = Color.White) {
                    Tab.entries.forEach { item ->
                        val count = if (item == Tab.REVIEW) model.waiting?.size ?: 0 else 0
                        NavigationBarItem(
                            selected = tab == item, onClick = { tab = item }, label = { Text(item.label, maxLines = 1, fontSize = 11.sp) },
                            icon = { BadgedBox(badge = { if (count > 0) Badge { Text("$count") } }) { Symbol(item.icon, size = 22.dp) } },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = Green, selectedTextColor = Green, indicatorColor = PaleGreen),
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(model.loading, model::refresh, Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            // Each page keeps its own scroll position.
            key(tab) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    model.error?.let { problem -> item { Notice(problem, null, "Try again", R.drawable.ic_sync, model::refresh) } }
                    when (tab) {
                        Tab.OVERVIEW -> overview(model, view, { view = it }, { tab = Tab.REVIEW }) { tab = Tab.TRANSACTIONS }
                        Tab.ALL_TIME -> allTime(model, view) { view = it }
                        Tab.TRANSACTIONS -> item { Transactions(model) }
                        Tab.REVIEW -> review(model)
                        Tab.SETTINGS -> item { SettingsPage(model) }
                    }
                }
            }
        }
    }
    if (bell) ModalBottomSheet(onDismissRequest = { bell = false; model.statementResult = null }) { Alerts(model) }
}

@Composable
private fun SignIn(model: AppModel, padding: PaddingValues) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().drawBehind {
            // The rings of the website's sign-in page.
            for (step in 0..2) drawCircle(Color.White.copy(alpha = .05f), 190.dp.toPx() + step * 60.dp.toPx(), Offset(size.width, size.height * .96f))
            drawCircle(Color.White.copy(alpha = .05f), 150.dp.toPx(), Offset(0f, 0f))
        }.padding(padding).verticalScroll(rememberScrollState()).padding(28.dp),
    ) {
        Logo(light = true)
        Spacer(Modifier.height(56.dp))
        Box(Modifier.size(76.dp).border(1.dp, Color.White.copy(alpha = .22f), RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
            Symbol(R.drawable.ic_chart, size = 42.dp, tint = Color(0xFFB4E1CF))
        }
        Spacer(Modifier.height(24.dp))
        Text("Your money.\nIn focus.", fontSize = 46.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold, letterSpacing = (-2).sp)
        Spacer(Modifier.height(16.dp))
        Text("Your bank alerts, SMS and statements in one clear view.", color = Color(0xFFC7DED4), fontSize = 17.sp)
        Spacer(Modifier.height(22.dp))
        listOf(
            R.drawable.ic_file to "Upload bank and card statements", R.drawable.ic_check to "You review transactions before they count",
            R.drawable.ic_message to "Bank SMS, only if you turn it on",
        ).forEach { (icon, text) ->
            Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol(icon, tint = Color(0xFF8DD5B9)); Spacer(Modifier.width(10.dp)); Text(text, color = Color(0xFFD4E9DF), fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = { runCatching { model.session.startSignIn(context) }.onFailure { model.message = "Install a web browser to sign in with Google." } },
            enabled = !model.signingIn, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(Color.White, DeepGreen, Color.White.copy(alpha = .7f), DeepGreen),
        ) { Text(if (model.signingIn) "Signing in…" else "Continue with Google", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.height(14.dp))
        Text("Use the same Google account as on the website. FinPilot sees only your name and email address.", color = Color(0xFF9ABEB0), fontSize = 12.sp)
    }
}

@Composable
private fun ViewPicker(view: View, change: (View) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        View.entries.forEach { Choose(it.label, view == it) { change(it) } }
    }

@Composable
private fun Choose(label: String, selected: Boolean, pick: () -> Unit) = FilterChip(
    selected, pick, { Text(label, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
    colors = FilterChipDefaults.filterChipColors(containerColor = Color.White, selectedContainerColor = PaleGreen, selectedLabelColor = Color(0xFF08634F)),
    border = FilterChipDefaults.filterChipBorder(true, selected, borderColor = Color(0xFFDCE5DF), selectedBorderColor = Green, selectedBorderWidth = 1.dp),
)

/** Two cards per row, equally tall. */
@Composable
private fun Cards(cards: List<@Composable (Modifier) -> Unit>) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    cards.chunked(2).forEach { pair ->
        Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            pair.forEach { it(Modifier.weight(1f).fillMaxHeight()) }
        }
    }
}

private fun LazyListScope.overview(model: AppModel, view: View, change: (View) -> Unit, openReview: () -> Unit, openAll: () -> Unit) {
    item {
        val first = model.user?.name.orEmpty().trim().substringBefore(' ').ifEmpty { "there" }
        PageTitle("Your finances", "Hello, $first", "Here’s your financial snapshot for ${monthLabel(model.month)}.")
    }
    item {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MonthPicker(model, Modifier.weight(1f))
            if (model.user?.gmail == true) Button(model::sync, Modifier.height(48.dp), enabled = !model.syncing, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 14.dp)) {
                Symbol(R.drawable.ic_sync, size = 17.dp); Spacer(Modifier.width(7.dp)); Text(if (model.syncing) "Syncing…" else "Sync now")
            }
        }
        if (model.syncing) Text("A sync can take a few minutes. You can keep using the app.", Modifier.padding(top = 6.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    item { ViewPicker(view, change) }
    val data = model.overview
    if (data == null) {
        if (model.error == null) item { Loading() }
        return
    }
    val sum = data.summary
    item {
        Cards(buildList {
            if (view.shows(View.CREDITS)) add { Metric("Credits", money(sum.credits), "Excludes refunds and card bills", R.drawable.ic_arrow_in, it, good = true) }
            if (view.shows(View.DEBITS)) add {
                Metric("Expenses", money(sum.expenses), if (sum.refunds.signum() > 0) "After ${money(sum.refunds)} in refunds" else "Excludes transfers, investments and card bills", R.drawable.ic_arrow_out, it)
            }
            if (view.shows(View.INVESTMENTS)) add {
                Metric("Invested", money(sum.investments), if (sum.awaitingDebit.signum() > 0) "Plus ${money(sum.awaitingDebit)} without a matched bank debit" else "Confirmed bank debits", R.drawable.ic_wallet, it)
            }
            if (view == View.ALL) add { Metric("Net cash flow", money(sum.net), "Credits less debits", R.drawable.ic_activity, it, bad = sum.net.signum() < 0) }
            else add { Metric("Awaiting review", "${sum.waiting}", "Not included in totals", R.drawable.ic_inbox, it) }
        })
    }
    if (sum.waiting > 0) item {
        Notice("${sum.waiting} ${if (sum.waiting == 1) "transaction" else "transactions"} waiting for review", "Not counted in your dashboard yet.", "Review", R.drawable.ic_inbox, openReview)
    }
    item { Charts(model, data.trend, data.categories, model.month.toString(), view) }
    if (view != View.INVESTMENTS) item {
        Panel {
            Heading("Transfers and card bills", "Shown separately from expenses")
            if (view.shows(View.CREDITS)) Amount("Transfers in", sum.transfersIn)
            if (view.shows(View.DEBITS)) { Amount("Transfers out", sum.transfersOut); Amount("Card bills paid", sum.cardBills) }
        }
    }
    val recent = data.payments.filter { view == View.ALL || view == viewOf(it) }.take(5)
    if (recent.isNotEmpty()) item {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Heading("Recent transactions") }
                TextButton(openAll) { Text("See all") }
            }
            Payments(model, recent)
        }
    }
    item { Text("Based on confirmed INR transactions only, not your complete bank balance.", color = Muted, style = MaterialTheme.typography.bodySmall) }
}

private fun viewOf(row: Payment) = if (row.category.startsWith("INVESTMENT_")) View.INVESTMENTS else if (row.credit) View.CREDITS else View.DEBITS

private fun LazyListScope.allTime(model: AppModel, view: View, change: (View) -> Unit) {
    item { PageTitle("Your finances", "All time", "Every confirmed transaction so far.") }
    val data = model.allTime
    if (data == null) {
        if (model.error == null) item { Loading() }
        return
    }
    if (data.firstMonth == null || data.lastMonth == null) {
        item { Panel { Empty(R.drawable.ic_inbox, "No confirmed transactions", "Approve transactions to build your history.") } }
        return
    }
    item { ViewPicker(view, change) }
    item {
        val active = data.trend.filter { it.expenses.signum() > 0 }
        val average = if (active.isEmpty()) BigDecimal.ZERO else active.sumOf { it.expenses }.divide(BigDecimal(active.size), 0, RoundingMode.HALF_UP)
        val highest = active.maxByOrNull { it.expenses }
        Cards(buildList {
            if (view.shows(View.CREDITS)) add { Metric("Credits", money(data.credits), "Excludes refunds and card bills", R.drawable.ic_arrow_in, it, good = true) }
            if (view.shows(View.DEBITS)) add { Metric("Expenses", money(data.expenses), "After refunds", R.drawable.ic_arrow_out, it) }
            if (view.shows(View.INVESTMENTS)) add { Metric("Invested", money(data.investments), "Confirmed bank debits", R.drawable.ic_wallet, it) }
            if (view.shows(View.DEBITS)) add {
                Metric("Monthly average", money(average), highest?.let { top -> "Highest: ${money(top.expenses)} in ${monthLabel(top.month)}" } ?: "No spending yet", R.drawable.ic_calendar, it)
            }
        })
    }
    item { Charts(model, data.trend, data.categories, null, view) }
    if (view.shows(View.DEBITS) && data.merchants.isNotEmpty()) item {
        Panel {
            Heading("Where you spend the most", "Top merchants after refunds")
            data.merchants.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(row.category)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(row.category, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${row.count} ${if (row.count == 1) "transaction" else "transactions"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(money(row.amount), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    item { Text("${data.transactions} confirmed transactions, ${monthLabel(data.firstMonth)} to ${monthLabel(data.lastMonth)}", color = Muted, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun Amount(label: String, value: BigDecimal) = Row(Modifier.padding(vertical = 5.dp)) {
    Text(label, Modifier.weight(1f), color = Muted)
    Text(money(value), fontWeight = FontWeight.SemiBold)
}

@Composable
private fun MonthPicker(model: AppModel, modifier: Modifier = Modifier) =
    Surface(modifier.height(48.dp), color = Color.White, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Color(0xFFDCE5DF))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.show(model.month.minusMonths(1)) }, Modifier.size(40.dp)) { Symbol(R.drawable.ic_left, "Previous month") }
            Text(
                shortMonth(model.month.toString()) + " " + model.month.year, Modifier.weight(1f).semantics { contentDescription = monthLabel(model.month) },
                textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
            IconButton({ model.show(model.month.plusMonths(1)) }, Modifier.size(40.dp), enabled = model.month < YearMonth.now(IST)) { Symbol(R.drawable.ic_right, "Next month") }
        }
    }

@Composable
private fun Transactions(model: AppModel) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    var search by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf("All") }
    PageTitle("Activity", "Transactions", "Tap one to edit it, delete it or move it back to Review.")
    MonthPicker(model, Modifier.fillMaxWidth())
    OutlinedTextField(
        search, { search = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search store or category") }, shape = RoundedCornerShape(12.dp),
        leadingIcon = { Symbol(R.drawable.ic_search) },
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Color.White, focusedContainerColor = Color.White, unfocusedBorderColor = Color(0xFFDCE5DF)),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("All", "Debits", "Credits").forEach { Choose(it, show == it) { show = it } }
    }
    val all = model.overview?.payments
    if (all == null) {
        if (model.error == null) Loading()
        return@Column
    }
    val rows = all.filter { row ->
        (show == "All" || row.credit == (show == "Credits")) &&
            (row.merchant.contains(search.trim(), true) || human(row.category).contains(search.trim(), true))
    }
    Panel {
        if (rows.isEmpty()) Empty(R.drawable.ic_list, if (all.isEmpty()) "No transactions yet" else "Nothing matches", if (all.isEmpty()) "Approved transactions of this month appear here." else "Change your search or filter.")
        else Payments(model, rows)
    }
    if (all.size == 100) Text("Showing the latest 100 transactions of this month.", color = Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Payments(model: AppModel, rows: List<Payment>) {
    var opened by remember { mutableStateOf<Payment?>(null) }
    rows.forEachIndexed { index, row ->
        if (index > 0) HorizontalDivider()
        Box(Modifier.fillMaxWidth().clickable { opened = row }.padding(vertical = 10.dp)) { PaymentText(row) }
    }
    opened?.let { row -> Sheet({ opened = null }) { ConfirmedActions(model, row) { opened = null } } }
}

@Composable
private fun ConfirmedActions(model: AppModel, row: Payment, close: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    if (editing) {
        EditForm(row, model.saving, { editing = false }) { model.editConfirmed(row, it, close) }
        return
    }
    PaymentText(row)
    Text(listOf(human(row.method), row.source, if (row.automatic) "Approved automatically" else "").filter { it.isNotEmpty() }.joinToString(" · "), color = Muted)
    Spacer(Modifier.height(8.dp))
    if (deleting) {
        Text("Delete this transaction? It will not be counted any more.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ deleting = false }, enabled = !model.saving) { Text("Keep it") }
            Button({ model.delete(row, close) }, enabled = !model.saving, colors = ButtonDefaults.buttonColors(Red)) { Text("Delete") }
        }
        return
    }
    Button({ editing = true }, Modifier.fillMaxWidth().height(48.dp), enabled = !model.saving, shape = RoundedCornerShape(12.dp)) { Text("Edit") }
    if (row.reviewable) OutlinedButton({ model.returnToReview(row, close) }, Modifier.fillMaxWidth().height(48.dp), enabled = !model.saving, shape = RoundedCornerShape(12.dp)) { Text("Move back to Review") }
    TextButton({ deleting = true }, Modifier.fillMaxWidth(), enabled = !model.saving) { Text("Delete", color = Red) }
}

private fun LazyListScope.review(model: AppModel) {
    item { PageTitle("Transaction imports", "Review", "Give a store a category once. After that, FinPilot can approve its payments for you.") }
    val rows = model.waiting
    if (rows == null) {
        if (model.error == null) item { Loading() }
        return
    }
    if (rows.isEmpty()) {
        item { Panel { Empty(R.drawable.ic_check, "You're all caught up", "New bank alerts appear here.") } }
        return
    }
    items(rows, key = { it.id }) { ReviewCard(model, it) }
}

@Composable
private fun ReviewCard(model: AppModel, row: Payment) = Panel {
    var editing by remember(row.id, row.version) { mutableStateOf(false) }
    var rejecting by remember(row.id, row.version) { mutableStateOf(false) }
    PaymentText(row)
    Text(listOf(human(row.method), row.source, row.details).filter { it.isNotEmpty() }.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodySmall)
    if (row.duplicate != null) {
        Column(Modifier.fillMaxWidth().background(Color(0xFFFFF8EA), RoundedCornerShape(10.dp)).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Symbol(R.drawable.ic_copy, size = 17.dp, tint = Color(0xFF8A5B16)); Spacer(Modifier.width(8.dp))
                Text("You may already have this payment", fontWeight = FontWeight.SemiBold)
            }
            Text(row.duplicate, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ model.same(row) }, enabled = !model.saving, shape = RoundedCornerShape(10.dp)) { Text("Same payment") }
            OutlinedButton({ model.different(row) }, enabled = !model.saving, shape = RoundedCornerShape(10.dp)) { Text("Different payment") }
        }
    } else if (rejecting) {
        Text("Reject this? It will not be counted.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ rejecting = false }, enabled = !model.saving, shape = RoundedCornerShape(10.dp)) { Text("Cancel") }
            Button({ model.reject(row) }, enabled = !model.saving, shape = RoundedCornerShape(10.dp), colors = ButtonDefaults.buttonColors(Red)) { Text("Reject") }
        }
    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ model.approve(row) }, Modifier.weight(1f), enabled = !model.saving, shape = RoundedCornerShape(10.dp)) { Text("Approve") }
        OutlinedButton({ editing = true }, enabled = !model.saving, shape = RoundedCornerShape(10.dp)) { Text("Edit") }
        TextButton({ rejecting = true }, enabled = !model.saving) { Text("Reject", color = Red) }
    }
    if (editing) Sheet({ editing = false }) {
        EditForm(row, model.saving, { editing = false }) { model.editWaiting(row, it) { editing = false } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditForm(row: Payment, saving: Boolean, cancel: () -> Unit, save: (PaymentEdit) -> Unit) {
    var merchant by rememberSaveable { mutableStateOf(row.merchant) }
    var amount by rememberSaveable { mutableStateOf(row.amount.stripTrailingZeros().toPlainString()) }
    var category by rememberSaveable { mutableStateOf(row.category) }
    var method by rememberSaveable { mutableStateOf(row.method) }
    var credit by rememberSaveable { mutableStateOf(row.credit) }
    var date by rememberSaveable { mutableStateOf(row.date) }
    var picking by remember { mutableStateOf(false) }
    val value = parseAmount(amount)
    val name = merchant.trim()

    Heading("Edit payment")
    OutlinedTextField(merchant, { merchant = it.take(255) }, Modifier.fillMaxWidth(), label = { Text("Store or person") }, singleLine = true, isError = name.isEmpty())
    OutlinedTextField(
        amount, { amount = it }, Modifier.fillMaxWidth(), label = { Text("Amount in ₹") }, singleLine = true, isError = value == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        supportingText = if (value == null) { { Text("Enter an amount such as 250 or 250.50") } } else null,
    )
    // A custom category made on the website stays available.
    Choice("Category", category, (listOf(row.category) + CATEGORIES).distinct()) { category = it }
    Choice("Payment method", method, METHODS) { method = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!credit, { credit = false }, { Text("Money out") })
        FilterChip(credit, { credit = true }, { Text("Money in") })
    }
    OutlinedButton({ picking = true }, Modifier.fillMaxWidth()) { Text("Date: ${dateLabel(date)}") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(cancel, enabled = !saving) { Text("Cancel") }
        Button(
            { save(PaymentEdit(row.version, name, value!!, category, date, credit, method)) },
            enabled = !saving && value != null && name.isNotEmpty(),
        ) { Text(if (saving) "Saving…" else "Save") }
    }
    if (picking) {
        val picker = rememberDatePickerState(istDay(date).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton({
                    picker.selectedDateMillis?.let { date = onDay(date, Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton({ picking = false }) { Text("Cancel") } },
        ) { DatePicker(picker) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(label: String, value: String, options: List<String>, choose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(
            human(value), {}, Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable), readOnly = true,
            singleLine = true, label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        ExposedDropdownMenu(open, { open = false }) {
            options.forEach { DropdownMenuItem({ Text(human(it)) }, { choose(it); open = false }) }
        }
    }
}

@Composable
private fun Alerts(model: AppModel) = Column(
    Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp).imePadding(),
    verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    Heading("Statements that need attention")
    model.statementResult?.let { Text(it, fontWeight = FontWeight.SemiBold) }
    if (model.alerts.isEmpty()) Text("Every statement found in Gmail has been read.", color = Muted)
    model.alerts.forEach { alert -> key(alert.id) { StatementCard(model, alert) } }
}

@Composable
private fun StatementCard(model: AppModel, alert: StatementAlert) = Panel {
    // Not saved with the screen, so a password is never written to the phone.
    var password by remember { mutableStateOf("") }
    var keep by rememberSaveable { mutableStateOf(true) }
    Text(alert.sender, fontWeight = FontWeight.SemiBold)
    alert.receivedAt?.let { Text(dateLabel(it), color = Muted, style = MaterialTheme.typography.bodySmall) }
    Text(alert.message)
    alert.hint?.let { Text("From the email: $it", color = Muted, style = MaterialTheme.typography.bodySmall) }
    if (alert.needsPassword) {
        PasswordField(password, keep, "Statement password", { password = it }, { keep = it })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ model.retry(alert, password.ifEmpty { null }, keep && password.isNotEmpty()) }, enabled = !model.saving) {
            Text(if (model.saving) "Working…" else if (password.isEmpty()) "Try again" else "Open")
        }
        TextButton({ model.dismiss(alert) }, enabled = !model.saving) { Text("Dismiss") }
    }
}

@Composable
private fun PasswordField(password: String, keep: Boolean, label: String, change: (String) -> Unit, changeKeep: (Boolean) -> Unit) {
    OutlinedTextField(
        password, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
    Row(Modifier.clickable { changeKeep(!keep) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(keep, changeKeep); Text("Save it for the next statements")
    }
}

@Composable
private fun StatementUpload(model: AppModel) = Panel {
    var file by rememberSaveable { mutableStateOf<Uri?>(null) }
    // Not saved with the screen, so a password is never written to the phone.
    var password by remember { mutableStateOf("") }
    var keep by rememberSaveable { mutableStateOf(true) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { chosen ->
        if (chosen != null) { file = chosen; password = ""; model.uploaded = null }
    }
    val result = model.uploaded
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconTile(R.drawable.ic_file, PaleGreen, Green, 40.dp)
        Column(Modifier.padding(start = 12.dp)) { Heading("Bank and card statements", "Add payments from a PDF statement") }
    }
    Text("Payments you already have are matched, not added again. FinPilot does not keep the file.", style = MaterialTheme.typography.bodySmall)
    val chosen = file
    if (chosen != null) PasswordField(password, keep, "Password, if it has one", { password = it }, { keep = it })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (chosen != null) Button({
            model.upload(chosen, password, keep && password.isNotEmpty()) { file = null; password = "" }
        }, enabled = !model.saving, shape = RoundedCornerShape(10.dp)) { Text(if (model.saving) "Reading…" else "Read statement") }
        OutlinedButton({ pick.launch(arrayOf("application/pdf")) }, enabled = !model.saving, shape = RoundedCornerShape(10.dp)) {
            Text(if (chosen == null) "Choose PDF" else "Choose another")
        }
    }
    if (result != null) {
        if (result.read) {
            Text(result.name, fontWeight = FontWeight.SemiBold)
            Text(
                listOfNotNull(
                    "${result.toReview} to review", "${result.approved} approved".takeIf { result.approved > 0 },
                    "${result.known} already recorded", "${result.unread} not read".takeIf { result.unread > 0 },
                ).joinToString(" · "),
            )
        }
        if (result.message.isNotBlank()) Text(result.message, color = if (result.read) Muted else Red, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SettingsPage(model: AppModel) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val context = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    PageTitle("Account settings", "Settings", "Bank messages, statements and your account.")
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        refused = answers.values.any { !it }
        if (!refused) model.turnSms(true)
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(R.drawable.ic_message, PaleGreen, Green, 40.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Heading("Bank SMS", if (model.smsOn) "On. New bank messages go to Review by themselves." else "Off")
            }
            Switch(
                model.smsOn, { on -> if (!on) model.turnSms(false) else if (model.sms.permitted) model.turnSms(true) else ask.launch(SmsReading.PERMISSIONS) },
                Modifier.semantics { contentDescription = "Read bank SMS" },
            )
        }
        Text(
            "FinPilot checks your messages on this phone from the start of this month. Only messages from bank-style senders about a payment are sent to your FinPilot server. Personal messages and OTPs are not sent.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (model.smsSent > 0) Text("${model.smsSent} sent to Review from this phone.", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (refused) {
            Text("Android did not allow it. In the app settings, open Permissions, then SMS, and choose Allow.", color = Red)
            OutlinedButton({
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }) { Text("Open app settings") }
        }
    }
    StatementUpload(model)
    if (model.user?.gmail == true) Panel {
        val sync = model.overview?.sync
        val broken = sync?.last == "RECONNECT_REQUIRED"
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(R.drawable.ic_mail, PaleGreen, Green, 40.dp)
            Column(Modifier.padding(start = 12.dp)) {
                Heading(
                    "Gmail",
                    when {
                        sync == null -> "Checking…"
                        broken -> "Google needs you to connect Gmail again."
                        sync.connected -> "Connected. Last sync: ${sync.lastAt?.let { dateLabel(it, true) } ?: "not yet"}"
                        else -> "Not connected. Connect it to read bank alerts and statements."
                    },
                )
            }
        }
        if (sync != null && (broken || !sync.connected)) Button({
            runCatching { model.session.startSignIn(context, reconnect = true) }.onFailure { model.message = "Install a web browser to connect Gmail." }
        }) { Text("Connect Gmail") }
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(model.user?.name.orEmpty(), 40.dp)
            Column(Modifier.weight(1f).padding(start = 12.dp)) { Heading(model.user?.name ?: "Account", model.user?.email) }
        }
        OutlinedButton(model::signOut, shape = RoundedCornerShape(10.dp)) { Symbol(R.drawable.ic_logout, size = 17.dp); Spacer(Modifier.width(8.dp)); Text("Sign out") }
    }
    Text("Profile, past months and approval limits are on the website for now.", color = Muted, style = MaterialTheme.typography.bodySmall)
    if (model.user?.gmail == false) Row(verticalAlignment = Alignment.CenterVertically) {
        Symbol(R.drawable.ic_mail, size = 16.dp, tint = Muted)
        Text("Gmail sync · optional, by invitation", Modifier.weight(1f).padding(start = 8.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
        TextButton({}, enabled = false) { Text("Enable") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content,
        )
    }
