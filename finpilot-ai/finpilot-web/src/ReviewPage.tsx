import { useEffect, useRef, useState } from "react";
import { nextPage, runPages, runApprovalBatch, type ApprovalProgress } from "./batchOperations";
import { ArrowDownLeft, ArrowUpRight, Check, CheckCircle, CircleAlert, Copy, Inbox, Pencil, RefreshCw, Search, Sparkles, X } from "lucide-react";
import { api, ApiError, AuthRequired, dateLabel, human, money, sourceNames,
  type PendingTransaction, type PendingTransactionEdit, type ReviewDetail } from "./api";

import TransactionTime from "./TransactionTime";
import TransactionEditForm from "./TransactionEditForm";

const isReviewable = (row: PendingTransaction) => row.synthetic === false && row.status === "REVIEW_REQUIRED";

function DuplicateNotice({ row, detail, disabled, decide }: {
  row: PendingTransaction; detail?: ReviewDetail; disabled: boolean; decide: (same: boolean) => void;
}) {
  const other = detail?.duplicate;
  if (!other) return null;
  return <div className="duplicate-notice" role="group" aria-label={"Possible duplicate of " + other.merchant}>
    <Copy size={18}/>
    <div><strong>You may already have this payment</strong>
      <p>{other.merchant} · {money(other.amount)} · {dateLabel(other.transactionDate, true)} · {sourceNames(other.source)} · {other.confirmed ? "Confirmed" : "Also waiting for review"}</p></div>
    <button className="secondary-button" disabled={disabled} aria-label={"Same payment: " + row.merchant} onClick={() => decide(true)}>Same payment</button>
    <button className="secondary-button" disabled={disabled} aria-label={"Different payment: " + row.merchant} onClick={() => decide(false)}>Different payment</button>
  </div>;
}

export default function ReviewPage({ gmail, revision, onChanged, onAuthExpired, onBusy, externalBusy }: {
  gmail: boolean; revision: number; onChanged: () => void; onAuthExpired: () => void;
  onBusy: (value: boolean) => void; externalBusy: boolean;
}) {
  const [rows, setRows] = useState<PendingTransaction[] | null>(null);
  const [details, setDetails] = useState<Map<number, ReviewDetail>>(new Map());
  const [loadError, setLoadError] = useState("");
  const [message, setMessage] = useState<{ kind: "success" | "error"; text: string } | null>(null);
  const [search, setSearch] = useState("");
  const [filter, setFilter] = useState("ALL");
  const [direction, setDirection] = useState("ALL");
  const [editing, setEditing] = useState<number | null>(null);
  const [confirmation, setConfirmation] = useState<{ id: number; version: number; kind: "approve" | "reject" } | null>(null);
  const [busyId, setBusyId] = useState<number | null>(null);
  const [recoveryBusy, setRecoveryBusy] = useState(false);
  const [bulkConfirm,setBulkConfirm]=useState<PendingTransaction[]|null>(null);
  const [bulkBusy,setBulkBusy]=useState(false);
  const [bulkProgress,setBulkProgress]=useState<ApprovalProgress|null>(null);
  const [bulkErrors,setBulkErrors]=useState<string[]>([]);
  const [stopping,setStopping]=useState(false);
  const stop=useRef(false);
  const [repairProgress,setRepairProgress]=useState({scanned:0,updated:0,unchanged:0,conflicts:0,unsupported:0,failed:0,timingUpdated:0,merchantsUpdated:0,categoriesUpdated:0});
  const requestStop=()=>{stop.current=true;setStopping(true);};
  const [recoverConfirm, setRecoverConfirm] = useState(false);
  const [nextRecoveryAfterId, setNextRecoveryAfterId] = useState<number | null>(null);
  const lock = useRef(false);
  const [reload, setReload] = useState(0);
  // Categories before the last save, to report what it changed on other rows.
  const beforeSave = useRef<{ id: number; category: string; categories: Map<number, string> } | null>(null);
  const authCallback = useRef(onAuthExpired);
  authCallback.current = onAuthExpired;

  useEffect(() => {
    const controller = new AbortController();
    // Keep the list on screen while refreshing, so saving does not lose your place.
    setLoadError(""); setConfirmation(null); setEditing(null); setRecoverConfirm(false); setBulkConfirm(null);
    Promise.all([api.pending(controller.signal), api.reviewDetails(controller.signal)]).then(([result, extra]) => {
      if (controller.signal.aborted) return;
      setDetails(new Map(extra.map(item => [item.pendingId, item])));
      setRows(result.filter(isReviewable));
      const before = beforeSave.current;
      beforeSave.current = null;
      if (!before) return;
      const updated = result.filter(row => row.id !== before.id && row.category === before.category
        && before.categories.has(row.id) && before.categories.get(row.id) !== row.category).length;
      if (updated) setMessage({ kind: "success", text: "Saved. " + human(before.category) + " was also set on " + updated + " other waiting " + (updated === 1 ? "payment" : "payments") + " with the same name." });
    }).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) authCallback.current();
      else setLoadError(err instanceof ApiError ? err.message : "Could not load pending transactions. Try again.");
    });
    return () => controller.abort();
  }, [revision, reload]);

  async function perform(row: PendingTransaction, kind: "approve" | "reject" | "edit", body?: PendingTransactionEdit) {
    if (lock.current || externalBusy || recoverConfirm || bulkConfirm || !isReviewable(row)) return;
    // The inline confirmation is tied to this exact row and version.
    if (kind !== "edit" && (!confirmation || confirmation.id !== row.id ||
        confirmation.version !== row.version || confirmation.kind !== kind)) return;
    if (kind === "edit" && !body) return;
    setConfirmation(null);
    lock.current = true; onBusy(true); setBusyId(row.id); setMessage(null);
    try {
      if (kind === "edit" && body) {
        const categories = new Map((rows ?? []).map(item => [item.id, item.category]));
        const result = await api.editPending(row.id, body);
        beforeSave.current = { id: row.id, category: result.category, categories };
        setRows(previous => previous?.map(item => item.id === result.id ? result : item).filter(isReviewable) ?? null);
        setMessage({kind:"success",text:"Transaction updated. Review it again before approving."});
        setEditing(null);
      } else if (kind === "approve") {
        const categories = new Map((rows ?? []).map(item => [item.id, item.category]));
        const result = await api.approvePending(row.id, row.version);
        beforeSave.current = { id: row.id, category: row.category, categories };
        if (result.status !== "APPROVED" || result.synthetic !== false) throw new ApiError("Unexpected approval response. Refresh to check the latest status.");
        setRows(previous => previous?.filter(item => item.id !== row.id) ?? null);
        setMessage({kind:"success",text:"Transaction approved and added to your ledger."});
      } else if (kind === "reject") {
        const result = await api.rejectPending(row.id, row.version);
        if (result.status !== "REJECTED" || result.synthetic !== false) throw new ApiError("Unexpected rejection response. Refresh to check the latest status.");
        setRows(previous => previous?.filter(item => item.id !== row.id) ?? null);
        setMessage({kind:"success",text:"Transaction rejected."});
      }
      onChanged();
    } catch (err) {
      if (err instanceof AuthRequired) onAuthExpired();
      else {
        const conflict = err instanceof ApiError && err.status === 409;
        setMessage({kind:"error",text:err instanceof ApiError ? err.message + (conflict ? " The list has been refreshed; check the new details before trying again." : "") : "Review could not be confirmed. Refresh before retrying."});
        if (conflict) { setEditing(null); setReload(v => v + 1); onChanged(); }
      }
    } finally { lock.current = false; setBusyId(null); onBusy(false); }
  }

  async function resolveDuplicate(row: PendingTransaction, same: boolean) {
    if (lock.current || blocked || editing !== null || confirmation !== null) return;
    lock.current = true; onBusy(true); setBusyId(row.id); setMessage(null);
    let authExpired = false;
    try {
      await (same ? api.mergeDuplicate(row.id, row.version) : api.keepSeparate(row.id, row.version));
      setMessage({kind:"success",text:same ? "Combined into one payment." : "Kept as two different payments. You can approve both."});
    } catch (err) {
      if (err instanceof AuthRequired) { authExpired = true; onAuthExpired(); }
      else setMessage({kind:"error",text:err instanceof ApiError ? err.message : "Could not save your choice. Try again."});
    } finally {
      lock.current = false; setBusyId(null); onBusy(false);
      if (!authExpired) onChanged();
    }
  }

  // One explicit confirmation approves only the IDs and versions in its snapshot.
  // Existing server approval, owner, version and duplicate checks are unchanged.
  async function approveBatch() {
    if(lock.current||externalBusy||editing!==null||confirmation!==null||recoverConfirm||!bulkConfirm?.length)return;
    const snapshot=bulkConfirm.filter(isReviewable);
    if(!snapshot.length)return;
    setBulkConfirm(null);lock.current=true;stop.current=false;setStopping(false);setBulkBusy(true);onBusy(true);setMessage(null);setBulkErrors([]);
    let authExpired=false;
    const failures:string[]=[];
    setBulkProgress({total:snapshot.length,processed:0,approved:0,skipped:0,failed:0});
    try{
      const result=await runApprovalBatch({
        items:snapshot,shouldStop:()=>stop.current,
        attempt:async row=>{
          try{
            const response=await api.approvePending(row.id,row.version);
            if(response.status!=="APPROVED"||response.synthetic!==false||response.pendingTransactionId!==row.id||response.approvedTransactionId==null){
              throw new ApiError("Unexpected approval response. Refresh before retrying.");
            }
            return {kind:"approved"};
          }catch(err){
            if(err instanceof AuthRequired)return {kind:"auth",message:"Session expired. Sign in again and review the remaining transactions."};
            if(err instanceof ApiError&&[400,404,409,422].includes(err.status))return {kind:"skipped",message:err.message};
            return {kind:"failed",message:err instanceof ApiError?err.message:"Approval response unavailable."};
          }
        },
        onResult:(row,outcome,progress)=>{
          setBulkProgress(progress);
          if(outcome.kind==="approved")setRows(prev=>prev?.filter(item=>item.id!==row.id)??null);
          else if(outcome.kind!=="auth"){
            failures.push("#"+row.id+" · "+row.merchant+": "+outcome.message);
            setBulkErrors([...failures]);
          }
        }
      });
      authExpired=result.authExpired;
      if(!authExpired){
        const totals=result.approved+" approved · "+result.skipped+" skipped · "+result.failed+" uncertain/failed · "+result.remaining+" not attempted.";
        const halt=result.haltMessage?" Stopped after an unexpected response. Check the refreshed list before retrying; the last request may have committed."
          :result.stopped?" Stopped after the last completed request."
          :result.skipped?" Skipped records were not force-approved.":" The dashboard will refresh automatically.";
        setMessage({kind:!result.haltMessage&&!result.skipped&&!result.failed&&result.remaining===0?"success":"error",text:totals+halt});
      }
    }catch(err){
      setMessage({kind:"error",text:"Bulk approval interrupted. The dashboard and review list will refresh; check the latest status before retrying."});
    }finally{
      lock.current=false;setBulkBusy(false);setStopping(false);onBusy(false);
      if(authExpired)onAuthExpired();else onChanged();
    }
  }

  async function recoverDetails() {
    if (lock.current || externalBusy || editing !== null || confirmation !== null || bulkConfirm || !recoverConfirm) return;
    lock.current=true;stop.current=false;setStopping(false);setRecoverConfirm(false);setRecoveryBusy(true);onBusy(true);setMessage(null);
    const totals={scanned:0,updated:0,unchanged:0,conflicts:0,unsupported:0,failed:0,timingUpdated:0,merchantsUpdated:0,categoriesUpdated:0};
    setRepairProgress({...totals});
    let authExpired=false;
    try {
      const outcome=await runPages({
        start:nextRecoveryAfterId??0,
        request:after=>api.recoverPending(after),
        decide:page=>page.status==="RECONNECT_REQUIRED"
          ?{kind:"pause",message:"Reconnect Google in Connections, then continue."}
          :nextPage(page.nextAfterId),
        onPage:page=>{
          for(const key of Object.keys(totals) as (keyof typeof totals)[])totals[key]+=page[key];
          setRepairProgress({...totals});
        },
        onCursor:setNextRecoveryAfterId,
        shouldStop:()=>stop.current,
      });
      const summary=totals.scanned+" checked · "+totals.updated+" improved · "+totals.unchanged+" unchanged · "+totals.conflicts+" conflicts · "+totals.unsupported+" unsupported · "+totals.failed+" failed.";
      setMessage({kind:outcome.kind==="complete"&&!totals.failed&&!totals.conflicts?"success":"error",text:summary+" "+outcome.message+" No transactions were approved."});
    }catch(err){
      if(err instanceof AuthRequired){authExpired=true;onAuthExpired();}
      else setMessage({kind:"error",text:(err instanceof ApiError?err.message:"Recovery request failed.")+" Continue from the current batch. Previously saved changes are preserved."});
    }finally{
      lock.current=false;setRecoveryBusy(false);setStopping(false);onBusy(false);
      if(!authExpired)onChanged();
    }
  }

  const blocked = busyId !== null || externalBusy || recoveryBusy || recoverConfirm || bulkBusy || bulkConfirm !== null;
  const filtered = (rows ?? []).filter(row =>
    (filter === "ALL" || filter === row.extractionMethod) &&
    (direction === "ALL" || direction === row.transactionType) &&
    [row.merchant, row.category, row.paymentMethod].some(value => (value || "").toLowerCase().includes(search.trim().toLowerCase()))
  );
  const duplicateOf = (row: PendingTransaction) => details.get(row.id)?.duplicate ?? null;
  // Possible duplicates need an individual decision, so bulk approval leaves them out.
  const approvable = filtered.filter(row => !duplicateOf(row));
  const methods = [...new Set((rows ?? []).map(row => row.extractionMethod))];
  const allVisible=approvable.length===(rows?.length??0);
  const bulkDebit=(bulkConfirm??[]).filter(row=>row.transactionType==="DEBIT").reduce((sum,row)=>sum+Number(row.amount),0);
  const bulkCredit=(bulkConfirm??[]).filter(row=>row.transactionType==="CREDIT").reduce((sum,row)=>sum+Number(row.amount),0);
  const bulkUnknown=(bulkConfirm??[]).filter(row=>!row.category||row.category==="UNCATEGORIZED"||/^UNKNOWN(?: MERCHANT)?$/i.test(row.merchant)).length;
  return <section className="panel review-panel">
    <div className="panel-heading"><div><h2>Awaiting your review {rows !== null && <span className="review-count">{rows.length}</span>}</h2><p>Review a store once and give it a category. After that, FinPilot approves its payments for you, up to your limit in Connections.</p></div><div className="heading-actions">
      <button className="primary-button" disabled={blocked||editing!==null||confirmation!==null||!approvable.length} onClick={()=>setBulkConfirm([...approvable])}><CheckCircle size={16}/>{allVisible?"Approve all":"Approve matching"} ({approvable.length})</button>
      {gmail && <button className="primary-button" disabled={blocked || editing !== null || confirmation !== null || !rows?.length} onClick={() => setRecoverConfirm(true)}><Sparkles size={16}/>{recoveryBusy ? "Improving…" : nextRecoveryAfterId !== null ? "Continue improvement" : "Improve all transaction details"}</button>}
      <button className="secondary-button" disabled={blocked || editing !== null} title={editing !== null ? "Save or cancel your edits first" : "Refresh pending transactions"} onClick={() => { setConfirmation(null); setReload(v => v+1); onChanged();}}><RefreshCw size={16}/> Refresh</button>
    </div></div>
    {bulkConfirm&&<div className="review-edit" role="group" aria-label="Confirm bulk approval">
      <div className="review-edit-heading"><strong>Approve {bulkConfirm.length} transactions?</strong><span>{allVisible?"All pending transactions currently shown.":"Only matching transactions. Possible duplicates are left out."}</span></div>
      <div className="run-metrics"><div><span>Debits</span><strong>{money(bulkDebit)}</strong></div><div><span>Credits</span><strong>{money(bulkCredit)}</strong></div><div><span>Uncategorized or unidentified</span><strong>{bulkUnknown}</strong></div></div>
      <p className="connection-desc">Confirm only if you have reviewed these entries. This is manual bulk approval, not bank signature verification. Entries will enter their original transaction months; incomplete categories will stay unchanged.</p>
      <div className="review-card-actions"><button className="secondary-button" autoFocus onClick={()=>setBulkConfirm(null)}>Cancel</button><button className="primary-button" disabled={externalBusy||bulkBusy} onClick={()=>void approveBatch()}><Check size={16}/> Confirm approval of {bulkConfirm.length}</button></div>
    </div>}
    {bulkBusy&&bulkProgress&&<div className="review-edit" role="status" aria-live="polite">
      <strong>Approving {bulkProgress.processed} of {bulkProgress.total}</strong>
      <progress max={bulkProgress.total} value={bulkProgress.processed} style={{width:"100%",accentColor:"#087c65"}}/>
      <p>{bulkProgress.approved} approved · {bulkProgress.skipped} skipped · {bulkProgress.failed} uncertain/failed</p>
      <button type="button" className="secondary-button" disabled={stopping} onClick={requestStop}>{stopping?"Stopping…":"Stop after current transaction"}</button>
    </div>}
    {recoverConfirm && <div className="mt-3 rounded-xl border border-[#d4eadc] bg-[#f0f8f4] p-4" role="group" aria-label="Confirm transaction recovery">
      <strong>Improve existing pending transactions?</strong>
      <p className="mt-2 text-sm">FinPilot will reread original Gmail alerts for untouched pending entries automatically, across all batches. Amounts, manually edited entries and confirmed records will not be changed. Recovered details will still need your review.</p>
      <div className="review-card-actions">
        <button className="secondary-button" autoFocus onClick={() => setRecoverConfirm(false)}>Cancel</button>
        <button className="primary-button" disabled={externalBusy || recoveryBusy} onClick={recoverDetails}><Sparkles size={16}/> Start recovery</button>
      </div>
    </div>}
    {recoveryBusy && <div className="review-edit" role="status"><strong>Improving existing transactions…</strong><p>{repairProgress.scanned} checked · {repairProgress.updated} improved · {repairProgress.failed} failed. Keep this page open.</p><button className="secondary-button" disabled={stopping} onClick={requestStop}>{stopping?"Stopping…":"Stop after current batch"}</button></div>}
    {message && <div className={"notice review-message notice-" + message.kind} role={message.kind === "error" ? "alert" : "status"}>{message.kind === "success" ? <CheckCircle size={18}/> : <CircleAlert size={18}/>}<span>{message.text}</span><button className="icon-button" aria-label="Dismiss review message" onClick={() => setMessage(null)}><X size={16}/></button></div>}
    {!bulkBusy&&bulkErrors.length>0&&<details className="review-edit"><summary>{bulkErrors.length} approval responses need attention</summary><ul>{bulkErrors.map((entry,index)=><li key={index}>{entry}</li>)}</ul></details>}
    {loadError ? <div className="inline-error" role="alert">{loadError}<button className="text-button" onClick={() => setReload(v=>v+1)}>Try again</button></div> :
    rows === null ? <div className="loading-panel" role="status"><RefreshCw className="spin" size={18}/> Loading pending transactions…</div> : <>
      <div className="table-filters review-filters">
        <label className="search-field"><Search size={17}/><input aria-label="Search pending transactions" placeholder="Search merchant, category or payment" value={search} disabled={blocked || editing !== null} onChange={e=>{setConfirmation(null); setSearch(e.target.value);}}/></label>
        <select value={direction} aria-label="Pending transaction type" disabled={blocked || editing !== null} onChange={e=>{setConfirmation(null); setDirection(e.target.value);}}><option value="ALL">All types</option><option value="DEBIT">Debits</option><option value="CREDIT">Credits</option></select>
        <select value={filter} aria-label="Extraction method" disabled={blocked || editing !== null} onChange={e=>{setConfirmation(null); setFilter(e.target.value);}}><option value="ALL">All extraction methods</option>{methods.map(method=><option key={method} value={method}>{human(method)}</option>)}</select>
      </div>
      {filtered.length === 0 ? <div className="empty"><div className="empty-icon"><Inbox size={27}/></div><strong>{rows.length ? "No matching transactions" : "You're all caught up"}</strong><p>{rows.length ? "Change your search or filters." : "New transaction alerts will appear here after synchronization."}</p></div> :
      <div className="review-list">{filtered.map(row => <article className="review-card" key={row.id}>
        <div className="review-card-main"><div className={"merchant-icon review-card-icon " + (row.transactionType === "CREDIT" ? "credit" : "")}>{row.transactionType === "CREDIT" ? <ArrowDownLeft size={22}/> : <ArrowUpRight size={22}/>}</div>
          <div className="review-card-description"><strong>{row.merchant}</strong><p><TransactionTime date={row.transactionDate} source={row.transactionTimeSource} inline /> · {human(row.paymentMethod)}</p><div className="review-labels"><span className="category-pill">{human(row.category)}</span><span className={"review-method " + (row.extractionMethod === "GEMINI" ? "review-ai" : "")}>{human(row.extractionMethod)}</span><span className="review-source">{sourceNames(details.get(row.id)?.sources ?? row.source)}</span></div>
            {(row.upiId || row.referenceNumber || row.accountLast4) && <p className="review-identifiers">{[row.upiId && "UPI ID " + row.upiId, row.referenceNumber && "Ref " + row.referenceNumber, row.accountLast4 && "Account ending " + row.accountLast4].filter(Boolean).join(" · ")}</p>}</div>
          <div className="review-card-total"><strong className={row.transactionType === "CREDIT" ? "text-positive" : ""}>{row.transactionType === "CREDIT" ? "+" : "−"}{money(row.amount)}</strong><small>{human(row.transactionType)}</small></div>
        </div>
        <DuplicateNotice row={row} detail={details.get(row.id)} disabled={blocked || editing !== null || confirmation !== null} decide={same => void resolveDuplicate(row, same)}/>
        {editing === row.id ? <TransactionEditForm note="Changes remain pending until approved." key={row.id + ":" + row.version} row={row} busy={blocked} save={body => perform(row,"edit",body)} cancel={()=>setEditing(null)}/> :
        confirmation?.id === row.id && confirmation.version === row.version ?
        <div className={"mt-3 rounded-xl border p-3 sm:p-4 " + (confirmation.kind === "approve" ? "border-[#d4eadc] bg-[#f0f8f4]" : "border-[#f0d7cd] bg-[#fff6f2]")}
          role="group" aria-label={confirmation.kind === "approve" ? "Confirm transaction approval" : "Confirm transaction rejection"}
          onKeyDown={event => { if (event.key === "Escape") setConfirmation(null); }}>
          <div className="flex items-start gap-3">
            <span className={"shrink-0 rounded-lg p-2 " + (confirmation.kind === "approve" ? "bg-[#deefe6] text-[#087c65]" : "bg-[#fce6df] text-[#a84534]")}>
              {confirmation.kind === "approve" ? <Check size={18}/> : <CircleAlert size={18}/>}
            </span>
            <div className="min-w-0 flex-1">
              <strong className="block text-sm font-semibold">{confirmation.kind === "approve" ? "Approve this transaction?" : "Reject this transaction?"}</strong>
              <p className="mt-1 text-xs leading-relaxed text-[#52665b]">{confirmation.kind === "approve"
                ? "This adds the verified transaction to your confirmed ledger."
                : "This excludes the transaction from your financial records."}</p>
            </div>
          </div>
          <div className="review-card-actions">
            <button autoFocus className="secondary-button" disabled={blocked} onClick={() => setConfirmation(null)}>Cancel</button>
            <button className={confirmation.kind === "approve" ? "primary-button" : "danger-button"} disabled={blocked}
              onClick={() => perform(row, confirmation.kind)} aria-label={(confirmation.kind === "approve" ? "Confirm approval of " : "Confirm rejection of ") + row.merchant}>
              {confirmation.kind === "approve" ? <Check size={16}/> : <X size={16}/>}
              {confirmation.kind === "approve" ? "Confirm approval" : "Confirm rejection"}
            </button>
          </div>
        </div> :
        <div className="review-card-actions">
          <button className="secondary-button" disabled={blocked || editing !== null || confirmation !== null} onClick={()=>setEditing(row.id)} aria-label={"Edit " + row.merchant}><Pencil size={15}/> Edit</button>
          <button className="danger-button" disabled={blocked || editing !== null || confirmation !== null} onClick={()=>setConfirmation({id:row.id, version:row.version, kind:"reject"})} aria-label={"Reject " + row.merchant}><X size={16}/> Reject</button>
          <button className="primary-button" title={duplicateOf(row) ? "Choose Same payment or Different payment first" : undefined} disabled={blocked || editing !== null || confirmation !== null || duplicateOf(row) !== null} onClick={()=>setConfirmation({id:row.id, version:row.version, kind:"approve"})} aria-label={"Approve " + row.merchant}><Check size={17}/> {busyId === row.id ? "Working…" : "Approve"}</button>
        </div>}
      </article>)}</div>}
      <p className="footnote">{filtered.length} of {rows.length} pending transactions · All dates displayed in IST</p>
    </>}
  </section>;
}
