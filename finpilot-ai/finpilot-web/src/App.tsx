import { useEffect, useState, type ReactNode } from "react";
import {
  Activity, ArrowDownLeft, ArrowRight, ArrowUpRight, BarChart3, Calendar,
  CheckCircle, ChevronRight, CircleAlert, Clock, Inbox, LayoutDashboard,
  List, LogOut, Mail, Menu, RefreshCw, Search, ShieldCheck, Wallet, X,
} from "lucide-react";
import {
  Bar, BarChart, CartesianGrid, Cell, Legend, Pie, PieChart,
  ResponsiveContainer, Tooltip, XAxis, YAxis,
} from "recharts";
import { api, ApiError, AuthRequired, dateLabel, googleLogin, human, money, monthLabel, monthNow,
  type Dashboard, type SyncRun, type Transaction, type User } from "./api";

import ReviewPage from "./ReviewPage";
import AutoApprovalPanel from "./AutoApprovalPanel";
import TransactionTime from "./TransactionTime";

type Page = "overview" | "transactions" | "review" | "connections";
type Auth = "checking" | "signedOut" | "signedIn" | "error";
type Notice = { kind: "success" | "warning" | "error"; message: string };
const COLORS = ["#007b64", "#67bfa8", "#e1a64a", "#627ee7", "#a68bb5", "#6c8192", "#b4c5bb", "#c9a297"];
const links = [
  { id: "overview" as const, label: "Overview", Icon: LayoutDashboard },
  { id: "transactions" as const, label: "Transactions", Icon: List },
  { id: "review" as const, label: "Review transactions", Icon: Inbox },
  { id: "connections" as const, label: "Connections", Icon: Mail },
];
const titles: Record<Page, string> = { overview: "Overview", transactions: "Transactions", review: "Review transactions", connections: "Connections" };

function Logo() {
  return <div className="brand"><span className="brand-icon"><Activity size={22} strokeWidth={2.7}/></span><span>fin<span className="brand-accent">pilot.</span></span></div>;
}

function Empty({ icon, title, text }: { icon: ReactNode; title: string; text: string }) {
  return <div className="empty"><div className="empty-icon">{icon}</div><strong>{title}</strong><p>{text}</p></div>;
}

function Status({ status, enabled }: { status: string; enabled: boolean }) {
  const good = enabled && status === "SUCCESS";
  const warn = enabled && ["PARTIAL", "FAILED", "RECONNECT_REQUIRED"].includes(status);
  return <span className={"status " + (good ? "status-good" : warn ? "status-warn" : "status-neutral")}>
    <span className="status-dot" />{!enabled ? "Not connected" : status === "SUCCESS" ? "Synced" : human(status)}
  </span>;
}

function NoticeBar({ notice, onClose }: { notice: Notice; onClose: () => void }) {
  return <div className={"notice notice-" + notice.kind} role={notice.kind === "error" ? "alert" : "status"}>
    {notice.kind === "success" ? <CheckCircle size={17}/> : <CircleAlert size={17}/>}
    <span>{notice.message}</span><button className="icon-button" onClick={onClose} aria-label="Dismiss message"><X size={17}/></button>
  </div>;
}

function Login({ auth, error, retry }: { auth: Auth; error: string; retry: () => void }) {
  return <div className="login-layout">
    <section className="login-visual">
      <Logo/>
      <div className="login-copy">
        <div className="login-symbol"><BarChart3 size={55} strokeWidth={1.5}/></div>
        <h1>Your money.<br/>In focus.</h1>
        <p>Bring supported transaction alerts into one clear, organized view.</p>
        <div className="login-feature"><ShieldCheck size={19}/> Read-only Gmail access</div>
        <div className="login-feature"><CheckCircle size={19}/> You review transactions before they count</div>
        <div className="login-feature"><Clock size={19}/> Optional background synchronization</div>
      </div>
      <span className="login-footer">FinPilot · Personal finance</span>
    </section>
    <section className="login-main"><div className="login-card">
      <Logo/>
      {auth === "checking" ? <><h2>Checking your session</h2><div className="loading-line"><RefreshCw className="spin" size={18}/> Connecting to FinPilot…</div></> :
        <><h2>Welcome to FinPilot</h2><p>Sign in to see your personal dashboard.</p>
        {auth === "error" && <div className="inline-error" role="alert">{error}<button className="text-button" onClick={retry}>Try again <ArrowRight size={15}/></button></div>}
        <button className="google-button" onClick={() => googleLogin()}><span className="google-g" aria-hidden="true">G</span> Continue with Google <ArrowRight size={18}/></button>
        <p className="small-note"><ShieldCheck size={16}/> Your bank credentials are never requested by FinPilot.</p>
        </>}
    </div></section>
  </div>;
}

function Metric({ label, value, detail, icon, tone = "normal" }: { label: string; value: string; detail: string; icon: ReactNode; tone?: "normal" | "positive" | "negative" }) {
  return <div className="metric panel"><div className="metric-top"><span>{label}</span><span className={"metric-icon " + tone}>{icon}</span></div>
    <div className={"metric-value " + (tone === "positive" ? "text-positive" : tone === "negative" ? "text-negative" : "")}>{value}</div>
    <div className="metric-detail">{detail}</div>
  </div>;
}

function Charts({ data }: { data: Dashboard }) {
  const trend = data.trend.map(row => ({ month: monthLabel(row.month, true), credits: Number(row.recordedCredits), expenses: Number(row.totalExpenses) }));
  const categories = data.categories.map(row => ({ name: human(row.category), value: Number(row.amount) })).filter(row => row.value > 0);
  const total = categories.reduce((sum, row) => sum + row.value, 0);
  const hasTrend = trend.some(row => row.credits !== 0 || row.expenses !== 0);
  return <div className="chart-grid">
    <section className="panel chart-panel"><div className="panel-heading"><div><h2>Monthly activity</h2><p>Recorded credits and non-transfer expenses · 6 months</p></div><BarChart3 size={20} className="muted"/></div>
      {hasTrend ? <div className="chart">
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={trend} margin={{ left: 5, right: 8, top: 10, bottom: 0 }} barCategoryGap="27%">
            <CartesianGrid vertical={false} stroke="#edf0ee" strokeDasharray="3 3"/>
            <XAxis dataKey="month" axisLine={false} tickLine={false} tick={{fontSize:12, fill:"#74817c"}}/>
            <YAxis tickFormatter={v => money(v, true)} axisLine={false} tickLine={false} tick={{fontSize:11, fill:"#74817c"}} width={58} allowDecimals={false}/>
            <Tooltip formatter={value => money(Number(value))} cursor={{fill:"#f0f4f1"}} contentStyle={{borderRadius:12,border:"1px solid #e3eae5"}}/>
            <Legend iconType="circle" iconSize={8}/>
            <Bar dataKey="credits" name="Credits" fill="#86c9b8" isAnimationActive={false} radius={[5,5,0,0]}/>
            <Bar dataKey="expenses" name="Expenses" fill="#087c65" isAnimationActive={false} radius={[5,5,0,0]}/>
          </BarChart>
        </ResponsiveContainer>
      </div> : <Empty icon={<BarChart3 size={26}/>} title="No recorded activity yet" text="Reviewed transactions will populate your monthly trends."/>}
    </section>
    <section className="panel chart-panel"><div className="panel-heading"><div><h2>Spending breakdown</h2><p>Excludes transfers and self-transfers</p></div><Wallet size={20} className="muted"/></div>
      {categories.length ? <>
      <div className="donut-wrap"><div className="donut">
        <ResponsiveContainer width="100%" height="100%">
          <PieChart><Pie data={categories} dataKey="value" nameKey="name" innerRadius="65%" outerRadius="92%" paddingAngle={2} stroke="none" isAnimationActive={false}>
            {categories.map((row,i) => <Cell key={row.name} fill={COLORS[i % COLORS.length]}/>)}
          </Pie><Tooltip formatter={value => money(Number(value))}/></PieChart>
        </ResponsiveContainer>
        <div className="donut-label"><span>Total spend</span><strong>{money(total, true)}</strong></div>
      </div></div>
      <div className="category-list">{categories.map((row,i) => <div className="category-row" key={row.name}>
        <span className="category-name"><i style={{background: COLORS[i % COLORS.length]}}/>{row.name}</span>
        <span className="category-value">{money(row.value)} <small>{(row.value/total*100).toFixed(0)}%</small></span>
      </div>)}</div></> : <Empty icon={<Wallet size={26}/>} title="No expenses to show" text="Approved non-transfer expenses will be grouped by category."/>}
    </section>
  </div>;
}

function TransactionTable({ rows, full = false, openAll }: { rows: Transaction[]; full?: boolean; openAll?: () => void }) {
  const [search, setSearch] = useState("");
  const [direction, setDirection] = useState("ALL");
  const filtered = rows.filter(row =>
    (!full || direction === "ALL" || direction === row.transactionType) &&
    (!full || [row.merchant, row.category || "", row.paymentMethod || ""].some(v => v.toLowerCase().includes(search.toLowerCase().trim())))
  );
  const items = full ? filtered : filtered.slice(0, 6);
  return <section className="panel transaction-panel">
    <div className="panel-heading"><div><h2>{full ? "Confirmed transactions" : "Recent transactions"}</h2><p>{full ? "Most recent 100 confirmed transactions for the selected month" : "Latest reviewed transactions in this month"}</p></div>
    {!full && <button className="text-button" onClick={openAll}>View all <ChevronRight size={16}/></button>}</div>
    {full && <div className="table-filters"><label className="search-field"><Search size={17}/><input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search merchant or category" aria-label="Search transactions"/></label>
      <select aria-label="Transaction direction" value={direction} onChange={e => setDirection(e.target.value)}><option value="ALL">All types</option><option value="DEBIT">Debits</option><option value="CREDIT">Credits</option></select></div>}
    {items.length === 0 ? <Empty icon={<Inbox size={28}/>} title={rows.length ? "No matching transactions" : "No confirmed transactions"} text={rows.length ? "Try a different search or filter." : "After a transaction is reviewed and confirmed, it appears here."}/> :
      <div className="table-scroll"><table><thead><tr><th>Merchant</th><th>Date</th><th>Category</th><th>Payment</th><th className="amount-cell">Amount</th></tr></thead>
        <tbody>{items.map(row => <tr key={row.id}>
          <td><div className="merchant"><span className={"merchant-icon " + (row.transactionType === "CREDIT" ? "credit" : "")}>{row.transactionType === "CREDIT" ? <ArrowDownLeft size={17}/> : <ArrowUpRight size={17}/>}</span><span><strong>{row.merchant}</strong><small>{human(row.source)}</small></span></div></td>
          <td className="nowrap"><TransactionTime date={row.transactionDate} source={row.transactionTimeSource} /></td><td><span className="category-pill">{human(row.category)}</span></td><td>{human(row.paymentMethod)}</td>
          <td className={"amount-cell amount " + (row.transactionType === "CREDIT" ? "text-positive" : "")}>{row.transactionType === "CREDIT" ? "+" : "−"}{money(row.amount)}</td>
        </tr>)}</tbody></table></div>}
  </section>;
}

function App() {
  const [auth, setAuth] = useState<Auth>("checking");
  const [user, setUser] = useState<User | null>(null);
  const [authError, setAuthError] = useState("");
  const [authAttempt, setAuthAttempt] = useState(0);
  const [page, setPage] = useState<Page>("overview");
  const [month, setMonth] = useState(monthNow);
  const [data, setData] = useState<Dashboard | null>(null);
  const [error, setError] = useState("");
  const [revision, setRevision] = useState(0);
  const [busyAction, setBusyAction] = useState<"sync" | "enable" | "disable" | "logout" | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [lastRun, setLastRun] = useState<SyncRun | null>(null);
  const [mobileOpen, setMobileOpen] = useState(false);
  const [reviewBusy, setReviewBusy] = useState(false);

  function endSession() { setReviewBusy(false); setPage("overview"); setUser(null); setData(null); setNotice(null); setLastRun(null); setMobileOpen(false); setAuth("signedOut"); }

  useEffect(() => {
    const controller = new AbortController();
    setAuth("checking"); setAuthError("");
    api.me(controller.signal).then(profile => {
      if (controller.signal.aborted) return;
      setUser(profile); setAuth("signedIn");
    }).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) { setUser(null); setAuth("signedOut"); }
      else { setAuthError(err instanceof ApiError ? err.message : "Could not reach the backend. Start Spring Boot on port 8080."); setAuth("error"); }
    });
    return () => controller.abort();
  }, [authAttempt]);

  useEffect(() => {
    if (auth !== "signedIn" || !user) return;
    const controller = new AbortController();
    setData(null); setError("");
    api.dashboard(month, controller.signal).then(value => {
      if (!controller.signal.aborted) setData(value);
    }).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) endSession();
      else setError(err instanceof ApiError ? err.message : "Could not load the dashboard. Check the backend and try again.");
    });
    return () => controller.abort();
  }, [auth, user, month, revision]);

  function navigate(next: Page) { if (reviewBusy) return; setPage(next); setMobileOpen(false); }

  async function action(kind: "sync" | "enable" | "disable" | "logout") {
    if (busyAction || reviewBusy) return;
    if (kind === "disable" && !window.confirm("Disable automatic Gmail synchronization? Confirmed transactions will be kept.")) return;
    setBusyAction(kind); setNotice(null);
    try {
      if (kind === "logout") { await api.logout(); endSession(); return; }
      if (kind === "sync") {
        const run = await api.syncNow(); setLastRun(run);
        const ok = run.status === "SUCCESS";
        setNotice({ kind: ok ? "success" : "warning", message: human(run.status) + " · " + run.importedForReview + " imported for review, " + run.duplicates + " duplicates skipped." });
      } else if (kind === "enable") {
        const status = await api.enableSync();
        setNotice({ kind: status.syncEnabled ? "success" : "warning", message: status.syncEnabled ? "Automatic synchronization enabled." : "The connection was not enabled." });
      } else {
        await api.disableSync(); setLastRun(null);
        setNotice({ kind: "success", message: "Automatic synchronization disabled." });
      }
      setRevision(value => value + 1);
    } catch (err) {
      if (err instanceof AuthRequired) endSession();
      else {
        const msg = err instanceof ApiError && err.status === 409 && kind === "enable"
          ? "Reconnect Google first to obtain offline authorization, then enable sync again."
          : err instanceof ApiError ? err.message : "Unable to complete the action. Please try again.";
        setNotice({ kind: "error", message: msg });
      }
    } finally { setBusyAction(null); }
  }

  if (auth !== "signedIn" || !user) return <Login auth={auth} error={authError} retry={() => setAuthAttempt(v => v + 1)}/>;

  const syncReady = !!data?.sync.syncEnabled && data.sync.lastSyncStatus !== "RECONNECT_REQUIRED";
  const initial = (user.name || user.email || "F").trim().charAt(0).toUpperCase();
  return <div className="app-shell">
    {mobileOpen && <button className="mobile-backdrop" onClick={() => setMobileOpen(false)} aria-label="Close navigation"/>}
    <aside className={"sidebar " + (mobileOpen ? "sidebar-open" : "")}>
      <div className="sidebar-brand"><Logo/><button className="icon-button sidebar-close" onClick={() => setMobileOpen(false)} aria-label="Close menu"><X size={22}/></button></div>
      <nav aria-label="Main navigation">{links.map(({id,label,Icon}) => <button key={id} className={"nav-link " + (page === id ? "active" : "")} disabled={reviewBusy} onClick={() => navigate(id)} aria-label={label} aria-current={page === id ? "page" : undefined}><Icon size={19}/><span>{label}</span>{id === "review" && !!data?.summary.pendingReviewCount && <span className="nav-count">{data.summary.pendingReviewCount}</span>}</button>)}</nav>
      <div className="sidebar-bottom"><div className="connection-mini"><div className="mini-top"><Mail size={17}/><strong>Gmail</strong></div><Status status={data?.sync.lastSyncStatus || "NEVER_RUN"} enabled={!!data?.sync.syncEnabled}/><button className="text-button" onClick={() => navigate("connections")}>Manage connection <ChevronRight size={14}/></button></div>
      <div className="profile"><span className="avatar">{initial}</span><div><strong>{user.name || "FinPilot user"}</strong><small title={user.email}>{user.email}</small></div><button className="icon-button logout" disabled={busyAction !== null || reviewBusy} onClick={() => action("logout")} aria-label="Sign out" title="Sign out"><LogOut size={19}/></button></div></div>
    </aside>
    <main className="workspace">
      <header className="topbar"><div className="flex items-center gap-3"><button className="icon-button mobile-menu" onClick={() => setMobileOpen(true)} aria-label="Open navigation"><Menu size={24}/></button><span className="breadcrumb">Workspace <ChevronRight size={14}/> <strong>{titles[page]}</strong></span></div><div className="topbar-right"><span className="desktop-status"><Status enabled={!!data?.sync.syncEnabled} status={data?.sync.lastSyncStatus || "NEVER_RUN"}/></span><span className="top-avatar">{initial}</span></div></header>
      <div className="content">
        <div className="page-heading"><div><p className="eyebrow">{page === "overview" ? "Your finances" : page === "transactions" ? "Activity" : page === "review" ? "Transaction imports" : "Account settings"}</p><h1>{page === "overview" ? "Hello, " + ((user.name || "").trim().split(/\s+/)[0] || "there") : titles[page]}</h1><p>{page === "overview" ? "Here’s your financial snapshot for " + monthLabel(month) + "." : page === "transactions" ? "Browse confirmed transactions from your selected month." : page === "review" ? "Review imported transactions before they enter your financial records." : "Manage the Gmail connection for your account."}</p></div>
        <div className="heading-actions">{page !== "connections" && page !== "review" && <label className="month-field"><Calendar size={17}/><input aria-label="Select report month" type="month" value={month} onChange={e => setMonth(e.target.value || monthNow())}/></label>}<button className="primary-button" disabled={!syncReady || !!busyAction || reviewBusy} onClick={() => action("sync")} title={!syncReady ? "Enable Gmail sync in Connections first" : "Sync supported transaction emails"}><RefreshCw className={busyAction === "sync" ? "spin" : ""} size={17}/>{busyAction === "sync" ? "Syncing…" : "Sync now"}</button></div></div>
        {notice && <NoticeBar notice={notice} onClose={() => setNotice(null)}/>}
        {page === "review" && <ReviewPage revision={revision} onChanged={() => setRevision(v => v+1)} onAuthExpired={endSession} onBusy={setReviewBusy} externalBusy={!!busyAction}/>}
        {page !== "review" && (error ? <div className="panel error-panel"><CircleAlert size={26}/><h2>Unable to load data</h2><p>{error}</p><button className="primary-button" onClick={() => setRevision(v => v+1)}>Try again</button></div> : !data ? <div role="status" className="loading-panel"><RefreshCw className="spin" size={20}/> Loading your dashboard…</div> : <>
          {page === "overview" && <>
            <div className="metrics-grid">
              <Metric label="Recorded credits" value={money(data.summary.recordedCredits)} detail="All confirmed credits" icon={<ArrowDownLeft size={20}/>} tone="positive"/>
              <Metric label="Total expenses" value={money(data.summary.totalExpenses)} detail="Excludes transfers" icon={<ArrowUpRight size={20}/>}/>
              <Metric label="Net cash flow" value={money(data.summary.netCashFlow)} detail="Recorded credits less debits" icon={<Activity size={20}/>} tone={Number(data.summary.netCashFlow) < 0 ? "negative" : "normal"}/>
              <Metric label="Awaiting review" value={String(data.summary.pendingReviewCount)} detail="Not included in totals" icon={<Inbox size={20}/>}/>
            </div>
            {data.summary.pendingReviewCount > 0 && <div className="review-notice"><span className="review-icon"><Inbox size={19}/></span><div><strong>{data.summary.pendingReviewCount} transactions waiting for review</strong><p>These amounts do not count toward the dashboard yet.</p></div><button className="secondary-button review-cta" onClick={() => navigate("review")}>Review now <ChevronRight size={16}/></button></div>}
            <Charts data={data}/>
            <section className="panel flow-panel"><div><h2>Transfers</h2><p>Shown separately from expenses.</p></div><div className="flow-values"><div><span>Transfers in</span><strong>{money(data.summary.transfersIn)}</strong></div><div><span>Transfers out</span><strong>{money(data.summary.transfersOut)}</strong></div><div><span>All recorded debits</span><strong>{money(data.summary.recordedDebits)}</strong></div></div></section>
            <TransactionTable rows={data.recent} openAll={() => navigate("transactions")}/>
            <p className="footnote"><CircleAlert size={15}/> Your dashboard reflects confirmed INR transactions only, not your complete bank balance or actual savings.</p>
          </>}
          {page === "transactions" && <TransactionTable rows={data.recent} full/>}
          {page === "connections" && <div className="connections-grid">
            <section className="panel connection-panel"><div className="panel-heading"><div className="connection-title"><span className="gmail-icon"><Mail size={27}/></span><div><h2>Google Gmail</h2><p>{user.email}</p></div></div><Status status={data.sync.lastSyncStatus} enabled={data.sync.syncEnabled}/></div>
              <p className="connection-desc">FinPilot reads supported bank transaction alerts when you enable synchronization. Imported transactions remain pending until reviewed.</p>
              <div className="connection-details"><div><span>Automatic sync</span><strong>{data.sync.syncEnabled ? "Enabled" : "Disabled"}</strong></div><div><span>Last successful sync</span><strong>{dateLabel(data.sync.lastSyncAt,true)}</strong></div><div><span>Connection enabled</span><strong>{dateLabel(data.sync.enabledAt,true)}</strong></div><div><span>Background authorization</span><strong>{data.sync.lastSyncStatus === "RECONNECT_REQUIRED" ? "Reconnect required" : data.sync.syncEnabled ? "Enabled" : "Not enabled"}</strong></div></div>
              {data.sync.lastSyncStatus === "RECONNECT_REQUIRED" && <p className="inline-error">Google authorization expired or was revoked. Reconnect, then enable synchronization again.</p>}
              <div className="connection-actions"><button className="secondary-button" disabled={!!busyAction || reviewBusy} onClick={() => googleLogin(true)}><RefreshCw size={16}/> Reconnect Google</button>
              {data.sync.syncEnabled && data.sync.lastSyncStatus !== "RECONNECT_REQUIRED" ? <button className="danger-button" disabled={!!busyAction || reviewBusy} onClick={() => action("disable")}>Disable automatic sync</button> : <button className="primary-button" disabled={!!busyAction || reviewBusy} onClick={() => action("enable")}>{busyAction === "enable" ? "Enabling…" : "Enable automatic sync"}</button>}
              {data.sync.syncEnabled && data.sync.lastSyncStatus === "RECONNECT_REQUIRED" && <button className="danger-button" disabled={!!busyAction || reviewBusy} onClick={() => action("disable")}>Disable sync</button>}</div>
            </section>
            <section className="panel connection-panel"><div className="panel-heading"><div><h2>Last manual run</h2><p>Results from this browser session</p></div><Clock size={20} className="muted"/></div>
              {lastRun ? <><Status enabled={true} status={lastRun.status}/><div className="run-metrics">{[["Scanned",lastRun.scanned],["Imported for review",lastRun.importedForReview],["Duplicates",lastRun.duplicates],["Unsupported",lastRun.unsupported],["Failed",lastRun.failed]].map(([label,value]) => <div key={label}><span>{label}</span><strong>{value}</strong></div>)}</div></> : <Empty icon={<RefreshCw size={25}/>} title="No manual run yet" text="Select Sync now to check matching transaction alerts."/>}
              <div className="secure-note"><ShieldCheck size={19}/><p>Your stored authorization is managed by the backend. OAuth credentials are never sent to this page.</p></div>
            </section>
            <AutoApprovalPanel onAuthExpired={endSession} onBusy={setReviewBusy} externalBusy={!!busyAction}/>
          </div>}
        </>)}
      </div>
    </main>
  </div>;
}

export default App;
