package com.spenyo.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset

private enum class Tab(val label: String, val icon: Int) {
    OVERVIEW("Overview", R.drawable.ic_dashboard), ALL_TIME("All time", R.drawable.ic_chart), ACTIVITY("Activity", R.drawable.ic_list),
    REVIEW("Review", R.drawable.ic_inbox), SETTINGS("Settings", R.drawable.ic_settings),
}

private val ROUND = RoundedCornerShape(12.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Spenyo(model: AppModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model.message) {
        model.message?.let { snackbar.showSnackbar(it, duration = SnackbarDuration.Short); if (model.message == it) model.message = null }
    }
    Account(model)
    if (!model.introduced) {
        Intro { model.introduce() }
        return
    }
    BarIcons(onDark = isSystemInDarkTheme())
    if (!model.welcomed) {
        Welcome(model, snackbar)
        return
    }
    var tab by rememberSaveable { mutableStateOf(Tab.OVERVIEW) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var profile by rememberSaveable { mutableStateOf(false) }
    var view by rememberSaveable { mutableStateOf(Part.ALL) }
    var search by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf("All") }
    fun go(to: Tab) { tab = to; adding = false }
    LaunchedEffect(model.reviewWanted) { if (model.reviewWanted) { go(Tab.REVIEW); model.reviewWanted = false } }
    if (profile) Sheet({ profile = false }) { Profile(model, { profile = false }) { profile = false; go(Tab.SETTINGS) } }
    BackHandler(adding || tab != Tab.OVERVIEW) { if (adding) adding = false else tab = Tab.OVERVIEW }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Logo() }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Card, scrolledContainerColor = Card),
                    actions = {
                        if (!adding && model.book != null) Button({ adding = true }, shape = ROUND, contentPadding = PaddingValues(horizontal = 14.dp)) {
                            Symbol(R.drawable.ic_plus, size = 18.dp); Spacer(Modifier.width(6.dp)); Text("Add")
                        }
                        IconButton({ profile = true }, Modifier.padding(horizontal = 6.dp).semantics { contentDescription = "Profile" }) { Face(36.dp) }
                    },
                )
                HorizontalDivider()
            }
        },
        bottomBar = {
            Column {
                HorizontalDivider()
                NavigationBar(containerColor = Card) {
                    Tab.entries.forEach { item ->
                        val count = if (item == Tab.REVIEW) model.waiting.size else 0
                        NavigationBarItem(
                            selected = !adding && tab == item, onClick = { go(item) }, label = { Text(item.label, maxLines = 1, fontSize = 11.sp) },
                            icon = { BadgedBox(badge = { if (count > 0) Badge { Text(if (count > 999) "999+" else "$count") } }) { Symbol(item.icon, size = 22.dp) } },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = Green, selectedTextColor = Green, indicatorColor = PaleGreen),
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        // Each page keeps its own scroll position.
        key(tab, adding) {
            LazyColumn(
                Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                model.problem?.let { problem -> item { Notice(problem, "You can also restore a backup in Settings.", "Try again", R.drawable.ic_shield) { model.load() } } }
                when {
                    model.book == null && tab != Tab.SETTINGS -> if (model.problem == null) item { Loading() }
                    adding -> addPayments(model) { go(Tab.REVIEW) }
                    tab == Tab.OVERVIEW -> overview(model, view, { view = it }, { adding = true }, { go(Tab.REVIEW) }, { go(Tab.SETTINGS) }) { go(Tab.ACTIVITY) }
                    tab == Tab.ALL_TIME -> allTime(model, view) { view = it }
                    tab == Tab.ACTIVITY -> activity(model, search, { search = it }, show) { show = it }
                    tab == Tab.REVIEW -> review(model)
                    else -> settings(model) { go(Tab.REVIEW) }
                }
            }
        }
    }
}

// First start

/** Asks for bank SMS and for the backup, one page each. Both can wait. */
@Composable
private fun Welcome(model: AppModel, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val sms = SmsReading.state
    val drive = DriveBackup.state
    val signedOut = remember { DriveBackup.signedOut(context) }
    var second by rememberSaveable { mutableStateOf(sms.on || signedOut || !SmsReading.possible(context)) }
    LaunchedEffect(sms.on) { if (sms.on) second = true }
    LaunchedEffect(second, drive.on, model.signingIn) { if (second && drive.on && !model.signingIn) model.welcome() }
    BackHandler(second && !sms.on && !signedOut && SmsReading.possible(context)) { second = false }
    val askForSms = rememberSmsPermission(model)
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Logo()
                Spacer(Modifier.height(18.dp))
                if (!second) IconTile(R.drawable.ic_message, PaleGreen, Green, 64.dp)
                if (!second) {
                    PageTitle("Set up Spenyo", "Read bank SMS", "Your payments are added by themselves.")
                    SMS_NOTICE.forEach { Text(it) }
                } else {
                    PageTitle("Your account", "Sign in with Google", "Your payments are ready the next time you sign in.")
                    Promise(R.drawable.ic_shield, "Safe", "Backed up to your own Google account.")
                    Promise(R.drawable.ic_check, "Secure", "Private to you. We never see your payments.")
                    Promise(R.drawable.ic_save, "Reliable", "Saves by itself when you are online.")
                    Text("New phone? Sign in with the same account.", Modifier.padding(top = 6.dp), fontWeight = FontWeight.SemiBold)
                }
            }
            Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                Button({ if (second) model.connectDrive() else askForSms() }, Modifier.fillMaxWidth().height(52.dp), enabled = !drive.busy && !model.signingIn, shape = ROUND) { Text(if (model.signingIn) "Getting your payments…" else if (second) "Continue with Google" else "Agree and continue") }
                TextButton({ if (second) model.welcome() else { SmsReading.offered(context); second = true } }, Modifier.fillMaxWidth().height(48.dp)) { Text(if (second) "Skip for now" else "Not now", color = Muted) }
            }
        }
    }
}

@Composable
private fun Promise(icon: Int, title: String, text: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    IconTile(icon, PaleGreen, Green, 40.dp)
    Column(Modifier.padding(start = 14.dp)) { Text(title, fontWeight = FontWeight.SemiBold); Small(text) }
}

// Overview and All time

@Composable
private fun ViewPicker(view: Part, change: (Part) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Part.entries.forEach { Choose(it.label, view == it) { change(it) } }
    }

@Composable
private fun Choose(label: String, selected: Boolean, pick: () -> Unit) = FilterChip(
    selected, pick, { Text(label, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
    colors = FilterChipDefaults.filterChipColors(containerColor = Card, selectedContainerColor = PaleGreen, selectedLabelColor = OnPaleGreen),
    border = FilterChipDefaults.filterChipBorder(true, selected, borderColor = Border, selectedBorderColor = Green, selectedBorderWidth = 1.dp),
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

@Composable
private fun Small(text: String, color: Color = Muted) = Text(text, color = color, style = MaterialTheme.typography.bodySmall)

private fun LazyListScope.overview(model: AppModel, view: Part, change: (Part) -> Unit, add: () -> Unit, openReview: () -> Unit, openSettings: () -> Unit, openAll: () -> Unit) {
    val data = model.overview ?: return
    item { PageTitle("Your finances", "Overview", "Here’s your financial snapshot for ${monthLabel(model.month)}.") }
    val drive = DriveBackup.state
    if (drive.otherFrom != null || drive.problem != null) item { Notice("Your backup needs you", drive.problem ?: "Google Drive has a backup from another phone.", "Open", R.drawable.ic_save, openSettings) }
    item { SmsOffer(model) }
    if (model.book?.payments.isNullOrEmpty()) {
        item {
            Panel {
                Empty(R.drawable.ic_file, "Start with your bank", "Add a PDF statement, a bank message or a payment by hand. Everything stays on this phone.")
                Button(add, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Add payments") }
            }
        }
        return
    }
    val sum = data.sum
    val waiting = model.waiting.size
    item { MonthPicker(model) }
    item { ViewPicker(view, change) }
    item {
        Cards(buildList {
            if (view.shows(Part.CREDITS)) add { Metric("Credits", money(sum.credits), "Excludes refunds and card bills", R.drawable.ic_arrow_in, it, good = true) }
            if (view.shows(Part.DEBITS)) add {
                Metric("Expenses", money(sum.expenses), if (sum.refunds > 0) "After ${money(sum.refunds)} in refunds" else "Excludes transfers, investments and card bills", R.drawable.ic_arrow_out, it)
            }
            if (view.shows(Part.INVESTMENTS)) add { Metric("Invested", money(sum.investments), "Confirmed bank debits", R.drawable.ic_wallet, it) }
            if (view == Part.ALL) add { Metric("Net cash flow", money(sum.net), "Credits less debits", R.drawable.ic_activity, it, bad = sum.net < 0) }
            else add { Metric("Awaiting review", "$waiting", "Not included in totals", R.drawable.ic_inbox, it) }
        })
    }
    if (waiting > 0) item { Notice("${plural(waiting, "transaction")} waiting for review", "Not counted in your dashboard yet.", "Review", R.drawable.ic_inbox, openReview) }
    item { Charts(data.all, data.trend, sum.categories, model.month, view) }
    if (view != Part.INVESTMENTS) item {
        Panel {
            Heading("Transfers and card bills", "Shown separately from expenses")
            if (view.shows(Part.CREDITS)) Amount("Transfers in", sum.transfersIn)
            if (view.shows(Part.DEBITS)) { Amount("Transfers out", sum.transfersOut); Amount("Card bills paid", sum.cardBills) }
        }
    }
    val recent = data.rows.filter { view == Part.ALL || view == partOf(it) }.take(5)
    if (recent.isNotEmpty()) item {
        var opened by remember { mutableStateOf<Payment?>(null) }
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Heading("Recent transactions") }
                TextButton(openAll) { Text("See all") }
            }
            recent.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                Box(Modifier.fillMaxWidth().clickable { opened = row }.padding(vertical = 10.dp)) { PaymentText(row) }
            }
        }
        opened?.let { row -> Sheet({ opened = null }) { ConfirmedActions(model, row) { opened = null } } }
    }
    item { Small("Based on confirmed INR transactions only, not your complete bank balance.") }
}

private fun partOf(row: Payment) = if (row.category.startsWith("INVESTMENT_")) Part.INVESTMENTS else if (row.credit) Part.CREDITS else Part.DEBITS

private fun LazyListScope.allTime(model: AppModel, view: Part, change: (Part) -> Unit) {
    item { PageTitle("Your finances", "All time", "Every confirmed transaction so far.") }
    val data = model.allTime
    if (data == null) {
        item { Panel { Empty(R.drawable.ic_inbox, "No confirmed transactions", "Approve transactions to build your history.") } }
        return
    }
    val sum = data.sum
    item { ViewPicker(view, change) }
    item {
        val active = data.trend.filter { it.expenses > 0 }
        // Paise do not matter in an average.
        val average = if (active.isEmpty()) 0L else (active.sumOf { it.expenses } / active.size + 50) / 100 * 100
        val highest = active.maxByOrNull { it.expenses }
        Cards(buildList {
            if (view.shows(Part.CREDITS)) add { Metric("Credits", money(sum.credits), "Excludes refunds and card bills", R.drawable.ic_arrow_in, it, good = true) }
            if (view.shows(Part.DEBITS)) add { Metric("Expenses", money(sum.expenses), "After refunds", R.drawable.ic_arrow_out, it) }
            if (view.shows(Part.INVESTMENTS)) add { Metric("Invested", money(sum.investments), "Confirmed bank debits", R.drawable.ic_wallet, it) }
            if (view.shows(Part.DEBITS)) add {
                Metric("Monthly average", money(average), highest?.let { top -> "Highest: ${money(top.expenses)} in ${monthLabel(top.month)}" } ?: "No spending yet", R.drawable.ic_calendar, it)
            }
        })
    }
    item { Charts(data.rows, data.trend, sum.categories, null, view) }
    if (view.shows(Part.DEBITS) && sum.merchants.isNotEmpty()) item {
        Panel {
            Heading("Where you spend the most", "Top merchants after refunds")
            sum.merchants.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(row.merchant)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(row.merchant, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Small(plural(row.count, "transaction"))
                    }
                    Text(money(row.amount), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    item { Small("${plural(data.rows.size, "confirmed transaction")}, ${monthLabel(data.first)} to ${monthLabel(data.last)}") }
}

@Composable
private fun Amount(label: String, value: Long) = Row(Modifier.padding(vertical = 5.dp)) {
    Text(label, Modifier.weight(1f), color = Muted)
    Text(money(value), fontWeight = FontWeight.SemiBold)
}

@Composable
private fun MonthPicker(model: AppModel) =
    Surface(Modifier.fillMaxWidth().height(48.dp), color = Card, shape = ROUND, border = BorderStroke(1.dp, Border)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.show(model.month.minusMonths(1)) }, Modifier.size(48.dp)) { Symbol(R.drawable.ic_left, "Previous month") }
            Text(
                "${shortMonth(model.month)} ${model.month.year}", Modifier.weight(1f).semantics { contentDescription = monthLabel(model.month) },
                textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
            IconButton({ model.show(model.month.plusMonths(1)) }, Modifier.size(48.dp), enabled = model.month < YearMonth.now(IST)) { Symbol(R.drawable.ic_right, "Next month") }
        }
    }

// Activity

private fun LazyListScope.activity(model: AppModel, search: String, changeSearch: (String) -> Unit, show: String, changeShow: (String) -> Unit) {
    val all = model.overview?.rows ?: return
    val words = search.trim()
    val rows = all.filter { row -> (show == "All" || row.credit == (show == "Credits")) && (row.merchant.contains(words, true) || human(row.category).contains(words, true)) }
    item {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PageTitle("Activity", "Transactions", "Tap one to edit it, delete it or move it back to Review.")
            MonthPicker(model)
            OutlinedTextField(
                search, changeSearch, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search store or category") }, shape = ROUND, leadingIcon = { Symbol(R.drawable.ic_search) },
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Card, focusedContainerColor = Card, unfocusedBorderColor = Border),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("All", "Debits", "Credits").forEach { Choose(it, show == it) { changeShow(it) } } }
        }
    }
    if (rows.isEmpty()) {
        item {
            Panel {
                Empty(R.drawable.ic_list, if (all.isEmpty()) "No transactions yet" else "Nothing matches", if (all.isEmpty()) "Approved transactions of this month appear here." else "Change your search or filter.")
            }
        }
        return
    }
    itemsIndexed(rows, key = { _, row -> row.id }) { _, row ->
        var opened by remember { mutableStateOf(false) }
        Surface({ opened = true }, color = Card, shape = ROUND, border = BorderStroke(1.dp, Line)) { Box(Modifier.fillMaxWidth().padding(14.dp)) { PaymentText(row) } }
        if (opened) Sheet({ opened = false }) { ConfirmedActions(model, row) { opened = false } }
    }
}

@Composable
private fun ConfirmedActions(model: AppModel, row: Payment, close: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    if (editing) {
        EditForm(row, model.saving, { editing = false }) { model.editApproved(row, it, close) }
        return
    }
    PaymentText(row)
    Small(listOf(human(row.method), row.source, if (row.automatic) "Approved automatically" else "", row.details).filter { it.isNotEmpty() }.joinToString(" · "))
    Spacer(Modifier.height(8.dp))
    if (deleting) {
        Text("Delete this transaction? It will not be counted any more.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ deleting = false }, enabled = !model.saving, shape = ROUND) { Text("Keep it") }
            Button({ model.delete(row, close) }, enabled = !model.saving, shape = ROUND, colors = ButtonDefaults.buttonColors(Red)) { Text("Delete") }
        }
        return
    }
    Button({ editing = true }, Modifier.fillMaxWidth().height(48.dp), enabled = !model.saving, shape = ROUND) { Text("Edit") }
    if (row.fromBank) OutlinedButton({ model.returnToReview(row, close) }, Modifier.fillMaxWidth().height(48.dp), enabled = !model.saving, shape = ROUND) { Text("Move back to Review") }
    TextButton({ deleting = true }, Modifier.fillMaxWidth(), enabled = !model.saving) { Text("Delete", color = Red) }
}

// Review

private fun LazyListScope.review(model: AppModel) {
    item { PageTitle("Transaction imports", "Review", "Give a store a category once. After that, Spenyo can approve its payments for you.") }
    val rows = model.waiting
    if (rows.isEmpty()) item { Panel { Empty(R.drawable.ic_check, "You're all caught up", "New payments appear here.") } }
    // Possible duplicates need an answer for each one.
    val ready = rows.filter { model.book?.duplicate(it) == null }
    if (ready.size > 1) item { ApproveAll(model, ready, rows.size - ready.size) }
    items(rows, key = { it.id }) { ReviewCard(model, it) }
}

@Composable
private fun ApproveAll(model: AppModel, rows: List<Payment>, left: Int) {
    var asking by remember { mutableStateOf(false) }
    Button({ asking = true }, Modifier.fillMaxWidth().height(48.dp), enabled = !model.saving, shape = ROUND) { Text("Approve all ${rows.size}") }
    if (asking) {
        val nameless = rows.count { it.category == Book.NONE }
        AlertDialog(
            onDismissRequest = { asking = false }, title = { Text("Approve ${rows.size} payments?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Amount("Money out", rows.filter { !it.credit }.sumOf { it.amount })
                    Amount("Money in", rows.filter { it.credit }.sumOf { it.amount })
                    if (nameless > 0) Text("$nameless ${if (nameless == 1) "has" else "have"} no category. You can set it later in Activity.")
                    if (left > 0) Text("${plural(left, "possible duplicate")} will stay here for you to check.")
                }
            },
            confirmButton = { TextButton({ asking = false; model.approveAll(rows) }) { Text("Approve all") } },
            dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ReviewCard(model: AppModel, row: Payment) = Panel {
    var editing by remember { mutableStateOf(false) }
    var rejecting by remember { mutableStateOf(false) }
    PaymentText(row)
    Small(listOf(human(row.method), row.source, row.details).filter { it.isNotEmpty() }.joinToString(" · "))
    val match = model.book?.duplicate(row)
    if (match != null) {
        Column(Modifier.fillMaxWidth().background(shade(0xFFFFF8EA, 0xFF332A17), RoundedCornerShape(10.dp)).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Symbol(R.drawable.ic_copy, size = 17.dp, tint = shade(0xFF8A5B16, 0xFFE5B567)); Spacer(Modifier.width(8.dp))
                Text("You may already have this payment", fontWeight = FontWeight.SemiBold)
            }
            Small("${match.merchant} · ${money(match.amount)} · ${dateLabel(match.at)} · ${match.source}", Ink)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ model.same(row) }, enabled = !model.saving, shape = ROUND) { Text("Same payment") }
            OutlinedButton({ model.different(row) }, enabled = !model.saving, shape = ROUND) { Text("Different payment") }
        }
    } else if (rejecting) {
        Text("Reject this? It will not be counted.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ rejecting = false }, enabled = !model.saving, shape = ROUND) { Text("Cancel") }
            Button({ model.reject(row) }, enabled = !model.saving, shape = ROUND, colors = ButtonDefaults.buttonColors(Red)) { Text("Reject") }
        }
    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ model.approve(row) }, Modifier.weight(1f), enabled = !model.saving, shape = ROUND) { Text("Approve") }
        OutlinedButton({ editing = true }, enabled = !model.saving, shape = ROUND) { Text("Edit") }
        TextButton({ rejecting = true }, enabled = !model.saving) { Text("Reject", color = Red) }
    }
    if (editing) Sheet({ editing = false }) { EditForm(row, model.saving, { editing = false }) { model.editWaiting(row, it) { editing = false } } }
}

/** Edits a payment, or adds one by hand when there is no row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditForm(row: Payment?, saving: Boolean, cancel: () -> Unit, save: (PaymentEdit) -> Unit) {
    var merchant by rememberSaveable { mutableStateOf(row?.merchant.orEmpty()) }
    var amount by rememberSaveable { mutableStateOf(row?.let { plainAmount(it.amount) }.orEmpty()) }
    var category by rememberSaveable { mutableStateOf(row?.category ?: Book.NONE) }
    var method by rememberSaveable { mutableStateOf(row?.method ?: "CASH") }
    var credit by rememberSaveable { mutableStateOf(row?.credit ?: false) }
    var at by rememberSaveable { mutableLongStateOf(row?.at ?: startOf(LocalDate.now(IST))) }
    var picking by remember { mutableStateOf(false) }
    val value = parseAmount(amount)
    val name = merchant.trim()

    Heading(if (row == null) "Add a payment" else "Edit payment")
    OutlinedTextField(
        merchant, { merchant = it.take(255) }, Modifier.fillMaxWidth(), label = { Text("Store or person") }, singleLine = true, isError = name.isEmpty() && row != null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
    )
    val wrong = value == null && (row != null || amount.isNotEmpty())
    OutlinedTextField(
        amount, { amount = it }, Modifier.fillMaxWidth(), label = { Text("Amount in ₹") }, singleLine = true, isError = wrong, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        supportingText = if (wrong) { { Text("Enter an amount such as 250 or 250.50") } } else null,
    )
    Choice("Category", category, CATEGORIES) { category = it }
    Choice("Payment method", method, METHODS) { method = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Choose("Money out", !credit) { credit = false }
        Choose("Money in", credit) { credit = true }
    }
    OutlinedButton({ picking = true }, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Date: ${dateLabel(at)}") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(cancel, enabled = !saving, shape = ROUND) { Text("Cancel") }
        Button({ if (value != null) save(PaymentEdit(name, value, category, at, credit, method)) }, enabled = !saving && value != null && name.isNotEmpty(), shape = ROUND) { Text("Save") }
    }
    if (picking) {
        // The calendar works with midnight in UTC.
        fun utc(day: LocalDate) = day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        val latest = utc(maxOf(LocalDate.now(IST), dayOf(at)))
        val picker = rememberDatePickerState(
            utc(dayOf(at)), yearRange = minOf(2000, dayOf(at).year)..maxOf(LocalDate.now(IST).year, dayOf(at).year),
            selectableDates = object : SelectableDates { override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= latest },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton({
                    picker.selectedDateMillis?.let { at = onDay(at, Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton({ picking = false }) { Text("Cancel") } },
        ) { DatePicker(picker) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Choice(label: String, value: T, options: List<T>, name: (T) -> String = { human("$it") }, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(
            name(value), {}, Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable), readOnly = true,
            singleLine = true, label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        ExposedDropdownMenu(open, { open = false }) { options.forEach { DropdownMenuItem({ Text(name(it)) }, { choose(it); open = false }) } }
    }
}

// Add payments

private fun LazyListScope.addPayments(model: AppModel, openReview: () -> Unit) {
    item { PageTitle("On this phone", "Add payments", "New payments go to Review first.") }
    addPanels(model, openReview)
}

private fun LazyListScope.addPanels(model: AppModel, openReview: () -> Unit) {
    item { MessagePanel(model, openReview) }
    item { StatementPanel(model, openReview) }
    item {
        var typing by rememberSaveable { mutableStateOf(false) }
        Panel {
            PanelTitle(R.drawable.ic_wallet, "By hand", "Cash, or anything your bank does not show")
            OutlinedButton({ typing = true }, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Add a payment") }
        }
        if (typing) Sheet({ typing = false }) { EditForm(null, model.saving, { typing = false }) { payment -> model.addByHand(payment) { typing = false } } }
    }
}

@Composable
private fun PanelTitle(icon: Int, title: String, detail: String) = Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconTile(icon, PaleGreen, Green, 40.dp)
    Column(Modifier.padding(start = 12.dp)) { Heading(title, detail) }
}

@Composable
private fun StatementPanel(model: AppModel, openReview: () -> Unit) = Panel {
    val file = model.file
    // Not saved with the screen, so a password is never written to the phone.
    var password by remember(file) { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { model.choose(it) }
    PanelTitle(R.drawable.ic_file, "PDF statement", "From your bank or credit card")
    Small("Download it from your bank’s app or email. Payments you already have are not added again. The file and its password are not kept.")
    val choose = { pick.launch(arrayOf("application/pdf")) }
    if (file == null) Button(choose, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Choose PDF") }
    else {
        OutlinedButton(choose, Modifier.fillMaxWidth().height(48.dp), enabled = !model.reading, shape = ROUND) { Text(file.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) }
        OutlinedTextField(
            password, { password = it }, Modifier.fillMaxWidth(), enabled = !model.reading, label = { Text("Password, if it has one") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { model.readStatement(password) }),
        )
        Button({ model.readStatement(password) }, Modifier.fillMaxWidth().height(48.dp), enabled = !model.reading, shape = ROUND) { Text(if (model.reading) "Reading statement…" else "Read statement") }
    }
    model.fileProblem?.let { Text(it, color = Red, fontWeight = FontWeight.Medium) }
    model.statement?.let { StatementOutcome(it.statement, it.added, minOf(it.added.waiting, model.waiting.size), openReview) }
}

@Composable
private fun StatementOutcome(statement: Statement, added: Imported, waiting: Int, openReview: () -> Unit) {
    var open by remember(statement) { mutableStateOf(false) }
    HorizontalDivider(Modifier.padding(vertical = 6.dp))
    Text(listOfNotNull(statement.bank ?: "Statement", if (statement.card) "card" else "account", statement.last4?.let { "ending $it" }).joinToString(" "), fontWeight = FontWeight.SemiBold)
    Small("${dateLabel(statement.from)} to ${dateLabel(statement.to)}")
    listOf("New, to review" to added.review, "Approved, known stores" to added.approved, "Possible duplicates" to added.possibleDuplicates, "Already recorded" to added.known).forEach { (label, count) ->
        Row { Text(label, Modifier.weight(1f), color = Muted); Text("$count", fontWeight = FontWeight.SemiBold) }
    }
    if (!statement.verified) Small("These payments do not add up to the printed totals. Compare the amounts with your statement before approving.", Red)
    if (statement.unread.isNotEmpty()) {
        TextButton({ open = !open }, contentPadding = PaddingValues(0.dp)) {
            Text("${plural(statement.unread.size, "row was", "rows were")} not added. ${if (open) "Hide" else "Show"}", color = Red, fontWeight = FontWeight.SemiBold)
        }
        if (open) {
            Small("The running balance did not confirm these. Check them in your statement, and the payment just before each one too. Add what is missing by hand.", Ink)
            statement.unread.forEach { Small("${dateLabel(it.day)}: ${it.text}") }
        }
    }
    if (waiting > 0) Button(openReview, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Review ${plural(waiting, "payment")}") }
}

/** Google wants this shown before Android asks for the permission. */
private val SMS_NOTICE = listOf(
    "Spenyo reads the SMS on this phone to find payment messages from your bank and add them for you, also when the app is closed.",
    "The messages never leave this phone, and their text is not kept. Personal messages and OTPs are skipped.",
    "Only the payment is saved: store or person, amount, date, UPI ID, reference number and account ending. If you turn on Google Drive backup, those payments are also saved in your own Drive.",
    "Android asks for the permission next, and for notifications, which tell you how many payments to review. You can turn both off at any time in Settings.",
)

/** Call the result after the user agreed to [SMS_NOTICE]. */
@Composable
private fun rememberSmsPermission(model: AppModel): () -> Unit {
    val context = LocalContext.current
    var blocked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (SmsReading.permitted(context)) model.turnSms(true) else {
            model.smsRefused()
            // After two refusals Android does not ask any more.
            val activity = context as? Activity
            blocked = activity != null && SmsReading.PERMISSIONS.none { activity.shouldShowRequestPermissionRationale(it) }
        }
    }
    if (blocked) AlertDialog(
        onDismissRequest = { blocked = false }, title = { Text("Allow SMS first") }, text = { Text("Open the phone's settings for Spenyo, tap Permissions, then SMS, and choose Allow. Then turn on bank SMS here again.") },
        confirmButton = { TextButton({ blocked = false; context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }) { Text("Open settings") } },
        dismissButton = { TextButton({ blocked = false }) { Text("Cancel") } },
    )
    return { if (SmsReading.permitted(context)) model.turnSms(true) else permission.launch(SmsReading.PERMISSIONS + if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()) }
}

@Composable
private fun NotifySwitch() {
    val context = LocalContext.current
    var blocked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) ReviewAlert.turn(context, true) else blocked = Build.VERSION.SDK_INT >= 33 && (context as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == false
    }
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Notify me")
            Small("When there are payments to review. Shows only how many.")
        }
        Switch(ReviewAlert.on, { on ->
            if (!on || ReviewAlert.allowed(context)) ReviewAlert.turn(context, on)
            else if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else blocked = true
        }, Modifier.semantics { contentDescription = "Notify me about payments to review" })
    }
    if (blocked) AlertDialog(
        onDismissRequest = { blocked = false }, title = { Text("Allow notifications first") }, text = { Text("Open the phone's settings for Spenyo and allow notifications. Then turn this on again.") },
        confirmButton = { TextButton({ blocked = false; context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text("Open settings") } },
        dismissButton = { TextButton({ blocked = false }) { Text("Cancel") } },
    )
}

/** Explains what is read before Android asks for the permission. Call the result to start. */
@Composable
private fun rememberSmsSwitch(model: AppModel): () -> Unit {
    val context = LocalContext.current
    val ask = rememberSmsPermission(model)
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, title = { Text("Read bank SMS?") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) { SMS_NOTICE.forEach { Text(it) } } },
        confirmButton = { TextButton({ asking = false; ask() }) { Text("Agree") } },
        dismissButton = { TextButton({ asking = false; SmsReading.offered(context) }) { Text("Not now") } },
    )
    return { if (SmsReading.permitted(context)) model.turnSms(true) else asking = true }
}

@Composable
private fun SmsOffer(model: AppModel) {
    val turnOn = rememberSmsSwitch(model)
    if (!SmsReading.state.on && !SmsReading.state.offered && SmsReading.possible(LocalContext.current)) Notice("Add payments by themselves", "Spenyo can read your bank SMS on this phone.", "Turn on", R.drawable.ic_message, turnOn)
}

@Composable
private fun MessagePanel(model: AppModel, openReview: () -> Unit) = Panel {
    val sms = SmsReading.state
    val turnOn = rememberSmsSwitch(model)
    var text by rememberSaveable { mutableStateOf("") }
    PanelTitle(R.drawable.ic_message, "Bank SMS", "Payments are added by themselves")
    if (SmsReading.possible(LocalContext.current)) {
        if (!sms.on) {
            Small("Spenyo finds the payment messages of your bank, also when the app is closed. Your messages stay on this phone.")
            Button(turnOn, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Turn on") }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Read automatically")
                    Small(if (sms.reading) "Checking…" else if (sms.checkedAt > 0) "Last checked ${dateLabel(sms.checkedAt, true)}" else "Not checked yet")
                }
                Switch(true, { model.turnSms(false) }, Modifier.semantics { contentDescription = "Read bank SMS automatically" })
            }
            NotifySwitch()
            OutlinedButton({ model.readSms(5) }, Modifier.fillMaxWidth().height(48.dp), enabled = !sms.reading, shape = ROUND) { Text("Read the last 6 months") }
            if (model.waiting.isNotEmpty()) Button(openReview, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Review ${plural(model.waiting.size, "payment")}") }
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text("Or paste one message", fontWeight = FontWeight.SemiBold)
    }
    OutlinedTextField(text, { text = it; model.pasted = null }, Modifier.fillMaxWidth(), placeholder = { Text("Paste a bank message") }, minLines = 2, maxLines = 6, shape = ROUND)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ model.paste(text.trim()) { text = "" } }, enabled = text.isNotBlank() && !model.saving, shape = ROUND) { Text("Add message") }
        if (text.isNotEmpty()) TextButton({ text = ""; model.pasted = null }) { Text("Clear") }
    }
    model.pasted?.let { Text(it.text, color = if (it.good) Good else Red, fontWeight = FontWeight.Medium) }
}

// Settings

private fun LazyListScope.settings(model: AppModel, openReview: () -> Unit) {
    item { PageTitle("Your app", "Settings", "Add payments, automatic approval and your backup.") }
    if (model.book != null) addPanels(model, openReview)
    item { KnownStores(model) }
    item { DrivePanel(model) }
    item { BackupPanel(model) }
    item { LookPanel() }
    item { Small("Statements and messages are read on this phone, and their text is not kept. Only the Google Drive backup uses the internet. Version ${BuildConfig.VERSION_NAME}") }
}

@Composable
private fun LookPanel() = Panel {
    val context = LocalContext.current
    val activity = LocalActivity.current
    PanelTitle(R.drawable.ic_moon, "Appearance", "Light or dark pages")
    val look = remember { Look.of(context) }
    // The page opens again in the new colours.
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Look.entries.forEach { Choose(it.label, look == it) { if (look != it) { Look.save(context, it); activity?.recreate() } } }
    }
}

@Composable
private fun KnownStores(model: AppModel) {
    val book = model.book ?: return
    Panel {
        PanelTitle(R.drawable.ic_check, "Known stores", "Skip Review for stores you gave a category")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Approve automatically", Modifier.weight(1f))
            Switch(book.approveKnownStores, { model.setKnownStores(it) }, Modifier.semantics { contentDescription = "Approve known stores automatically" })
        }
        if (book.approveKnownStores) Choice("Up to", book.approvalLimit, listOf(500_00L, 1000_00L, 2000_00L, 5000_00L, 10000_00L), ::money) { model.setLimit(it) }
    }
}

// Account

/** What signing in, restoring and signing out can show on any page. */
@Composable
private fun Account(model: AppModel) {
    val google = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { model.driveAnswered(it.data) }
    LaunchedEffect(model.driveScreen) { model.driveScreen?.let { model.driveScreen = null; google.launch(IntentSenderRequest.Builder(it.intentSender).build()) } }
    model.backup?.let { backup ->
        val now = model.book?.payments.orEmpty().count { it.status != Payment.Status.REJECTED }
        AlertDialog(
            onDismissRequest = { model.backup = null }, title = { Text("Restore this backup?") },
            text = { Text("It has ${plural(backup.payments.count { it.status != Payment.Status.REJECTED }, "payment")}. " + if (now > 0) "They replace the ${plural(now, "payment")} on this phone." else "") },
            confirmButton = { TextButton({ model.restore() }) { Text("Restore", color = if (now > 0) Red else Green) } },
            dismissButton = { TextButton({ model.backup = null }) { Text("Cancel") } },
        )
    }
    if (model.signingOut) AlertDialog(
        onDismissRequest = {}, confirmButton = {}, title = { Text("Signing out…") },
        text = { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp); Text("Saving your payments to your Google Drive.", Modifier.padding(start = 16.dp)) } },
    )
    model.signOutProblem?.let { problem ->
        AlertDialog(
            onDismissRequest = { model.signOutProblem = null }, title = { Text("Not signed out") },
            text = { Text("$problem\n\nNothing was removed. You can stay signed in and try later, or sign out and leave the payments on this phone.") },
            confirmButton = { TextButton({ model.signOutKeeping() }) { Text("Sign out anyway", color = Red) } },
            dismissButton = { TextButton({ model.signOutProblem = null }) { Text("Stay signed in") } },
        )
    }
}

/** The first letter of the user's name, or a person when nobody is signed in. */
@Composable
private fun Face(size: Dp) {
    val drive = DriveBackup.state
    val name = drive.name ?: drive.email
    if (drive.on && name != null) Avatar(name, size) else Box(Modifier.size(size).background(Tile, CircleShape), Alignment.Center) { Symbol(R.drawable.ic_user, size = size * .55f, tint = OnTile) }
}

@Composable
private fun Profile(model: AppModel, close: () -> Unit, openSettings: () -> Unit) {
    val drive = DriveBackup.state
    var leaving by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Face(56.dp)
        Column(Modifier.padding(start = 14.dp)) {
            Text(if (drive.on) drive.name ?: "Your account" else "Not signed in", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Small(if (drive.on) drive.email.orEmpty() else "Your payments are only on this phone.")
        }
    }
    if (!drive.on) {
        Text("Sign in to back up your payments to your own Google Drive, and to get them back on a new phone.")
        Button({ close(); model.connectDrive() }, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Sign in with Google") }
        return
    }
    if (drive.problem != null || drive.otherFrom != null) Notice("Your backup needs you", drive.problem ?: "Google Drive has a backup from another phone.", "Open", R.drawable.ic_save, openSettings)
    else Text(if (drive.busy) "Saving…" else if (drive.savedAt > 0) "Last saved ${dateLabel(drive.savedAt, true)}" else "Nothing saved yet")
    Button({ close(); model.saveToDrive() }, Modifier.fillMaxWidth().height(48.dp), enabled = !drive.busy, shape = ROUND) { Text("Back up now") }
    OutlinedButton({ leaving = true }, Modifier.fillMaxWidth().height(48.dp), enabled = !drive.busy, shape = ROUND) { Text("Sign out", color = Red) }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false }, title = { Text("Sign out?") },
        text = { Text("Spenyo first saves your payments to your Google Drive, then removes them from this phone. They come back when you sign in again.") },
        confirmButton = { TextButton({ leaving = false; close(); model.signOut() }) { Text("Sign out", color = Red) } },
        dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } },
    )
}

@Composable
private fun DrivePanel(model: AppModel) = Panel {
    val drive = DriveBackup.state
    PanelTitle(R.drawable.ic_shield, "Google Drive backup", if (drive.on) drive.email ?: "On" else "Free, and saved by itself")
    if (!drive.on) {
        Small("Spenyo keeps a copy of your payments in a hidden folder of your own Google Drive, so that a lost phone does not lose them. Statements, messages and passwords are never saved. Spenyo cannot see your other files.")
        Button({ model.connectDrive() }, Modifier.fillMaxWidth().height(48.dp), shape = ROUND) { Text("Sign in with Google") }
        return@Panel
    }
    Text(if (drive.busy) "Working…" else if (drive.savedAt > 0) "Last saved ${dateLabel(drive.savedAt, true)}" else "Nothing saved yet", fontWeight = FontWeight.SemiBold)
    drive.problem?.let {
        Text(it, color = Red)
        OutlinedButton({ model.connectDrive() }, enabled = !drive.busy, shape = ROUND) { Text("Connect again") }
    }
    if (drive.otherFrom != null) {
        val empty = model.book?.payments.isNullOrEmpty()
        var replacing by remember { mutableStateOf(false) }
        Text("Your Google Drive already has a backup, last saved ${dateLabel(drive.otherFrom, true)}. " + if (empty) "Restore it to continue on this phone." else "Nothing new is saved until you choose which one to keep.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ model.openDriveBackup() }, enabled = !drive.busy, shape = ROUND) { Text("Restore it") }
            if (!empty) OutlinedButton({ replacing = true }, enabled = !drive.busy, shape = ROUND) { Text("Keep this phone") }
        }
        if (replacing) AlertDialog(
            onDismissRequest = { replacing = false }, title = { Text("Replace the backup in Drive?") }, text = { Text("The payments in that backup will be gone. The ones on this phone will be saved instead.") },
            confirmButton = { TextButton({ replacing = false; model.saveToDrive(true) }) { Text("Replace", color = Red) } }, dismissButton = { TextButton({ replacing = false }) { Text("Cancel") } },
        )
    } else {
        Small("Changes are saved by themselves, usually within a few minutes when there is internet.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ model.saveToDrive() }, enabled = !drive.busy, shape = ROUND) { Text("Back up now") }
            OutlinedButton({ model.openDriveBackup() }, enabled = !drive.busy, shape = ROUND) { Text("Restore") }
        }
    }
}

@Composable
private fun BackupPanel(model: AppModel) = Panel {
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { model.saveBackup(it) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { model.openBackup(it) }
    PanelTitle(R.drawable.ic_save, "Backup file", "A copy you keep yourself")
    Small("You choose where to save it each time. The file is not encrypted, so keep it somewhere private.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ create.launch("Spenyo ${LocalDate.now(IST)}.json") }, enabled = !model.book?.payments.isNullOrEmpty(), shape = ROUND) { Text("Save file") }
        // Some file apps do not know the type of the file.
        OutlinedButton({ open.launch(arrayOf("*/*")) }, shape = ROUND) { Text("Open file") }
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
