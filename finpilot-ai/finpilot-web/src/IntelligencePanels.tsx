import { useEffect, useRef, useState } from "react";
import { nextPage, runPages } from "./batchOperations";
import { PlusCircle, RefreshCw, ShieldCheck, Sparkles, Wallet } from "lucide-react";
import { api, AuthRequired, ApiError, money, human, dateLabel,
  type ManualExpenseInput, type HistoricalResult, type InvestmentDetail,
  type DebitMatch, type MerchantPreference, type RecoveryScope, type CommunitySettings, type CommunitySuggestion, type CommunityCandidate } from "./api";

const CATEGORIES = ["UNCATEGORIZED","GROCERIES","FOOD_AND_DINING","SHOPPING","FUEL","TRANSPORT","TRAVEL","ENTERTAINMENT","UTILITIES","HEALTHCARE","ELECTRONICS","EDUCATION","PERSONAL_CARE","OTHER"];
type Shared = { externalBusy: boolean; onBusy: (value:boolean)=>void; onAuthExpired: ()=>void };
const message = (err:unknown) => err instanceof ApiError ? err.message : "Request failed. Check the backend and try again.";
function nowIST() {
  const parts = new Intl.DateTimeFormat("en-CA",{timeZone:"Asia/Kolkata",year:"numeric",month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit",hourCycle:"h23"}).formatToParts(new Date());
  const p = (key:string) => parts.find(x=>x.type===key)?.value || "";
  return p("year")+"-"+p("month")+"-"+p("day")+"T"+p("hour")+":"+p("minute");
}
const localDate = (value:string) => value.replace("T"," ").slice(0,16);

export function ManualExpenseForm({externalBusy,onBusy,onAuthExpired,onClose,onSaved}: Shared & {
  onClose:()=>void; onSaved:(date:string,already:boolean)=>void
}) {
  const [requestId] = useState(()=>crypto.randomUUID());
  const [merchant,setMerchant] = useState("");
  const [amount,setAmount] = useState("");
  const [category,setCategory] = useState("UNCATEGORIZED");
  const [paymentMethod,setPaymentMethod] = useState("CASH");
  const [clock,setClock] = useState(nowIST);
  const [date,setDate] = useState(()=>nowIST().slice(0,10));
  const [time,setTime] = useState(()=>nowIST().slice(11,16));
  useEffect(()=>{
    const timer=window.setInterval(()=>setClock(nowIST()),15000);
    return ()=>window.clearInterval(timer);
  },[]);
  const today=clock.slice(0,10);
  const currentTime=clock.slice(11,16);
  const [busy,setBusy] = useState(false);
  const [error,setError] = useState("");
  const [duplicate,setDuplicate] = useState(false);
  const lock=useRef(false);
  const disabled=busy||externalBusy;
  async function save(allowPossibleDuplicate=false) {
    if(lock.current||disabled)return;
    const transactionDate=date+"T"+time;
    if(!merchant.trim()||!/^\d{1,13}(\.\d{1,2})?$/.test(amount)||Number(amount)<=0||!date||!time) {
      setError("Enter a merchant, positive amount, date and time.");return;
    }
    if(date<"1990-01-01"||transactionDate>nowIST()) {
      setError("Choose a date and time from the past or the current time (IST).");return;
    }
    lock.current=true; setBusy(true); onBusy(true); setError("");
    try {
      const input:ManualExpenseInput={requestId,merchant:merchant.trim(),amount,category,paymentMethod,
        transactionDate,allowPossibleDuplicate};
      const result=await api.addManualExpense(input);
      onSaved(transactionDate,result.alreadySaved);
    } catch(err) {
      if(err instanceof AuthRequired) onAuthExpired();
      else {
        setError(message(err));
        setDuplicate(err instanceof ApiError && err.status===409 && err.message.includes("POSSIBLE_DUPLICATE"));
      }
    } finally {lock.current=false;setBusy(false);onBusy(false);}
  }
  function clearWarning(){setDuplicate(false);setError("");}
  function changeDate(value:string) {
    clearWarning();
    const now=nowIST();
    if(value && (value>now.slice(0,10)||value<"1990-01-01")) {
      setError("Choose today or an earlier date (from 1 January 1990).");
      return;
    }
    setDate(value);
    if(value===now.slice(0,10)&&time>now.slice(11,16)) {
      setTime("");
      setError("Choose a time that has already occurred today.");
    }
  }
  function changeTime(value:string) {
    clearWarning();
    if(value && date && date+"T"+value>nowIST()) {
      setError("Future times are not allowed for today's date.");
      return;
    }
    setTime(value);
  }
  return <section className="panel connection-panel" style={{marginBottom:20}}>
    <div className="panel-heading"><div><h2>Add expense</h2><p>Record a cash or other expense not available from Gmail. INR only.</p></div><PlusCircle size={22}/></div>
    <form onSubmit={e=>{e.preventDefault();void save(false);}}>
      <fieldset className="review-form-grid" disabled={disabled} style={{margin:"18px 0"}}>
        <label>Merchant / description<input required maxLength={255} value={merchant} onChange={e=>{setMerchant(e.target.value);clearWarning();}} placeholder="e.g. Local grocery store"/></label>
        <label>Amount (INR)<input required type="number" min="0.01" step="0.01" max="9999999999999.99" value={amount} onChange={e=>{setAmount(e.target.value);clearWarning();}} placeholder="0.00"/></label>
        <label>Category<select value={category} onChange={e=>{setCategory(e.target.value);clearWarning();}}>{CATEGORIES.map(c=><option value={c} key={c}>{human(c)}</option>)}</select></label>
        <label>Payment method<select value={paymentMethod} onChange={e=>{setPaymentMethod(e.target.value);clearWarning();}}>
          {["CASH","UPI","CREDIT_CARD","DEBIT_CARD","BANK_TRANSFER","OTHER"].map(p=><option value={p} key={p}>{human(p)}</option>)}</select></label>
        <label>Expense date<input type="date" required min="1990-01-01" max={today} value={date} onChange={e=>changeDate(e.target.value)}/></label>
        <label>Expense time (IST)<input type="time" required step={60} max={date===today?currentTime:undefined} value={time} onChange={e=>changeTime(e.target.value)}/></label>
      </fieldset>
      <p className="connection-desc">This is a user-confirmed debit. It enters your ledger immediately and is reported in its transaction month.</p>
      {error&&<p className="inline-error" role="alert">{error}</p>}
      <div className="connection-actions" style={{marginTop:12}}>
        <button className="primary-button" disabled={disabled} type="submit">{busy?"Saving…":"Save expense"}</button>
        {duplicate&&<button className="secondary-button" disabled={disabled} type="button" onClick={()=>void save(true)}>Save as separate expense</button>}
        <button className="secondary-button" disabled={disabled} type="button" onClick={onClose}>Cancel</button>
      </div>
    </form>
  </section>;
}

export function HistoricalPanel({externalBusy,onBusy,onAuthExpired,onChecked}: Shared & {onChecked:()=>void}) {
  const [cursor,setCursor]=useState<number|null>(0);
  const [rows,setRows]=useState<HistoricalResult[]>([]);
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState("");
  const [scope,setScope]=useState<RecoveryScope>("AXIS_CARD");
  const emptyTotals = () => ({pages:0,scanned:0,importedForReview:0,duplicates:0,unsupported:0,failed:0});
  const [recoveryTotals,setRecoveryTotals]=useState(emptyTotals);
  const [recoveryCursor,setRecoveryCursor]=useState<string|null>(null);
  const [recoveryDone,setRecoveryDone]=useState(false);
  const [recoveryBusy,setRecoveryBusy]=useState(false);
  const [recoveryNotice,setRecoveryNotice]=useState("");
  const [historyNotice,setHistoryNotice]=useState("");
  const [historicalScanning,setHistoricalScanning]=useState(false);
  const [stopping,setStopping]=useState(false);
  const stop=useRef(false);
  const lock=useRef(false);
  const disabled=busy||externalBusy||recoveryBusy;
  function resetRecovery() {
    setRecoveryTotals(emptyTotals());setRecoveryCursor(null);setRecoveryDone(false);setRecoveryNotice("");setError("");
  }
  function requestStop() {stop.current=true;setStopping(true);}
  async function findMissed() {
    if(lock.current||disabled||recoveryDone)return;
    lock.current=true;stop.current=false;setStopping(false);setRecoveryBusy(true);onBusy(true);setError("");setRecoveryNotice("");
    try {
      const outcome=await runPages({
        start:recoveryCursor,
        request:token=>api.recoverMissedAlerts(scope,token),
        decide:page=>page.retryPage?{kind:"retry",message:"Some messages could not be retrieved. The incomplete page can be retried."}
          :!page.hasMore?{kind:"done"}
          :page.nextPageToken?{kind:"next",cursor:page.nextPageToken}
          :{kind:"pause",message:"Missing next page token. Restart the scan if needed."},
        onPage:page=>setRecoveryTotals(prev=>({pages:prev.pages+1,scanned:prev.scanned+page.scanned,
          importedForReview:prev.importedForReview+page.importedForReview,duplicates:prev.duplicates+page.duplicates,
          unsupported:prev.unsupported+page.unsupported,failed:prev.failed+page.failed})),
        onCursor:setRecoveryCursor,
        shouldStop:()=>stop.current,
      });
      setRecoveryDone(outcome.kind==="complete");setRecoveryNotice(outcome.message);
    }catch(err){if(err instanceof AuthRequired)onAuthExpired();else setError(message(err)+" Continue to retry the current page.");}
    finally{lock.current=false;setRecoveryBusy(false);setStopping(false);onBusy(false);onChecked();}
  }
  async function scan() {
    if(lock.current||disabled||cursor===null)return;
    lock.current=true;stop.current=false;setStopping(false);setBusy(true);setHistoricalScanning(true);onBusy(true);setError("");setHistoryNotice("");
    try {
      const outcome=await runPages({
        start:cursor,
        request:after=>api.analyzeHistory(after),
        decide:page=>nextPage(page.nextAfterId),
        onPage:page=>setRows(prev=>[...prev.filter(x=>!page.results.some(r=>r.id===x.id)),...page.results]),
        onCursor:setCursor,
        shouldStop:()=>stop.current,
      });
      setHistoryNotice(outcome.message);
    } catch(err) {
      if(err instanceof AuthRequired)onAuthExpired();else setError(message(err)+" Continue to retry the current batch.");
    } finally{lock.current=false;setBusy(false);setHistoricalScanning(false);setStopping(false);onBusy(false);onChecked();}
  }
  async function apply(row:HistoricalResult) {
    if(lock.current||disabled||!row.applyAvailable)return;
    if(!window.confirm("Apply only the suggested incomplete fields? This does not approve the transaction."))return;
    lock.current=true;setBusy(true);onBusy(true);setError("");
    try {
      await api.applyHistory(row.id,row.version);
      setRows(prev=>prev.map(x=>x.id===row.id?{...x,applyAvailable:false,checkStatus:"APPLIED"}:x));
      onChecked();
    }catch(err){if(err instanceof AuthRequired) onAuthExpired();else setError(message(err));}
    finally{lock.current=false;setBusy(false);onBusy(false);}
  }
  const verified=rows.filter(x=>x.sourceVerificationStatus==="VERIFIED_DKIM").length;
  const matched=rows.filter(x=>x.amountEvidenceStatus==="MATCHED").length;
  return <section className="panel connection-panel" style={{gridColumn:"1 / -1"}}>
    <div className="panel-heading"><div><h2>Reprocess &amp; verify historical transactions</h2><p>Check all existing Gmail records, including approved alerts for diagnostics.</p></div><ShieldCheck size={22}/></div>
    <p className="connection-desc">No duplicate imports, no changes to approved records, no checkpoint reset. Only incomplete pending fields can be applied after your confirmation. Keep Preview mode enabled to test signatures.</p>
    <div className="connection-actions">
      <button className="primary-button" disabled={disabled||cursor===null} onClick={()=>void scan()}><RefreshCw size={16} className={busy?"spin":""}/>{busy?"Checking…":cursor===null?"Scan complete":rows.length?"Continue historical check":"Check all historical transactions"}</button>
      {historicalScanning&&<button type="button" className="secondary-button" disabled={stopping} onClick={requestStop}>{stopping?"Stopping…":"Stop after current batch"}</button>}
      {cursor===null&&<button className="secondary-button" disabled={disabled} onClick={()=>{setCursor(0);setRows([]);setHistoryNotice("");}}>Scan again</button>}
    </div>
    {historyNotice&&<p className="connection-desc" role="status">{historyNotice}</p>}
    {historicalScanning&&<p className="connection-desc" role="status">Checked {rows.length} transactions. Keep this page open.</p>}
    <div className="review-edit">
      <div className="panel-heading"><div><h2>Find missed bank alerts</h2><p>Scan the past 90 days automatically. Recovered transactions require review; the Gmail checkpoint is unchanged.</p></div></div>
      <div className="review-form-grid" style={{alignItems:"end"}}>
        <label>Search scope
          <select value={scope} disabled={disabled||recoveryBusy} onChange={e=>{setScope(e.target.value as RecoveryScope);resetRecovery();}}>
            <option value="AXIS_CARD">Axis Bank card spending</option>
            <option value="ALL">All supported financial alerts</option>
          </select>
        </label>
        <div className="connection-actions" style={{marginTop:0}}>
          <button type="button" className="primary-button" disabled={disabled||recoveryDone} onClick={()=>void findMissed()}>
            {recoveryBusy?"Scanning…":recoveryDone?"Recovery complete":recoveryTotals.pages?"Continue recovery":"Find all missed alerts"}
          </button>
          {recoveryBusy&&<button type="button" className="secondary-button" disabled={stopping} onClick={requestStop}>{stopping?"Stopping…":"Stop after current page"}</button>}
          {!recoveryBusy&&recoveryTotals.pages>0&&<button type="button" className="secondary-button" disabled={disabled} onClick={resetRecovery}>Restart scan</button>}
        </div>
      </div>
      {recoveryTotals.pages>0&&<div className="run-metrics" aria-live="polite">
        <div><span>Page requests</span><strong>{recoveryTotals.pages}</strong></div>
        <div><span>Email checks (including retries)</span><strong>{recoveryTotals.scanned}</strong></div>
        <div><span>Recovered for review</span><strong>{recoveryTotals.importedForReview}</strong></div>
        <div><span>Duplicates skipped</span><strong>{recoveryTotals.duplicates}</strong></div>
        <div><span>Unsupported / failed attempts</span><strong>{recoveryTotals.unsupported} / {recoveryTotals.failed}</strong></div>
      </div>}
      {recoveryBusy&&<p className="connection-desc" role="status">Scanning all pages automatically. Keep this page open.</p>}
      {recoveryNotice&&<p className="connection-desc" role="status">{recoveryNotice}</p>}
      {!recoveryBusy&&recoveryTotals.importedForReview>0&&<p className="connection-desc">Open Review transactions to see the recovered alerts.</p>}
    </div>
    {error&&<p className="inline-error" role="alert">{error}</p>}
    {rows.length>0&&<><div className="run-metrics"><div><span>Checked</span><strong>{rows.length}</strong></div><div><span>Amount matched</span><strong>{matched}</strong></div><div><span>Signatures verified</span><strong>{verified}</strong></div></div>
      <div className="table-scroll"><table><thead><tr><th>Transaction</th><th>Check result</th><th>Suggested changes</th></tr></thead><tbody>{rows.map(r=><tr key={r.id}>
        <td>{r.merchant}<div className="muted">{money(r.amount)} · #{r.id} · {human(r.status)}</div></td>
        <td><strong>{human(r.checkStatus)}</strong><div>Amount: {human(r.amountEvidenceStatus)}</div><div>Signature: {human(r.sourceVerificationStatus)}</div></td>
        <td>{r.proposedMerchant&&<div>Merchant: {r.proposedMerchant}</div>}{r.proposedCategory&&<div>Category: {human(r.proposedCategory)}</div>}{r.proposedDate&&<div>Date/time: {dateLabel(r.proposedDate,true)}</div>}
          {r.applyAvailable?<button className="secondary-button" disabled={disabled} onClick={()=>void apply(r)}>Apply suggestions</button>:<small>{r.checkStatus==="APPLIED"?"Applied":"No changes applied"}</small>}</td>
      </tr>)}</tbody></table></div>
    </>}
  </section>;
}

export function LearningPanel({externalBusy,onBusy,onAuthExpired}:Shared) {
  const [rows,setRows]=useState<MerchantPreference[]|null>(null);
  const [merchant,setMerchant]=useState("");
  const [method,setMethod]=useState("CREDIT_CARD");
  const [answer,setAnswer]=useState<CommunitySuggestion|null>(null);
  const [settings,setSettings]=useState<CommunitySettings|null>(null);
  const [candidates,setCandidates]=useState<CommunityCandidate[]|null>(null);
  const [error,setError]=useState("");
  const [notice,setNotice]=useState("");
  const [busy,setBusy]=useState(false);
  const lock=useRef(false);
  const authCallback=useRef(onAuthExpired);
  authCallback.current=onAuthExpired;
  useEffect(()=>{
    const controller=new AbortController();
    api.communitySettings(controller.signal).then(value=>{
      if(!controller.signal.aborted)setSettings(value);
    }).catch(err=>{
      if(controller.signal.aborted)return;
      if(err instanceof AuthRequired)authCallback.current();
      else setError(message(err));
    });
    return ()=>controller.abort();
  },[]);

  async function run(action:()=>Promise<void>) {
    if(externalBusy||lock.current)return;
    lock.current=true;setBusy(true);onBusy(true);setError("");setNotice("");
    try { await action(); }
    catch(err){if(err instanceof AuthRequired)onAuthExpired();else setError(message(err));}
    finally{lock.current=false;setBusy(false);onBusy(false);}
  }
  const disabled=busy||externalBusy;
  async function toggle() {
    if(!settings||disabled)return;
    const enable=!settings.optedIn;
    if(!window.confirm(enable
      ?"Allow your future explicit category corrections for eligible registered card merchants to contribute to shared category suggestions? No transaction amounts or private recipients are shared."
      :"Disable community contributions and remove all of your existing community votes? Your private learned categories remain unchanged."))return;
    await run(async()=>{
      const next=await api.saveCommunitySettings(enable);
      setSettings(next);setCandidates(null);setAnswer(null);
      setNotice(next.optedIn?"Community contributions enabled.":"Community contributions disabled and your votes removed.");
    });
  }
  async function confirm(row:CommunityCandidate) {
    await run(async()=>{
      const saved=await api.confirmCommunityCategory(row.id,row.version);
      if(!saved)throw new ApiError("The category could not be contributed. Refresh and try again.");
      setNotice("Category confirmed. A merchant receives at most one vote from your account.");
      setCandidates(await api.communityCandidates());
    });
  }
  const sources:Record<CommunitySuggestion["source"],string>={
    PERSONAL:"Your personal preference",MASTER:"Curated merchant category",
    COMMUNITY:"Community suggestion",LOCAL_RULE:"Local rule",UNCATEGORIZED:"No eligible learned category"
  };
  return <section className="panel connection-panel" style={{gridColumn:"1 / -1"}}>
    <div className="panel-heading"><div><h2>Learned merchant categories</h2><p>Your own category choices always take precedence.</p></div><Sparkles size={20}/></div>
    <div className="connection-actions">
      <button className="secondary-button" disabled={disabled} onClick={()=>void run(async()=>setRows(await api.merchantPreferences()))}>Show personal rules</button>
    </div>
    {rows!==null&&<div className="table-scroll"><table><thead><tr><th>Merchant key</th><th>Your category</th></tr></thead><tbody>{rows.map(r=><tr key={r.merchant}><td>{r.merchant}</td><td>{human(r.category)}</td></tr>)}</tbody></table>{!rows.length&&<p>No personal rules yet. Save a merchant category to learn it.</p>}</div>}

    <div style={{borderTop:"1px solid var(--border)",marginTop:20,paddingTop:20}}>
      <div className="panel-heading"><div><h2>Community categorization</h2><p>Shared defaults for registered card merchants with sufficient agreement.</p></div>
        <span className="category-pill">{settings===null?"Not loaded":settings.optedIn?"Contributing":"Not contributing"}</span>
      </div>
      <p className="connection-desc">Contribution is optional. If enabled, changing a category on an eligible imported card transaction contributes one vote per merchant. Approving a transaction or receiving a suggestion does not vote. Disable participation at any time to remove your votes.</p>
      <div className="connection-actions">
        {settings===null
          ?<button className="secondary-button" disabled={disabled} onClick={()=>void run(async()=>setSettings(await api.communitySettings()))}>Load settings</button>
          :<button className={settings.optedIn?"secondary-button":"primary-button"} disabled={disabled} onClick={()=>void toggle()}>{settings.optedIn?"Disable contributions":"Enable contributions"}</button>}
        <button className="secondary-button" disabled={disabled} onClick={()=>void run(async()=>{
          const updated=await api.applySharedPending();
          setNotice(updated+" uncategorized pending transactions updated. Open Review transactions to check them.");
          setCandidates(null);
        })}>Apply learned defaults to pending</button>
      </div>
      <form className="review-form-grid" style={{marginTop:16,alignItems:"end"}} onSubmit={e=>{
        e.preventDefault();const value=merchant.trim();if(!value)return;
        setAnswer(null);void run(async()=>setAnswer(await api.communitySuggestion(value,method)));
      }}>
        <label>Test merchant<input value={merchant} maxLength={255} disabled={disabled} onChange={e=>{setMerchant(e.target.value);setAnswer(null);}} placeholder="Exact merchant name"/></label>
        <label>Payment method<select value={method} disabled={disabled} onChange={e=>{setMethod(e.target.value);setAnswer(null);}}>
          <option value="CREDIT_CARD">Credit Card</option><option value="DEBIT_CARD">Debit Card</option><option value="CARD">Card</option><option value="UPI">UPI</option><option value="OTHER">Other</option>
        </select></label>
        <div className="connection-actions" style={{marginTop:0}}><button className="primary-button" disabled={disabled||!merchant.trim()}>Test learned category</button></div>
      </form>
      {answer!==null&&<p role="status">Result: <strong>{human(answer.category)}</strong> · {sources[answer.source]||human(answer.source)}</p>}
      {settings?.optedIn&&<>
        <div className="connection-actions" style={{marginTop:16}}>
          <button className="secondary-button" disabled={disabled} onClick={()=>void run(async()=>setCandidates(await api.communityCandidates()))}>Show eligible categories to confirm</button>
        </div>
        {candidates!==null&&<div className="table-scroll"><table><thead><tr><th>Your pending merchant</th><th>Category</th><th>Contribution</th></tr></thead>
          <tbody>{candidates.map(r=><tr key={r.id}><td>{r.merchant}</td><td>{human(r.category)}</td><td>
            {r.contributed?<small>Confirmed</small>:<button className="secondary-button" disabled={disabled} onClick={()=>void confirm(r)}>Confirm category</button>}
          </td></tr>)}</tbody></table>
          {!candidates.length&&<p>No eligible categorized pending card alerts. Historical checks can register older matching alerts.</p>}
        </div>}
      </>}
      {notice&&<p className="connection-desc" role="status">{notice}</p>}
      {error&&<p className="inline-error" role="alert">{error}</p>}
    </div>
  </section>;
}

export function InvestmentsPage({month,externalBusy,onBusy,onAuthExpired}:Shared & {month:string}) {
  const [rows,setRows]=useState<InvestmentDetail[]>([]);
  const [cursor,setCursor]=useState<number|null>(0);
  const [checked,setChecked]=useState<{id:number;status:string}[]>([]);
  const [matches,setMatches]=useState<{notice:number;items:DebitMatch[]}|null>(null);
  const [error,setError]=useState("");
  const [loading,setLoading]=useState(true);
  const [busy,setBusy]=useState(false);
  const [revision,setRevision]=useState(0);
  const [scanning,setScanning]=useState(false);
  const [scanNotice,setScanNotice]=useState("");
  const [stopping,setStopping]=useState(false);
  const stop=useRef(false);
  const lock=useRef(false);
  const authRef=useRef(onAuthExpired);authRef.current=onAuthExpired;
  useEffect(()=>{
    const controller=new AbortController();setLoading(true);setError("");setMatches(null);
    api.investments(month,controller.signal).then(value=>{if(!controller.signal.aborted)setRows(value);}).catch(err=>{
      if(!controller.signal.aborted){if(err instanceof AuthRequired)authRef.current();else setError(message(err));}
    }).finally(()=>{if(!controller.signal.aborted)setLoading(false);});
    return ()=>controller.abort();
  },[month,revision]);
  const disabled=busy||externalBusy;
  async function run(action:()=>Promise<void>) {
    if(lock.current||disabled)return;
    lock.current=true;setBusy(true);onBusy(true);setError("");
    try{await action();}catch(err){if(err instanceof AuthRequired)onAuthExpired();else setError(message(err));}
    finally{lock.current=false;setBusy(false);onBusy(false);}
  }
  async function scan() {
    if(cursor===null||disabled||lock.current)return;
    stop.current=false;setStopping(false);setScanning(true);setScanNotice("");
    await run(async()=>{
      try{
        const outcome=await runPages({
          start:cursor,request:after=>api.analyzeInvestments(after),
          decide:page=>nextPage(page.nextAfterId),
          onPage:page=>setChecked(prev=>[...prev.filter(x=>!page.results.some(r=>r.id===x.id)),...page.results]),
          onCursor:setCursor,shouldStop:()=>stop.current,
        });
        setScanNotice(outcome.message);
      }catch(err){
        if(err instanceof AuthRequired)throw err;
        setScanNotice(message(err)+" Continue to retry the current batch.");
      }finally{setRevision(v=>v+1);}
    });
    setScanning(false);setStopping(false);
  }
  async function showMatches(id:number) {
    await run(async()=>setMatches({notice:id,items:await api.investmentMatches(id)}));
  }
  async function match(notice:number,transaction:DebitMatch) {
    if(!window.confirm("Confirm this is the same investment bank debit ("+money(transaction.amount)+")? It will be classified as an investment purchase, not a second expense. Verify against your bank and fund records."))return;
    await run(async()=>{await api.matchInvestment(notice,transaction.id);setMatches(null);setRevision(v=>v+1);});
  }
  let linked=rows.filter(r=>r.matchedTransactionId!=null);
  const linkedTotal=linked.reduce((total,r)=>total+Number(r.amount||0),0);
  return <>
    <section className="panel connection-panel">
      <div className="panel-heading"><div><h2>Investment confirmations</h2><p>Selected month · extracted notices are not holdings or verified cash movements.</p></div><Wallet size={22}/></div>
      <div className="run-metrics"><div><span>Notices shown</span><strong>{rows.length}</strong></div><div><span>Matched purchases</span><strong>{linked.length}</strong></div><div><span>Matched purchase amount</span><strong>{money(linkedTotal)}</strong></div></div>
      <p className="connection-desc">Extract all existing notices automatically. Read supported text PDFs locally; missing, encrypted or ambiguous documents remain unverified. Find new historical notices from Connections first.</p>
      <div className="connection-actions"><button className="primary-button" disabled={disabled||cursor===null} onClick={()=>void scan()}>{scanning?"Extracting…":cursor===null?"Extraction complete":checked.length?"Continue extraction":"Extract all investment details"}</button>
        {scanning&&<button className="secondary-button" disabled={stopping} onClick={()=>{stop.current=true;setStopping(true);}}>{stopping?"Stopping…":"Stop after current batch"}</button>}
        {cursor===null&&<button className="secondary-button" disabled={disabled} onClick={()=>{setCursor(0);setChecked([]);setScanNotice("");}}>Try another scan</button>}</div>
      {scanNotice&&<p className="connection-desc" role="status">{scanNotice}</p>}
      {checked.length>0&&<p role="status">Checked {checked.length} notices · {checked.filter(x=>x.status==="EXTRACTED").length} complete · {checked.filter(x=>x.status==="FAILED").length} failed.</p>}
      {error&&<p className="inline-error" role="alert">{error}</p>}
    </section>
    <section className="panel connection-panel">
      <div className="panel-heading"><h2>Investment details</h2><button className="secondary-button" disabled={disabled||loading} onClick={()=>setRevision(v=>v+1)}>Refresh</button></div>
      {loading?<p>Loading notices…</p>:rows.length===0?<p>No notices found in this month.</p>:<div className="table-scroll"><table>
        <thead><tr><th>Fund / scheme</th><th>Investment date</th><th>Amount</th><th>NAV / units</th><th>Reconciliation</th></tr></thead>
        <tbody>{rows.map(r=><tr key={r.id}>
          <td><strong>{r.institution}</strong><div>{r.schemeName||"Scheme not extracted"}</div><small>{human(r.noticeType)} · {human(r.extractionStatus||"NOT_CHECKED")}</small><div><small>{human(r.pdfStatus)}</small></div></td>
          <td>{r.transactionDate||"Not extracted"}<div className="muted">Received {dateLabel(r.receivedAt)}</div></td>
          <td>{r.amount===null?"—":money(r.amount)}</td><td>{r.nav??"—"} / {r.units??"—"}</td>
          <td>{r.matchedTransactionId!==null?<strong>Matched · #{r.matchedTransactionId}</strong>:r.extractionStatus==="EXTRACTED"&&["SIP","PURCHASE"].includes(r.noticeType)?<button className="secondary-button" disabled={disabled} onClick={()=>void showMatches(r.id)}>Find bank debit</button>:<small>Needs review</small>}</td>
        </tr>)}</tbody>
      </table></div>}
      {matches&&<div style={{marginTop:18}}><h3>Possible bank debits for notice #{matches.notice}</h3>
        <p>Exact amount, within two days of the extracted date. Choose only after verifying the fund and bank records.</p>
        {!matches.items.length&&<p>No eligible confirmed unmatched bank debit found. Approve the relevant bank alert first.</p>}
        {matches.items.map(t=><div className="connection-details" key={t.id}><div><strong>{t.merchant} · {money(t.amount)}</strong><span>{localDate(t.transactionDate)} IST · {human(t.category)}</span></div><button className="secondary-button" disabled={disabled} onClick={()=>void match(matches.notice,t)}>Confirm match</button></div>)}
        <button className="text-button" onClick={()=>setMatches(null)}>Close matches</button>
      </div>}
      <p className="footnote">This page totals linked bank debits only. Overview also includes other confirmed investment-category transactions. Confirmation emails never create a second debit.</p>
    </section>
  </>;
}
