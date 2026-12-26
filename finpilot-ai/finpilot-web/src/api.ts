import type { TransactionTimeSource } from "./TransactionTime";

export type Money = number | string;
export interface User { id: number; name: string; email: string; picture?: string; role: string; }
export interface Summary {
  month: string; currency: string; timezone: string;
  recordedCredits: Money; recordedDebits: Money; totalExpenses: Money;
  transfersIn: Money; transfersOut: Money; netCashFlow: Money;
  transactionCount: number; pendingReviewCount: number;
  investmentsIn?: Money; investmentsOut?: Money; investmentNoticeCount?: number; investmentNotices?: InvestmentNotice[];
}
export interface InvestmentNotice { id: number; institution: string; noticeType: string; receivedAt: string; }
export interface InvestmentBackfill { scanned: number; captured: number; duplicates: number; skipped: number; failed: number; nextPageToken: string | null; retryPage: boolean; }
export interface Category { category: string; amount: Money; transactionCount: number; }
export interface Trend { month: string; recordedCredits: Money; recordedDebits: Money; totalExpenses: Money; }
export interface Transaction {
  automaticallyApproved?: boolean;
  transactionTimeSource?: TransactionTimeSource | null;
  id: number; merchant: string; amount: Money; category: string | null;
  paymentMethod: string | null; transactionType: string; source: string | null; transactionDate: string;
}
export const PAYMENT_METHODS = ["UPI", "CREDIT_CARD", "DEBIT_CARD", "BANK_TRANSFER", "WALLET", "CASH", "OTHER", "CARD", "NET_BANKING", "UNKNOWN"] as const;
export type PaymentMethod = typeof PAYMENT_METHODS[number];
export interface PendingTransaction {
  transactionTimeSource?: TransactionTimeSource | null;
  id: number; version: number; sourceMessageId: string; amount: Money; currency: string;
  merchant: string; transactionDate: string; transactionType: "DEBIT" | "CREDIT";
  paymentMethod: PaymentMethod; source: string; category: string; extractionMethod: string;
  status: string; synthetic: boolean; createdAt: string;
}
export interface PendingTransactionEdit {
  version: number; amount: number; merchant: string; category: string;
  transactionDate: string; transactionType: "DEBIT" | "CREDIT"; paymentMethod: PaymentMethod;
}
export interface PendingRecoveryResponse {
  status: "COMPLETED" | "PARTIAL" | "RECONNECT_REQUIRED";
  scanned: number; updated: number; unchanged: number; conflicts: number;
  unsupported: number; failed: number; timingUpdated: number;
  merchantsUpdated: number; categoriesUpdated: number; nextAfterId: number | null;
}
export interface ApprovalResponse {
  pendingTransactionId: number; approvedTransactionId: number | null;
  version: number; status: string; reviewedAt: string; synthetic: boolean;
}
export interface SyncStatus { syncEnabled: boolean; lastSyncStatus: string; enabledAt: string | null; lastSyncAt: string | null; }
export interface SyncRun { autoApproved?: number; status: string; scanned: number; importedForReview: number; duplicates: number; unsupported: number; failed: number; }
export interface Dashboard { summary: Summary; categories: Category[]; trend: Trend[]; recent: Transaction[]; sync: SyncStatus; }
interface Envelope<T> { success: boolean; message?: string; data: T; }
interface Csrf { headerName: string; token: string; }

export class AuthRequired extends Error {}
export class ApiError extends Error {
  constructor(message: string, public status = 0) { super(message); }
}
export const backendOrigin = (import.meta.env.VITE_BACKEND_ORIGIN || (window.location.hostname === "localhost" ? "http://localhost:8080" : window.location.origin)).replace(/\/$/, "");
export function googleLogin(reconnect = false) {
  window.location.assign(backendOrigin + "/oauth2/authorization/google" + (reconnect ? "?reconnect=true" : ""));
}

async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const response = await fetch(path, {
    ...options, credentials: "same-origin", redirect: "manual", cache: "no-store",
    headers: { Accept: "application/json", ...options.headers }
  });
  if (response.status === 401 || response.type === "opaqueredirect" || response.status === 302) {
    throw new AuthRequired("Your session has expired. Please sign in again.");
  }
  const isJson = response.headers.get("content-type")?.includes("json");
  if (!response.ok) {
    const body = isJson ? await response.json().catch(() => null) : null;
    throw new ApiError(body?.message || body?.detail || ("Request failed: HTTP " + response.status), response.status);
  }
  if (!isJson) throw new ApiError("Expected a JSON response. Check the Spring Boot server and local profile.");
  return await response.json() as T;
}

async function wrapped<T>(path: string, signal?: AbortSignal): Promise<T> {
  const response = await request<Envelope<T>>(path, { signal });
  if (!response.success) throw new ApiError(response.message || "The server could not complete the request.");
  return response.data;
}

async function csrf(): Promise<Csrf> {
  return request<Csrf>("/api/v1/auth/csrf");
}

async function post<T>(path: string): Promise<T> {
  const { headerName, token } = await csrf();
  return request<T>(path, { method: "POST", headers: { [headerName]: token } });
}

async function reviewWrite<T>(path: string, method: "POST" | "PUT", body?: PendingTransactionEdit): Promise<T> {
  const { headerName, token } = await csrf();
  const response = await request<Envelope<T>>(path, {
    method,
    headers: { [headerName]: token, ...(body ? { "Content-Type": "application/json" } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  if (!response.success) throw new ApiError(response.message || "The review could not be completed.");
  return response.data;
}

export type AutoApprovalMode = "OFF" | "PREVIEW" | "AUTOMATIC";
export interface AutoApprovalSettings {
  mode: AutoApprovalMode; maxAmount: Money; automaticPostingAvailable: boolean;
}
export interface AutoApprovalPreview {
  mode: AutoApprovalMode; maxAmount: Money; totalPending: number;
  preliminaryPassed: number; eligibleForAutomaticApproval: number;
  reasonCounts: Record<string, number>;
}

export const api = {
  reopenAutoApproved: (transactionId: number) =>
    reviewWrite<boolean>("/api/v1/auto-approval/reopen/" + transactionId, "POST"),
  backfillInvestmentNotices: (pageToken?: string | null) =>
    reviewWrite<InvestmentBackfill>("/api/v1/investment-notices/backfill" +
      (pageToken ? "?pageToken=" + encodeURIComponent(pageToken) : ""), "POST"),
  autoApprovalSettings: (signal?: AbortSignal) =>
    wrapped<AutoApprovalSettings>("/api/v1/auto-approval/settings", signal),
  saveAutoApprovalSettings: (mode: AutoApprovalMode, maxAmount: string) =>
    reviewWrite<AutoApprovalSettings>("/api/v1/auto-approval/settings?" +
      new URLSearchParams({ mode, maxAmount }).toString(), "POST"),
  autoApprovalPreview: () =>
    wrapped<AutoApprovalPreview>("/api/v1/auto-approval/preview"),
  me: (signal?: AbortSignal) => wrapped<User>("/api/v1/auth/me", signal),
  dashboard: async (month: string, signal?: AbortSignal): Promise<Dashboard> => {
    const q = encodeURIComponent(month);
    const [summary, categories, trend, recent, sync] = await Promise.all([
      wrapped<Summary>("/api/v1/dashboard/summary?month=" + q, signal),
      wrapped<Category[]>("/api/v1/dashboard/categories?month=" + q, signal),
      wrapped<Trend[]>("/api/v1/dashboard/monthly-trend?months=6&month=" + q, signal),
      wrapped<Transaction[]>("/api/v1/dashboard/recent-transactions?limit=100&month=" + q, signal),
      wrapped<SyncStatus>("/api/v1/dashboard/sync-status", signal),
    ]);
    return { summary, categories, trend, recent, sync };
  },
  pending: (signal?: AbortSignal) => wrapped<PendingTransaction[]>("/api/v1/pending-transactions", signal),
  editPending: (id: number, body: PendingTransactionEdit) =>
    reviewWrite<PendingTransaction>("/api/v1/pending-transactions/" + id, "PUT", body),
  approvePending: (id: number, version: number) =>
    reviewWrite<ApprovalResponse>("/api/v1/pending-transactions/" + id + "/approve?version=" + version, "POST"),
  rejectPending: (id: number, version: number) =>
    reviewWrite<PendingTransaction>("/api/v1/pending-transactions/" + id + "/reject?version=" + version, "POST"),
  recoverPending: (afterId = 0) => reviewWrite<PendingRecoveryResponse>(
    "/api/v1/pending-transactions/recover?afterId=" + afterId + "&limit=20", "POST"),
  syncNow: () => post<SyncRun>("/api/v1/gmail/sync-now"),
  enableSync: () => post<SyncStatus>("/api/v1/gmail/sync-connection/enable"),
  disableSync: () => post<SyncStatus>("/api/v1/gmail/sync-connection/disable"),
  logout: async () => {
    const { headerName, token } = await csrf();
    const response = await fetch("/logout", {
      method: "POST", credentials: "same-origin", redirect: "manual",
      headers: { [headerName]: token }, cache: "no-store"
    });
    if (!response.ok && response.type !== "opaqueredirect" && response.status !== 302) {
      throw new ApiError("Could not sign out. Try again.", response.status);
    }
  },
};

export function monthNow(): string {
  const parts = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Kolkata", year: "numeric", month: "2-digit" }).formatToParts();
  return parts.find(p => p.type === "year")!.value + "-" + parts.find(p => p.type === "month")!.value;
}
export function monthLabel(month: string, compact = false): string {
  return new Intl.DateTimeFormat("en-IN", { month: compact ? "short" : "long", year: compact ? undefined : "numeric", timeZone: "UTC" }).format(new Date(month + "-01T00:00:00Z"));
}
export function money(value: Money, compact = false): string {
  const formatted = new Intl.NumberFormat("en-IN", {
    style: "currency", currency: "INR", notation: compact ? "compact" : "standard",
    maximumFractionDigits: compact ? 1 : 2, minimumFractionDigits: 0
  }).format(Number(value));
  return compact ? formatted.replace(/T$/, "k") : formatted;
}
export function dateLabel(date: string | null, includeTime = false) {
  if (!date) return "Not yet synced";
  const value = new Date(date);
  if (Number.isNaN(value.getTime())) return "Unknown date";
  return new Intl.DateTimeFormat("en-IN", {
    timeZone: "Asia/Kolkata", day: "numeric", month: "short", year: "numeric",
    ...(includeTime ? { hour: "numeric", minute: "2-digit" } : {})
  }).format(value);
}
export function human(value: string | null | undefined): string {
  if (!value) return "—";
  return value.replaceAll("_", " ").toLowerCase().replace(/\b\w/g, letter => letter.toUpperCase());
}
