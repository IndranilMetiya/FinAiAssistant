import { useEffect, useRef, useState, type ReactNode } from "react";
import { BarChart3, RefreshCw, Wallet } from "lucide-react";
import {
  Bar, BarChart, CartesianGrid, Cell, Legend, Pie, PieChart,
  ResponsiveContainer, Tooltip, XAxis, YAxis,
} from "recharts";
import { api, AuthRequired, human, money, monthLabel, type Category, type Trend } from "./api";

const COLORS = ["#007b64", "#67bfa8", "#e1a64a", "#627ee7", "#a68bb5", "#6c8192", "#b4c5bb", "#c9a297"];
const ALL_TIME = "ALL";

export type View = "all" | "debits" | "credits" | "investments";
export const shows = (view: View, part: Exclude<View, "all">) => view === "all" || view === part;
const VIEWS: [View, string][] = [["all", "Everything"], ["debits", "Only debits"], ["credits", "Only credits"], ["investments", "Only investments"]];

export function ViewPicker({ view, onChange }: { view: View; onChange: (view: View) => void }) {
  return <fieldset className="view-picker"><legend>Show</legend>
    {VIEWS.map(([value, label]) => <label key={value} className={view === value ? "selected" : ""}>
      <input type="radio" name="dashboard-view" checked={view === value} onChange={() => onChange(value)}/>{label}
    </label>)}
  </fieldset>;
}

export function Empty({ icon, title, text }: { icon: ReactNode; title: string; text: string }) {
  return <div className="empty"><div className="empty-icon">{icon}</div><strong>{title}</strong><p>{text}</p></div>;
}

export function Metric({ label, value, detail, icon, tone = "normal" }: { label: string; value: string; detail: string; icon: ReactNode; tone?: "normal" | "positive" | "negative" }) {
  return <div className="metric panel"><div className="metric-top"><span>{label}</span><span className={"metric-icon " + tone}>{icon}</span></div>
    <div className={"metric-value " + (tone === "positive" ? "text-positive" : tone === "negative" ? "text-negative" : "")}>{value}</div>
    <div className="metric-detail">{detail}</div>
  </div>;
}

/** Clicking a month in the bar chart shows that month's spending in the pie chart. */
export function Charts({ trend, categories, period, view, revision, onAuthExpired }: {
  trend: Trend[]; categories: Category[]; period: string; view: View; revision: number; onAuthExpired: () => void;
}) {
  const [selected, setSelected] = useState(period);
  const [loaded, setLoaded] = useState<{ month: string; rows: Category[] } | null>(null);
  const [error, setError] = useState(false);
  const authCallback = useRef(onAuthExpired);
  authCallback.current = onAuthExpired;

  useEffect(() => {
    setError(false); setLoaded(null);
    if (selected === period) return;
    const controller = new AbortController();
    api.categories(selected, controller.signal).then(rows => setLoaded({ month: selected, rows })).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) authCallback.current(); else setError(true);
    });
    return () => controller.abort();
  }, [selected, period, revision]);

  const years = new Set(trend.map(row => row.month.slice(0, 4))).size > 1;
  const bars = trend.map(row => ({
    key: row.month, month: monthLabel(row.month, true) + (years ? " " + row.month.slice(2, 4) : ""),
    credits: Number(row.recordedCredits), expenses: Number(row.totalExpenses), investments: Number(row.investments ?? 0),
  }));
  const series = ([["credits", "Credits", "#86c9b8"], ["expenses", "Expenses", "#087c65"], ["investments", "Investments", "#e1a64a"]] as const)
    .filter(([key]) => shows(view, key === "expenses" ? "debits" : key));
  const hasTrend = bars.some(row => series.some(([key]) => row[key] !== 0));
  const showPie = shows(view, "debits");
  const rows = selected === period ? categories : loaded?.month === selected ? loaded.rows : null;
  const slices = (rows ?? []).map(row => ({ name: human(row.category), value: Number(row.amount) })).filter(row => row.value > 0);
  const total = slices.reduce((sum, row) => sum + row.value, 0);
  const options = [...new Set([...(period === ALL_TIME ? [ALL_TIME] : []), ...trend.map(row => row.month).reverse()])];

  function pick(index: unknown) {
    const row = index == null ? undefined : bars[Number(index)];
    if (row && showPie) setSelected(row.key);
  }

  return <div className={"chart-grid" + (showPie ? "" : " chart-grid-single")}>
    <section className="panel chart-panel"><div className="panel-heading"><div><h2>Monthly activity</h2><p>{showPie ? "Select a month to see its spending breakdown" : bars.length + " months"}</p></div><BarChart3 size={20} className="muted"/></div>
      {hasTrend ? <div className={"chart" + (showPie ? " chart-clickable" : "")}>
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={bars} margin={{ left: 5, right: 8, top: 10, bottom: 0 }} barCategoryGap="27%" onClick={state => pick(state?.activeTooltipIndex)}>
            <CartesianGrid vertical={false} stroke="#edf0ee" strokeDasharray="3 3"/>
            <XAxis dataKey="month" axisLine={false} tickLine={false} tick={{fontSize:12, fill:"#74817c"}}/>
            <YAxis tickFormatter={v => money(v, true)} axisLine={false} tickLine={false} tick={{fontSize:11, fill:"#74817c"}} width={58} allowDecimals={false}/>
            <Tooltip formatter={value => money(Number(value))} cursor={{fill:"#f0f4f1"}} contentStyle={{borderRadius:12,border:"1px solid #e3eae5"}}/>
            <Legend iconType="circle" iconSize={8}/>
            {series.map(([key, name, color]) => <Bar key={key} dataKey={key} name={name} fill={color} isAnimationActive={false} radius={[5,5,0,0]}>
              {bars.map(row => <Cell key={row.key} fillOpacity={!showPie || selected === ALL_TIME || selected === row.key ? 1 : .4}/>)}
            </Bar>)}
          </BarChart>
        </ResponsiveContainer>
      </div> : <Empty icon={<BarChart3 size={26}/>} title="Nothing to show yet" text="Reviewed transactions will appear here."/>}
    </section>
    {showPie && <section className="panel chart-panel"><div className="panel-heading"><div><h2>Spending breakdown</h2><p>Excludes transfers, investments and card bills</p></div>
      <select className="period-select" aria-label="Month for spending breakdown" value={selected} onChange={e => setSelected(e.target.value)}>
        {options.map(month => <option key={month} value={month}>{month === ALL_TIME ? "All time" : monthLabel(month)}</option>)}
      </select></div>
      {error ? <p className="inline-error" role="alert">Could not load this month. Choose it again to retry.</p> :
      rows === null ? <div className="loading-panel" role="status"><RefreshCw className="spin" size={18}/> Loading…</div> :
      slices.length ? <>
      <div className="donut-wrap"><div className="donut">
        <ResponsiveContainer width="100%" height="100%">
          <PieChart><Pie data={slices} dataKey="value" nameKey="name" innerRadius="65%" outerRadius="92%" paddingAngle={2} stroke="none" isAnimationActive={false}>
            {slices.map((row,i) => <Cell key={row.name} fill={COLORS[i % COLORS.length]}/>)}
          </Pie><Tooltip formatter={value => money(Number(value))}/></PieChart>
        </ResponsiveContainer>
        <div className="donut-label"><span>Total spend</span><strong>{money(total, true)}</strong></div>
      </div></div>
      <div className="category-list">{slices.map((row,i) => <div className="category-row" key={row.name}>
        <span className="category-name"><i style={{background: COLORS[i % COLORS.length]}}/>{row.name}</span>
        <span className="category-value">{money(row.value)} <small>{(row.value/total*100).toFixed(0)}%</small></span>
      </div>)}</div></> : <Empty icon={<Wallet size={26}/>} title="No expenses in this period" text="Only approved transactions are counted. Check whether some are still waiting for review."/>}
    </section>}
  </div>;
}
