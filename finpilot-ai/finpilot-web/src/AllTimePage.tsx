import { useEffect, useRef, useState } from "react";
import { ArrowDownLeft, ArrowUpRight, Calendar, Inbox, RefreshCw, Wallet } from "lucide-react";
import { api, ApiError, AuthRequired, money, monthLabel, type AllTime } from "./api";
import { Charts, Empty, Metric, shows, ViewPicker, type View } from "./Charts";

export default function AllTimePage({ view, onView, revision, onAuthExpired }: {
  view: View; onView: (view: View) => void; revision: number; onAuthExpired: () => void;
}) {
  const [data, setData] = useState<AllTime | null>(null);
  const [error, setError] = useState("");
  const [attempt, setAttempt] = useState(0);
  const authCallback = useRef(onAuthExpired);
  authCallback.current = onAuthExpired;

  useEffect(() => {
    const controller = new AbortController();
    setError("");
    api.allTime(controller.signal).then(setData).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) authCallback.current();
      else setError(err instanceof ApiError ? err.message : "Could not load your history. Check the backend and try again.");
    });
    return () => controller.abort();
  }, [revision, attempt]);

  if (error) return <div className="inline-error" role="alert">{error}<button className="text-button" onClick={() => setAttempt(v => v + 1)}>Try again</button></div>;
  if (!data) return <div className="loading-panel" role="status"><RefreshCw className="spin" size={18}/> Loading your history…</div>;
  if (!data.firstMonth || !data.lastMonth) return <section className="panel"><Empty icon={<Inbox size={27}/>} title="No confirmed transactions" text="Approve transactions to build your history."/></section>;

  const active = data.trend.filter(row => Number(row.totalExpenses) > 0);
  const average = active.length ? active.reduce((sum, row) => sum + Number(row.totalExpenses), 0) / active.length : 0;
  const highest = active.reduce<typeof active[number] | null>((top, row) => !top || Number(row.totalExpenses) > Number(top.totalExpenses) ? row : top, null);
  return <>
    <ViewPicker view={view} onChange={onView}/>
    <div className="metrics-grid">
      {shows(view, "credits") && <Metric label="Recorded credits" value={money(data.recordedCredits)} detail="Excludes refunds and card bill payments" icon={<ArrowDownLeft size={20}/>} tone="positive"/>}
      {shows(view, "debits") && <Metric label="Total expenses" value={money(data.totalExpenses)} detail="After refunds" icon={<ArrowUpRight size={20}/>}/>}
      {shows(view, "investments") && <Metric label="Invested" value={money(data.investments)} detail="Confirmed bank debits" icon={<Wallet size={20}/>}/>}
      {shows(view, "debits") && <Metric label="Average monthly expenses" value={money(Math.round(average))} detail={highest ? "Highest: " + money(highest.totalExpenses) + " in " + monthLabel(highest.month) : "No spending yet"} icon={<Calendar size={20}/>}/>}
    </div>
    <Charts trend={data.trend} categories={data.categories} period="ALL" view={view} revision={revision} onAuthExpired={onAuthExpired}/>
    {shows(view, "debits") && data.merchants.length > 0 && <section className="panel transaction-panel">
      <div className="panel-heading"><div><h2>Where you spend the most</h2><p>Top merchants after refunds</p></div></div>
      <div className="table-scroll"><table><thead><tr><th>Merchant</th><th>Transactions</th><th className="amount-cell">Total</th></tr></thead>
        <tbody>{data.merchants.map(row => <tr key={row.merchant}><td>{row.merchant}</td><td>{row.transactionCount}</td><td className="amount-cell amount">{money(row.amount)}</td></tr>)}</tbody></table></div>
    </section>}
    <p className="footnote">{data.transactionCount} confirmed transactions, {monthLabel(data.firstMonth)} to {monthLabel(data.lastMonth)}</p>
  </>;
}
