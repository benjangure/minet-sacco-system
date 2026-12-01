import { useCallback, useEffect, useMemo, useState } from "react";
import { useAuth } from "@/contexts/AuthContext";
import { useRefresh } from "@/contexts/RefreshContext";
import { nativeFetch } from "@/utils/nativeHttp";
import { getApiBaseUrl } from "@/config/api";
import { downloadAndOpenFile } from "@/utils/downloadHelper";
import { useToast } from "@/hooks/use-toast";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { AlertCircle, CheckCircle2, Download, Plus, Trash2 } from "lucide-react";

const API = getApiBaseUrl();
type Side = "DEBIT" | "CREDIT";

interface Account { id: number; code: string; name: string; account_type: string; is_active: number | boolean; normal_side: Side }
interface FormLine { accountId: string; side: Side; amount: string; narration: string; memberNumber: string; amountAuto: boolean }

const fmt = (n: number | string | null | undefined) =>
  Number(n ?? 0).toLocaleString("en-KE", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const today = () => new Date().toISOString().split("T")[0];
const opposite = (s: Side): Side => (s === "DEBIT" ? "CREDIT" : "DEBIT");
const blankLine = (side: Side): FormLine => ({ accountId: "", side, amount: "", narration: "", memberNumber: "", amountAuto: true });

const statusStyle: Record<string, string> = {
  PENDING: "bg-amber-100 text-amber-800",
  APPROVED: "bg-green-100 text-green-800",
  REJECTED: "bg-red-100 text-red-800",
  REVERSED: "bg-gray-200 text-gray-700",
};

const selectCls = "h-10 w-full rounded-md border border-input bg-background px-2 text-sm";

export default function GLJournal() {
  const { session } = useAuth();
  const { refreshKey } = useRefresh();
  const { toast } = useToast();
  const token = session?.token;
  const myName = (session?.user as any)?.username as string | undefined;
  const role = String(session?.user?.role || "").toUpperCase();
  const canPost = role === "ADMIN" || role === "TREASURER";

  const [tab, setTab] = useState("entries");
  const [accounts, setAccounts] = useState<Account[]>([]);
  const [entries, setEntries] = useState<any[]>([]);
  const [status, setStatus] = useState("ALL");
  const [q, setQ] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [detail, setDetail] = useState<any | null>(null);
  const [actionNote, setActionNote] = useState("");
  const [busy, setBusy] = useState(false);

  // new entry form
  const [date, setDate] = useState(today());
  const [description, setDescription] = useState("");
  const [reference, setReference] = useState("");
  const [lines, setLines] = useState<FormLine[]>([blankLine("DEBIT"), blankLine("CREDIT")]);
  const [serverProblems, setServerProblems] = useState<string[]>([]);

  // reports
  const [asAt, setAsAt] = useState(today());
  const [trial, setTrial] = useState<any | null>(null);
  const [trialFrom, setTrialFrom] = useState("");
  const [hideIdle, setHideIdle] = useState(true);
  const [ledgerAccount, setLedgerAccount] = useState("");
  const [ledgerMember, setLedgerMember] = useState("");
  const [ledgerFrom, setLedgerFrom] = useState("");
  const [ledgerTo, setLedgerTo] = useState("");
  const [ledger, setLedger] = useState<any | null>(null);

  // statements, reconciliation, setup
  const [bs, setBs] = useState<any | null>(null);
  const [inc, setInc] = useState<any | null>(null);
  const [incFrom, setIncFrom] = useState(`${new Date().getFullYear()}-01-01`);
  const [unposted, setUnposted] = useState<{ count: number; rows: any[] } | null>(null);
  const [settings, setSettings] = useState<{ approverRoles: string[]; lockedThrough: string } | null>(null);
  const [rules, setRules] = useState<{ rules: any[]; loanProducts: any[] } | null>(null);
  const [recon, setRecon] = useState<any | null>(null);
  const [reconLoading, setReconLoading] = useState(false);
  const [importOpen, setImportOpen] = useState(false);
  const [importText, setImportText] = useState("");

  const isAdmin = role === "ADMIN";
  const canApprove = !!settings?.approverRoles?.includes(role);

  const headers = useMemo(() => ({ Authorization: `Bearer ${token}`, "Content-Type": "application/json" }), [token]);

  const call = useCallback(async (path: string, init?: { method?: string; body?: string }) => {
    const res = await nativeFetch(`${API}/gl/journal${path}`, { ...init, headers });
    const body = await res.json().catch(() => ({}));
    if (!res.ok || body.success === false) throw new Error(body.message || `Request failed (${res.status})`);
    return body.data;
  }, [headers]);

  const loadEntries = useCallback(async () => {
    try {
      const p = new URLSearchParams();
      if (status !== "ALL") p.set("status", status);
      if (q.trim()) p.set("q", q.trim());
      if (from) p.set("from", from);
      if (to) p.set("to", to);
      setEntries(await call(`?${p.toString()}`));
    } catch (e: any) {
      toast({ title: "Could not load entries", description: e.message, variant: "destructive" });
    }
  }, [call, status, q, from, to, toast]);

  const loadSetup = useCallback(async () => {
    try {
      const [s, r, u] = await Promise.all([call("/settings"), call("/rules"), call("/unposted")]);
      setSettings(s); setRules(r); setUnposted(u);
    } catch (e: any) {
      toast({ title: "Could not load setup", description: e.message, variant: "destructive" });
    }
  }, [call, toast]);

  useEffect(() => { if (token) call("/accounts").then(setAccounts).catch(() => {}); }, [token, call]);
  useEffect(() => { if (token) loadEntries(); }, [token, loadEntries, refreshKey]);
  useEffect(() => { if (token) loadSetup(); }, [token, loadSetup, refreshKey]);

  const loadRecon = useCallback(async () => {
    setReconLoading(true);
    try { setRecon(await call("/reconcile")); }
    catch (e: any) { toast({ title: "Could not run the reconciliation", description: e.message, variant: "destructive" }); }
    finally { setReconLoading(false); }
  }, [call, toast]);
  useEffect(() => { if (token && tab === "reconcile") loadRecon(); }, [token, tab, loadRecon]);

  const pendingCount = entries.filter((e) => e.status === "PENDING").length;

  async function saveSettings(next: { approverRoles: string[]; lockedThrough: string }) {
    try { setSettings(await call("/settings", { method: "PUT", body: JSON.stringify(next) })); toast({ title: "Settings saved" }); }
    catch (e: any) { toast({ title: "Not saved", description: e.message, variant: "destructive" }); }
  }
  async function saveRule(r: any, patch: any) {
    try {
      const data = await call(`/rules/${r.rule_key}`, { method: "PUT", body: JSON.stringify({ debitCode: r.debit_code, creditCode: r.credit_code, enabled: !!r.enabled, ...patch }) });
      setRules(data); loadSetup(); toast({ title: "Rule saved" });
    } catch (e: any) { toast({ title: "Not saved", description: e.message, variant: "destructive" }); }
  }
  async function saveLoanProduct(productId: number, glCode: string) {
    try { setRules(await call(`/loan-products/${productId}`, { method: "PUT", body: JSON.stringify({ glCode }) })); toast({ title: "Loan account saved" }); }
    catch (e: any) { toast({ title: "Not saved", description: e.message, variant: "destructive" }); }
  }
  async function postUnposted() {
    setBusy(true);
    try {
      const r = await call("/unposted/post", { method: "POST", body: "{}" });
      toast({ title: `Posted ${r.posted} transaction(s)`, description: r.stillUnposted ? `${r.stillUnposted} still need attention (see the reason on each row).` : "Everything is now in the ledger." });
      loadSetup(); loadEntries();
    } catch (e: any) { toast({ title: "Could not post", description: e.message, variant: "destructive" }); }
    finally { setBusy(false); }
  }
  // Each loan type should sit on its own ledger account (Normal loan, Emergency loan 1, Emergency loan 2)
  async function reallocateLoans() {
    if (!window.confirm("Move each loan type's balance to its own ledger account?\n\nThis posts balanced entries (debit the account that should hold more, credit the one that holds too much). Totals do not change.")) return;
    setBusy(true);
    try {
      const r = await call("/loans/reallocate", { method: "POST", body: "{}" });
      toast({ title: "Loans separated", description: r.moved ? `${r.moved} entr${r.moved === 1 ? "y" : "ies"} posted. The trial balance now shows each loan type on its own line.` : "Nothing needed moving." });
      loadRecon();
    } catch (e: any) { toast({ title: "Could not move", description: e.message, variant: "destructive" }); }
    finally { setBusy(false); }
  }
  async function loadBs() { try { setBs(await call(`/balance-sheet?asAt=${asAt}`)); } catch (e: any) { toast({ title: "Error", description: e.message, variant: "destructive" }); } }
  async function loadInc() { try { setInc(await call(`/income-statement?from=${incFrom}&to=${asAt}`)); } catch (e: any) { toast({ title: "Error", description: e.message, variant: "destructive" }); } }

  // Paste lines from Excel/CSV: code, debit, credit, member no (optional), narration (optional)
  function importLines() {
    const rows = importText.split(/\r?\n/).map((r) => r.split(/[,\t]/).map((c) => c.trim().replace(/^"|"$/g, ""))).filter((r) => r.length >= 2 && r[0]);
    const out: FormLine[] = [];
    const errs: string[] = [];
    rows.forEach((r, i) => {
      if (/^(code|account)/i.test(r[0])) return; // header row
      const acc = accounts.find((a) => a.code === r[0]);
      const d = parseFloat((r[1] || "").replace(/,/g, "")) || 0;
      const c = parseFloat((r[2] || "").replace(/,/g, "")) || 0;
      if (!acc) { errs.push(`Row ${i + 1}: account code ${r[0]} not found.`); return; }
      if ((d > 0) === (c > 0)) { errs.push(`Row ${i + 1}: give either a debit or a credit amount.`); return; }
      out.push({ accountId: String(acc.id), side: d > 0 ? "DEBIT" : "CREDIT", amount: String(d > 0 ? d : c), narration: r[4] || "", memberNumber: r[3] || "", amountAuto: false });
    });
    if (errs.length) { setServerProblems(errs); return; }
    if (out.length < 2) { setServerProblems(["Need at least two valid lines."]); return; }
    setServerProblems([]); setLines(out); setImportOpen(false); setImportText("");
    toast({ title: `${out.length} lines loaded`, description: "Check the totals, then submit for approval." });
  }

  // ---------------------------------------------------------------- live balance check
  const totals = useMemo(() => {
    let d = 0, c = 0;
    for (const l of lines) {
      const a = Math.round((parseFloat(l.amount) || 0) * 100);
      if (l.side === "DEBIT") d += a; else c += a;
    }
    return { d: d / 100, c: c / 100, diff: Math.abs(d - c) / 100, balanced: d === c && d > 0 };
  }, [lines]);

  const problems = useMemo(() => {
    const p: string[] = [];
    if (!date) p.push("Choose the entry date.");
    else if (date > today()) p.push("The entry date cannot be in the future.");
    if (description.trim().length < 3) p.push("Enter a description (the reason for the entry).");
    lines.forEach((l, i) => {
      if (!l.accountId) p.push(`Line ${i + 1}: choose an account.`);
      if (!(parseFloat(l.amount) > 0)) p.push(`Line ${i + 1}: enter an amount greater than zero.`);
    });
    const used = new Set(lines.map((l) => l.accountId).filter(Boolean));
    if (lines.length >= 2 && used.size === 1 && lines.every((l) => l.accountId)) p.push("All lines use the same account. Use a different account for the opposite side.");
    if (!totals.balanced && totals.d + totals.c > 0)
      p.push(`Not balanced: debits KES ${fmt(totals.d)} and credits KES ${fmt(totals.c)} differ by KES ${fmt(totals.diff)}. Debits must equal credits.`);
    return p;
  }, [date, description, lines, totals]);

  const canSubmit = canPost && problems.length === 0 && totals.balanced;

  function setLine(i: number, patch: Partial<FormLine>) {
    setLines((prev) => {
      const next = prev.map((l, idx) => (idx === i ? { ...l, ...patch } : l));
      if (next.length === 2) {
        const other = i === 0 ? 1 : 0;
        // Pick Debit on one line and the other line becomes Credit automatically (and the reverse)
        if (patch.side) next[other] = { ...next[other], side: opposite(patch.side) };
        // The other line mirrors the amount until the user types a different one there
        if (patch.amount !== undefined && next[other].amountAuto) next[other] = { ...next[other], amount: patch.amount };
        if (patch.amount !== undefined) next[i] = { ...next[i], amountAuto: false };
      }
      return next;
    });
  }

  function addLine() {
    // new line takes the side that is short, so the entry heads towards balanced
    const side: Side = totals.d > totals.c ? "CREDIT" : "DEBIT";
    const gap = totals.diff > 0 ? totals.diff.toFixed(2) : "";
    setLines((p) => [...p.map((l) => ({ ...l, amountAuto: false })), { ...blankLine(side), amount: gap, amountAuto: false }]);
  }

  function resetForm() {
    setDate(today()); setDescription(""); setReference("");
    setLines([blankLine("DEBIT"), blankLine("CREDIT")]); setServerProblems([]);
  }

  // Opening balances are held against 2900 until the real assets behind them are entered. This fills the
  // entry that clears it: 2900 on one side for the whole amount, the real assets (bank, funds, investments) on the other.
  function prepareOpeningEntry() {
    const acc = accounts.find((a) => a.code === "2900");
    if (!acc || !recon) return;
    const bal = Number(recon.suspenseBalance); // credit minus debit
    if (!bal) return;
    const amount = Math.abs(bal).toFixed(2);
    const side: Side = bal < 0 ? "CREDIT" : "DEBIT"; // a debit balance is cleared by crediting it
    setDate(today());
    setDescription("Opening balances: the assets taken over that back the opening member balances");
    setReference("OPENING");
    setLines([
      { ...blankLine(side), accountId: String(acc.id), amount, narration: "Clears the opening balance equity", amountAuto: false },
      { ...blankLine(opposite(side)), amount, narration: "Choose the real asset (bank, money market fund, investments). Add lines to split it.", amountAuto: false },
    ]);
    setServerProblems([]);
    setTab("new");
  }

  async function submitEntry() {
    setBusy(true); setServerProblems([]);
    try {
      const saved = await call("", {
        method: "POST",
        body: JSON.stringify({
          entryDate: date, description: description.trim(), reference: reference.trim() || null, sourceType: "MANUAL",
          lines: lines.map((l) => ({
            glAccountId: Number(l.accountId),
            debit: l.side === "DEBIT" ? Number(l.amount) : null,
            credit: l.side === "CREDIT" ? Number(l.amount) : null,
            narration: l.narration || null, memberNumber: l.memberNumber || null,
          })),
        }),
      });
      toast({ title: "Submitted for approval", description: `${saved.entry_number} is waiting for another authorised user to approve it.` });
      resetForm(); setTab("entries"); loadEntries();
    } catch (e: any) {
      setServerProblems(String(e.message).split("\n"));
    } finally { setBusy(false); }
  }

  async function openDetail(id: number) {
    try { setDetail(await call(`/${id}`)); setActionNote(""); }
    catch (e: any) { toast({ title: "Error", description: e.message, variant: "destructive" }); }
  }

  async function act(kind: "approve" | "reject" | "reverse") {
    if (!detail) return;
    setBusy(true);
    try {
      const updated = await call(`/${detail.id}/${kind}`, { method: "POST", body: JSON.stringify({ reason: actionNote }) });
      toast({ title: kind === "approve" ? "Approved and posted" : kind === "reject" ? "Entry rejected" : "Reversal submitted for approval" });
      setDetail(kind === "reverse" ? await call(`/${detail.id}`) : updated);
      setActionNote(""); loadEntries();
    } catch (e: any) {
      toast({ title: "Not allowed", description: e.message, variant: "destructive" });
    } finally { setBusy(false); }
  }

  async function download(type: string, extra: Record<string, string>, format: "xlsx" | "csv") {
    try {
      const p = new URLSearchParams({ type, format, ...extra });
      const res = await nativeFetch(`${API}/gl/journal/export?${p.toString()}`, { headers: { Authorization: `Bearer ${token}` } });
      if (!res.ok) { const b = await res.json().catch(() => ({})); throw new Error(b.message || "Export failed"); }
      const blob = await res.blob();
      if (!blob || blob.size === 0) throw new Error("The export came back empty.");
      const mime = format === "csv" ? "text/csv" : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
      await downloadAndOpenFile(new Blob([blob], { type: mime }), `journal-${type}-${today()}.${format}`,
        (m) => toast({ title: "Export ready", description: m }), (er) => toast({ title: "Error", description: er, variant: "destructive" }));
    } catch (e: any) { toast({ title: "Export failed", description: e.message, variant: "destructive" }); }
  }

  async function loadTrial() {
    try { setTrial(await call(`/trial-balance?asAt=${asAt}${trialFrom ? `&from=${trialFrom}` : ""}`)); } catch (e: any) { toast({ title: "Error", description: e.message, variant: "destructive" }); }
  }
  async function loadLedger() {
    try {
      const p = new URLSearchParams();
      if (ledgerFrom) p.set("from", ledgerFrom);
      if (ledgerTo) p.set("to", ledgerTo);
      if (ledgerMember.trim()) setLedger({ kind: "member", ...(await call(`/member-ledger/${encodeURIComponent(ledgerMember.trim())}?${p}`)) });
      else if (ledgerAccount) setLedger({ kind: "account", ...(await call(`/ledger/${ledgerAccount}?${p}`)) });
      else toast({ title: "Choose an account or enter a member number", variant: "destructive" });
    } catch (e: any) { toast({ title: "Error", description: e.message, variant: "destructive" }); }
  }

  const activeAccounts = accounts.filter((a) => a.is_active === true || a.is_active === 1);
  const iAmCreator = detail && myName && detail.created_by_name === myName;

  return (
    <div className="space-y-4 p-1">
      <div>
        <h1 className="text-2xl font-bold">General Ledger Journal</h1>
        <p className="text-sm text-muted-foreground">
          Every entry has debits equal to credits, is approved by a second person, and can never be edited once posted.
          Mistakes are corrected with a reversal so the full money trail is kept.
        </p>
      </div>

      <Tabs value={tab} onValueChange={setTab}>
        <TabsList className="flex flex-wrap h-auto">
          <TabsTrigger value="entries">Entries{pendingCount > 0 && <Badge className="ml-2 bg-amber-500">{pendingCount}</Badge>}</TabsTrigger>
          {canPost && <TabsTrigger value="new">New entry</TabsTrigger>}
          <TabsTrigger value="trial">Trial balance</TabsTrigger>
          <TabsTrigger value="statements">Statements</TabsTrigger>
          <TabsTrigger value="ledger">Ledgers</TabsTrigger>
          <TabsTrigger value="unposted">Unposted{unposted && unposted.count > 0 && <Badge className="ml-2 bg-red-500">{unposted.count}</Badge>}</TabsTrigger>
          <TabsTrigger value="reconcile">Reconcile</TabsTrigger>
          <TabsTrigger value="setup">Setup</TabsTrigger>
        </TabsList>

        {/* ------------------------------------------------ ENTRIES */}
        <TabsContent value="entries" className="space-y-3">
          {canApprove && pendingCount > 0 && (
            <div className="rounded-md border border-amber-300 bg-amber-50 p-3 text-sm flex flex-wrap items-center gap-3">
              <span><b>{pendingCount}</b> entr{pendingCount === 1 ? "y is" : "ies are"} waiting for approval. Entries you created yourself must be approved by someone else.</span>
              <Button size="sm" variant="outline" onClick={() => setStatus("PENDING")}>Show pending</Button>
            </div>
          )}
          <Card>
            <CardContent className="pt-4 grid gap-3 sm:grid-cols-2 lg:grid-cols-5 items-end">
              <div><Label>Status</Label>
                <select className={selectCls} value={status} onChange={(e) => setStatus(e.target.value)}>
                  {["ALL", "PENDING", "APPROVED", "REJECTED", "REVERSED"].map((s) => <option key={s} value={s}>{s === "ALL" ? "All" : s.charAt(0) + s.slice(1).toLowerCase()}</option>)}
                </select></div>
              <div><Label>From</Label><Input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></div>
              <div><Label>To</Label><Input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></div>
              <div className="lg:col-span-2"><Label>Search</Label><Input placeholder="Entry no, description or reference" value={q} onChange={(e) => setQ(e.target.value)} /></div>
              <div className="flex gap-2 lg:col-span-5">
                <Button variant="outline" size="sm" onClick={() => download("register", { ...(status !== "ALL" ? { status } : {}), ...(from ? { from } : {}), ...(to ? { to } : {}) }, "xlsx")}>
                  <Download className="h-4 w-4 mr-1" />Export Excel</Button>
                <Button variant="outline" size="sm" onClick={() => download("register", { ...(status !== "ALL" ? { status } : {}), ...(from ? { from } : {}), ...(to ? { to } : {}) }, "csv")}>
                  <Download className="h-4 w-4 mr-1" />Export CSV</Button>
              </div>
            </CardContent>
          </Card>
          <Card><CardContent className="pt-4 overflow-x-auto">
            <Table>
              <TableHeader><TableRow>
                <TableHead>Entry</TableHead><TableHead>Date</TableHead><TableHead>Description</TableHead>
                <TableHead className="text-right">Amount (KES)</TableHead><TableHead>Status</TableHead>
                <TableHead>Created by</TableHead><TableHead>Approved by</TableHead>
              </TableRow></TableHeader>
              <TableBody>
                {entries.length === 0 && <TableRow><TableCell colSpan={7} className="text-center text-muted-foreground py-8">No journal entries yet.</TableCell></TableRow>}
                {entries.map((e) => (
                  <TableRow key={e.id} className="cursor-pointer" onClick={() => openDetail(e.id)}>
                    <TableCell className="font-medium whitespace-nowrap">{e.entry_number}</TableCell>
                    <TableCell className="whitespace-nowrap">{String(e.entry_date)}</TableCell>
                    <TableCell className="max-w-xs truncate">{e.description}</TableCell>
                    <TableCell className="text-right">{fmt(e.total_amount)}</TableCell>
                    <TableCell><Badge className={statusStyle[e.status] || ""}>{e.status === "PENDING" ? "Pending approval" : e.status}</Badge></TableCell>
                    <TableCell>{e.created_by_name}</TableCell>
                    <TableCell>{e.approved_by_name || (e.status === "PENDING" ? "Waiting…" : "—")}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </CardContent></Card>
        </TabsContent>

        {/* ------------------------------------------------ NEW ENTRY */}
        {canPost && (
          <TabsContent value="new">
            <Card>
              <CardHeader><CardTitle>New journal entry</CardTitle></CardHeader>
              <CardContent className="space-y-4">
                <div className="grid gap-3 sm:grid-cols-3">
                  <div><Label>Date</Label><Input type="date" max={today()} value={date} onChange={(e) => setDate(e.target.value)} /></div>
                  <div className="sm:col-span-2"><Label>Description (reason)</Label><Input value={description} onChange={(e) => setDescription(e.target.value)} placeholder="e.g. Member 1013 monthly contribution" /></div>
                  <div><Label>Reference (optional)</Label><Input value={reference} onChange={(e) => setReference(e.target.value)} placeholder="Receipt / voucher no." /></div>
                </div>

                <div className="space-y-2">
                  {lines.map((l, i) => (
                    <div key={i} className="grid gap-2 md:grid-cols-12 items-end border rounded-md p-2">
                      <div className="md:col-span-4"><Label className="text-xs">Account</Label>
                        <select className={selectCls} value={l.accountId} onChange={(e) => setLine(i, { accountId: e.target.value })}>
                          <option value="">Select account…</option>
                          {activeAccounts.map((a) => <option key={a.id} value={a.id}>{a.code} — {a.name}</option>)}
                        </select></div>
                      <div className="md:col-span-2"><Label className="text-xs">Debit / Credit</Label>
                        <select className={selectCls} value={l.side} onChange={(e) => setLine(i, { side: e.target.value as Side })}>
                          <option value="DEBIT">Debit (Dr)</option><option value="CREDIT">Credit (Cr)</option>
                        </select></div>
                      <div className="md:col-span-2"><Label className="text-xs">Amount (KES)</Label>
                        <Input inputMode="decimal" value={l.amount} onChange={(e) => setLine(i, { amount: e.target.value.replace(/[^0-9.]/g, "") })} /></div>
                      <div className="md:col-span-2"><Label className="text-xs">Member no. (optional)</Label>
                        <Input value={l.memberNumber} onChange={(e) => setLine(i, { memberNumber: e.target.value })} /></div>
                      <div className="md:col-span-1"><Label className="text-xs">Narration</Label>
                        <Input value={l.narration} onChange={(e) => setLine(i, { narration: e.target.value })} /></div>
                      <div className="md:col-span-1 flex justify-end">
                        {lines.length > 2 && <Button variant="ghost" size="icon" onClick={() => setLines((p) => p.filter((_, idx) => idx !== i))}><Trash2 className="h-4 w-4" /></Button>}
                      </div>
                    </div>
                  ))}
                  <div className="flex gap-2">
                    <Button variant="outline" size="sm" onClick={addLine}><Plus className="h-4 w-4 mr-1" />Add line</Button>
                    <Button variant="outline" size="sm" onClick={() => setImportOpen(true)}>Paste lines from Excel / CSV</Button>
                  </div>
                </div>

                {lines.some((l) => { const a = accounts.find((x) => String(x.id) === l.accountId); return !!a && (a.code === "2001" || a.code === "3001" || a.code.startsWith("12")); }) && (
                  <div className="rounded-md border border-amber-300 bg-amber-50 p-3 text-sm">
                    <b>This entry touches a member-driven account</b> (member deposits, share capital or a loan account). A journal entry changes the <b>ledger only</b>,
                    not the member's actual savings, shares or loan balance. To change what a member holds, record it on the member (Savings deposit, bulk upload or loan screens);
                    that posts to the ledger by itself. Doing both counts the money twice. For opening balances that come from member records, use account
                    <b> 2900 Opening balance equity</b> as the balancing line. The <b>Reconcile</b> tab shows any difference.
                  </div>
                )}

                <div className={`rounded-md border p-3 text-sm flex flex-wrap gap-x-6 gap-y-1 items-center ${totals.balanced ? "border-green-300 bg-green-50" : "border-amber-300 bg-amber-50"}`}>
                  <span>Total debits: <b>KES {fmt(totals.d)}</b></span>
                  <span>Total credits: <b>KES {fmt(totals.c)}</b></span>
                  <span className="flex items-center gap-1">
                    {totals.balanced ? <><CheckCircle2 className="h-4 w-4 text-green-700" />Balanced</> : <><AlertCircle className="h-4 w-4 text-amber-700" />Difference: <b>KES {fmt(totals.diff)}</b></>}
                  </span>
                </div>

                {(problems.length > 0 || serverProblems.length > 0) && (
                  <ul className="rounded-md border border-red-200 bg-red-50 p-3 text-sm text-red-800 list-disc pl-6 space-y-1">
                    {(serverProblems.length ? serverProblems : problems).map((p, i) => <li key={i}>{p}</li>)}
                  </ul>
                )}

                <div className="flex gap-2">
                  <Button disabled={!canSubmit || busy} onClick={submitEntry}>{busy ? "Submitting…" : "Submit for approval"}</Button>
                  <Button variant="outline" onClick={resetForm}>Clear</Button>
                </div>
                <p className="text-xs text-muted-foreground">The entry stays Pending and does not affect any balance until a different authorised user approves it.</p>
              </CardContent>
            </Card>
          </TabsContent>
        )}

        {/* ------------------------------------------------ TRIAL BALANCE */}
        <TabsContent value="trial" className="space-y-3">
          <Card><CardContent className="pt-4 flex flex-wrap gap-3 items-end">
            <div><Label>Month</Label><Input type="month" onChange={(e) => {
              const v = e.target.value; if (!v) return;
              const [y, m] = v.split("-").map(Number);
              const last = new Date(y, m, 0).getDate();
              setTrialFrom(`${v}-01`); setAsAt(`${v}-${String(last).padStart(2, "0")}`);
            }} /></div>
            <div><Label>From (optional)</Label><Input type="date" value={trialFrom} onChange={(e) => setTrialFrom(e.target.value)} /></div>
            <div><Label>{trialFrom ? "To" : "As at"}</Label><Input type="date" value={asAt} onChange={(e) => setAsAt(e.target.value)} /></div>
            {trialFrom && <Button variant="ghost" onClick={() => setTrialFrom("")}>Clear period</Button>}
            {trialFrom && (
              <label className="flex items-center gap-2 text-sm pb-2">
                <input type="checkbox" checked={hideIdle} onChange={(e) => setHideIdle(e.target.checked)} />
                Hide accounts with no movement in the period
              </label>
            )}
            <Button onClick={loadTrial}>Show</Button>
            <Button variant="outline" onClick={() => download("trial-balance", trialFrom ? { asAt, from: trialFrom } : { asAt }, "xlsx")}><Download className="h-4 w-4 mr-1" />Excel</Button>
            <Button variant="outline" onClick={() => download("trial-balance", trialFrom ? { asAt, from: trialFrom } : { asAt }, "csv")}><Download className="h-4 w-4 mr-1" />CSV</Button>
          </CardContent></Card>
          {trial && (
            <Card><CardContent className="pt-4 overflow-x-auto space-y-3">
              <div className={`rounded-md border p-2 text-sm ${trial.balanced ? "border-green-300 bg-green-50" : "border-red-300 bg-red-50"}`}>
                {trial.balanced ? "Balanced: total debits equal total credits." : `OUT OF BALANCE by KES ${fmt(trial.difference)}. Contact support.`}
              </div>
              <Table>
                {trial.from ? (
                  <TableHeader>
                    <TableRow><TableHead colSpan={3}>{trial.from} to {trial.asAt}</TableHead><TableHead colSpan={2} className="text-center">Opening</TableHead><TableHead colSpan={2} className="text-center">Period movement</TableHead><TableHead colSpan={2} className="text-center">Closing</TableHead></TableRow>
                    <TableRow><TableHead>Code</TableHead><TableHead>Account</TableHead><TableHead>Type</TableHead>
                      <TableHead className="text-right">Debit</TableHead><TableHead className="text-right">Credit</TableHead>
                      <TableHead className="text-right">Debit</TableHead><TableHead className="text-right">Credit</TableHead>
                      <TableHead className="text-right">Debit</TableHead><TableHead className="text-right">Credit</TableHead></TableRow>
                  </TableHeader>
                ) : (
                  <TableHeader><TableRow><TableHead>Code</TableHead><TableHead>Account</TableHead><TableHead>Type</TableHead><TableHead className="text-right">Debit</TableHead><TableHead className="text-right">Credit</TableHead></TableRow></TableHeader>
                )}
                <TableBody>
                  {(trial.from && hideIdle ? trial.rows.filter((r: any) => Number(r.period_debit) || Number(r.period_credit)) : trial.rows).length === 0 && <TableRow><TableCell colSpan={trial.from ? 9 : 5} className="text-center text-muted-foreground py-6">No approved postings {trial.from ? "in this period" : "yet"}.</TableCell></TableRow>}
                  {(trial.from && hideIdle ? trial.rows.filter((r: any) => Number(r.period_debit) || Number(r.period_credit)) : trial.rows).map((r: any) => (
                    <TableRow key={r.id}><TableCell>{r.code}</TableCell><TableCell>{r.name}</TableCell><TableCell>{r.account_type}</TableCell>
                      {trial.from && (<>
                        <TableCell className="text-right">{Number(r.opening_debit) ? fmt(r.opening_debit) : ""}</TableCell>
                        <TableCell className="text-right">{Number(r.opening_credit) ? fmt(r.opening_credit) : ""}</TableCell>
                        <TableCell className="text-right">{Number(r.period_debit) ? fmt(r.period_debit) : ""}</TableCell>
                        <TableCell className="text-right">{Number(r.period_credit) ? fmt(r.period_credit) : ""}</TableCell>
                      </>)}
                      <TableCell className="text-right">{Number(r.debit_balance) ? fmt(r.debit_balance) : ""}</TableCell>
                      <TableCell className="text-right">{Number(r.credit_balance) ? fmt(r.credit_balance) : ""}</TableCell></TableRow>
                  ))}
                  {(() => {
                    const hidden = trial.from && hideIdle;
                    const vis = hidden ? trial.rows.filter((r: any) => Number(r.period_debit) || Number(r.period_credit)) : trial.rows;
                    const s = (k: string) => vis.reduce((t: number, r: any) => t + Number(r[k] || 0), 0);
                    return (
                      <TableRow className="font-bold"><TableCell colSpan={3}>TOTAL</TableCell>
                        {trial.from && (<>
                          <TableCell className="text-right">{fmt(hidden ? s("opening_debit") : trial.openingDebit)}</TableCell><TableCell className="text-right">{fmt(hidden ? s("opening_credit") : trial.openingCredit)}</TableCell>
                          <TableCell className="text-right">{fmt(trial.periodDebit)}</TableCell><TableCell className="text-right">{fmt(trial.periodCredit)}</TableCell>
                        </>)}
                        <TableCell className="text-right">{fmt(hidden ? s("debit_balance") : trial.totalDebit)}</TableCell><TableCell className="text-right">{fmt(hidden ? s("credit_balance") : trial.totalCredit)}</TableCell></TableRow>
                    );
                  })()}
                </TableBody>
              </Table>
            </CardContent></Card>
          )}
        </TabsContent>

        {/* ------------------------------------------------ STATEMENTS */}
        <TabsContent value="statements" className="space-y-3">
          <Card><CardContent className="pt-4 flex flex-wrap gap-3 items-end">
            <div><Label>Income statement from</Label><Input type="date" value={incFrom} onChange={(e) => setIncFrom(e.target.value)} /></div>
            <div><Label>To / balance sheet as at</Label><Input type="date" value={asAt} onChange={(e) => setAsAt(e.target.value)} /></div>
            <Button onClick={loadBs}>Balance sheet</Button>
            <Button onClick={loadInc}>Income statement</Button>
            <Button variant="outline" onClick={() => download("balance-sheet", { asAt }, "xlsx")}><Download className="h-4 w-4 mr-1" />Balance sheet Excel</Button>
            <Button variant="outline" onClick={() => download("income-statement", { from: incFrom, to: asAt }, "xlsx")}><Download className="h-4 w-4 mr-1" />Income statement Excel</Button>
          </CardContent></Card>
          {inc && (
            <Card><CardHeader><CardTitle className="text-base">Income statement {inc.from} to {inc.to}</CardTitle></CardHeader>
              <CardContent className="space-y-3">
                <StmtSection title="Revenue" rows={inc.revenue} total={inc.totalRevenue} />
                <StmtSection title="Expenses" rows={inc.expenses} total={inc.totalExpenses} />
                <div className="flex justify-between font-bold border-t pt-2"><span>Surplus / (deficit)</span><span>KES {fmt(inc.surplus)}</span></div>
              </CardContent></Card>
          )}
          {bs && (
            <Card><CardHeader><CardTitle className="text-base">Balance sheet as at {bs.asAt}</CardTitle></CardHeader>
              <CardContent className="space-y-3">
                <div className={`rounded-md border p-2 text-sm ${bs.balanced ? "border-green-300 bg-green-50" : "border-red-300 bg-red-50"}`}>
                  {bs.balanced ? "Balanced: assets equal liabilities plus equity." : `OUT OF BALANCE by KES ${fmt(bs.difference)}. Check for unposted transactions or entries outside the chart.`}
                </div>
                <StmtSection title="Assets" rows={bs.assets} total={bs.totalAssets} />
                <StmtSection title="Liabilities" rows={bs.liabilities} total={bs.totalLiabilities} />
                <StmtSection title="Equity" rows={bs.equity} total={bs.totalEquity} />
                <div className="flex justify-between text-sm"><span>Surplus not yet closed to reserves</span><span>KES {fmt(bs.surplusNotClosed)}</span></div>
                <div className="flex justify-between font-bold border-t pt-2"><span>Total liabilities and equity</span><span>KES {fmt(bs.totalLiabilitiesAndEquity)}</span></div>
              </CardContent></Card>
          )}
        </TabsContent>

        {/* ------------------------------------------------ UNPOSTED */}
        <TabsContent value="unposted" className="space-y-3">
          <Card><CardContent className="pt-4 space-y-3">
            <p className="text-sm text-muted-foreground">
              Every deposit, withdrawal, loan disbursement, repayment, interest and fee recorded in the system is posted to the ledger automatically.
              Anything listed here has <b>not</b> reached the ledger yet, with the reason. Fix the reason (usually a missing account or rule in Setup), then post.
            </p>
            <div className="flex gap-2 items-center">
              <b>{unposted?.count ?? 0}</b> transaction(s) not in the ledger
              {canPost && <Button size="sm" disabled={busy || !unposted?.count} onClick={postUnposted}>Post all that are ready</Button>}
              <Button size="sm" variant="outline" onClick={loadSetup}>Refresh</Button>
            </div>
          </CardContent></Card>
          {unposted && unposted.rows.length > 0 && (
            <Card><CardContent className="pt-4 overflow-x-auto">
              <Table>
                <TableHeader><TableRow><TableHead>#</TableHead><TableHead>Date</TableHead><TableHead>Type</TableHead><TableHead>Member</TableHead><TableHead className="text-right">Amount</TableHead><TableHead>Status</TableHead></TableRow></TableHeader>
                <TableBody>
                  {unposted.rows.map((r) => (
                    <TableRow key={r.id}>
                      <TableCell>{r.id}</TableCell><TableCell className="whitespace-nowrap">{String(r.transaction_date).slice(0, 10)}</TableCell>
                      <TableCell>{String(r.transaction_type).replace(/_/g, " ")}</TableCell>
                      <TableCell>{r.member_number} {r.full_name}</TableCell>
                      <TableCell className="text-right">{fmt(r.amount)}</TableCell>
                      <TableCell className={r.ready ? "text-green-700" : "text-red-700"}>{r.reason}</TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </CardContent></Card>
          )}
        </TabsContent>

        {/* ------------------------------------------------ RECONCILE */}
        <TabsContent value="reconcile" className="space-y-3">
          <Card><CardContent className="pt-4 space-y-2">
            <p className="text-sm text-muted-foreground">
              Compares the ledger with what the system itself holds: member savings, member shares and the loan book. A difference means money
              moved in one place but not the other (for example a journal entry that was never entered on the member, or a balance changed outside a transaction).
            </p>
            <Button size="sm" variant="outline" disabled={reconLoading} onClick={loadRecon}>{reconLoading ? "Checking…" : "Run again"}</Button>
          </CardContent></Card>
          {recon && (
            <>
              <div className={`rounded-md border p-3 text-sm ${recon.allClear ? "border-green-300 bg-green-50" : "border-amber-300 bg-amber-50"}`}>
                {recon.allClear ? "Everything agrees: the ledger matches the member records and the loan book, the suspense account is clear, and nothing is unposted."
                  : "Something needs attention. See the differences below."}
              </div>
              {canPost && recon.checks.some((c: any) => String(c.name).startsWith("Loan book - ") && !c.matches) && (
                <div className="rounded-md border border-amber-300 bg-amber-50 p-3 text-sm flex flex-wrap items-center gap-3">
                  <span className="flex-1 min-w-[16rem]">
                    The loan balances are not on their own accounts yet (for example Emergency loans still sit on the Normal loan account).
                    Moving them makes the trial balance and its export show Normal loan, Emergency loan 1 and Emergency loan 2 on separate lines.
                  </span>
                  <Button size="sm" disabled={busy} onClick={reallocateLoans}>Move loans to their own accounts</Button>
                </div>
              )}
              <Card><CardContent className="pt-4 overflow-x-auto">
                <Table>
                  <TableHeader><TableRow><TableHead>Check</TableHead><TableHead className="text-right">Ledger</TableHead><TableHead className="text-right">System records</TableHead><TableHead className="text-right">Difference</TableHead><TableHead>Result</TableHead></TableRow></TableHeader>
                  <TableBody>
                    {recon.checks.map((c: any) => (
                      <TableRow key={c.name}>
                        <TableCell><b>{c.name}</b><div className="text-xs text-muted-foreground">{c.detail}</div></TableCell>
                        <TableCell className="text-right">{fmt(c.ledger)}</TableCell>
                        <TableCell className="text-right">{fmt(c.system)}</TableCell>
                        <TableCell className="text-right">{fmt(c.difference)}</TableCell>
                        <TableCell className={c.matches ? "text-green-700" : "text-red-700"}>{c.matches ? "Agrees" : "Differs"}</TableCell>
                      </TableRow>
                    ))}
                    <TableRow>
                      <TableCell>
                        <b>Opening balance equity (2900)</b>
                        <div className="text-xs text-muted-foreground">Opening balances wait here until the real assets behind them (bank, funds, investments) are entered. It should be zero once the accountants' opening entry is in. A migrated loan book clears its own part automatically.</div>
                        {canPost && recon.suspenseExists && Number(recon.suspenseBalance) !== 0 && (
                          <Button size="sm" variant="outline" className="mt-2" onClick={prepareOpeningEntry}>Prepare the opening entry</Button>
                        )}
                      </TableCell>
                      <TableCell className="text-right" colSpan={3}>{recon.suspenseExists ? fmt(recon.suspenseBalance) : "Account 2900 not found"}</TableCell>
                      <TableCell className={recon.suspenseExists && Number(recon.suspenseBalance) === 0 ? "text-green-700" : "text-amber-700"}>{recon.suspenseExists && Number(recon.suspenseBalance) === 0 ? "Clear" : "Open"}</TableCell>
                    </TableRow>
                    <TableRow>
                      <TableCell><b>Transactions not yet in the ledger</b></TableCell>
                      <TableCell className="text-right" colSpan={3}>{recon.unposted}</TableCell>
                      <TableCell className={recon.unposted === 0 ? "text-green-700" : "text-red-700"}>{recon.unposted === 0 ? "None" : "See Unposted tab"}</TableCell>
                    </TableRow>
                  </TableBody>
                </Table>
              </CardContent></Card>
              {recon.members.length > 0 && (
                <Card><CardHeader><CardTitle className="text-base">Members where the ledger and the member record differ ({recon.members.length})</CardTitle></CardHeader>
                  <CardContent className="overflow-x-auto">
                    <Table>
                      <TableHeader><TableRow><TableHead>Member</TableHead><TableHead className="text-right">Savings (system)</TableHead><TableHead className="text-right">Savings (ledger)</TableHead><TableHead className="text-right">Shares (system)</TableHead><TableHead className="text-right">Shares (ledger)</TableHead></TableRow></TableHeader>
                      <TableBody>
                        {recon.members.map((m: any) => (
                          <TableRow key={m.member_number}>
                            <TableCell>{m.member_number} {m.full_name}</TableCell>
                            <TableCell className="text-right">{fmt(m.system_savings)}</TableCell>
                            <TableCell className={`text-right ${Number(m.savings_difference) ? "text-red-700 font-semibold" : ""}`}>{fmt(m.ledger_savings)}</TableCell>
                            <TableCell className="text-right">{fmt(m.system_shares)}</TableCell>
                            <TableCell className={`text-right ${Number(m.shares_difference) ? "text-red-700 font-semibold" : ""}`}>{fmt(m.ledger_shares)}</TableCell>
                          </TableRow>
                        ))}
                      </TableBody>
                    </Table>
                    <p className="text-xs text-muted-foreground mt-2">Fix a difference at its source: record the missing deposit on the member (it then posts to the ledger by itself), or correct the ledger with a journal entry tagged with the member number.</p>
                  </CardContent></Card>
              )}
            </>
          )}
        </TabsContent>

        {/* ------------------------------------------------ SETUP */}
        <TabsContent value="setup" className="space-y-4">
          <Card><CardHeader><CardTitle className="text-base">Approval and period close</CardTitle></CardHeader>
            <CardContent className="space-y-3">
              <div>
                <Label>Roles that can approve or reject journal entries (never the person who created the entry)</Label>
                <div className="flex flex-wrap gap-4 mt-1">
                  {["ADMIN", "TREASURER", "CREDIT_COMMITTEE", "AUDITOR"].map((r) => (
                    <label key={r} className="flex items-center gap-2 text-sm">
                      <input type="checkbox" disabled={!isAdmin || !settings} checked={!!settings?.approverRoles.includes(r)}
                        onChange={(e) => settings && saveSettings({ ...settings, approverRoles: e.target.checked ? [...settings.approverRoles, r] : settings.approverRoles.filter((x) => x !== r) })} />
                      {r.replace("_", " ")}
                    </label>
                  ))}
                </div>
              </div>
              <div className="max-w-xs">
                <Label>Books closed through (entries on or before this date are refused)</Label>
                <Input type="date" disabled={!isAdmin || !settings} value={settings?.lockedThrough || ""}
                  onChange={(e) => settings && saveSettings({ ...settings, lockedThrough: e.target.value })} />
                <p className="text-xs text-muted-foreground mt-1">Leave empty for no lock. Clear it to reopen a period.</p>
              </div>
              {!isAdmin && <p className="text-xs text-muted-foreground">Only an Admin can change these settings.</p>}
            </CardContent></Card>

          <Card><CardHeader><CardTitle className="text-base">Automatic posting rules</CardTitle></CardHeader>
            <CardContent className="overflow-x-auto space-y-2">
              <p className="text-sm text-muted-foreground">What the system debits and credits for each kind of transaction. {"{LOAN}"} means the loan account of that loan's product (set below). Changes apply to new transactions; they never rewrite posted entries.</p>
              <Table>
                <TableHeader><TableRow><TableHead>Transaction</TableHead><TableHead>Debit</TableHead><TableHead>Credit</TableHead><TableHead>On</TableHead></TableRow></TableHeader>
                <TableBody>
                  {rules?.rules.map((r) => {
                    const isDefault = r.rule_key === "LOAN_DEFAULT_ACCOUNT";
                    const opts = (cur: string) => (
                      <>
                        {(r.rule_key.startsWith("LOAN") || r.rule_key === "LOAN_DEFAULT_DEBIT") && !isDefault && <option value="{LOAN}">{"{LOAN}"} (loan account of the product)</option>}
                        {activeAccounts.map((a) => <option key={a.id} value={a.code}>{a.code} — {a.name}</option>)}
                        {!activeAccounts.some((a) => a.code === cur) && cur !== "{LOAN}" && <option value={cur}>{cur} (not found)</option>}
                      </>
                    );
                    return (
                      <TableRow key={r.rule_key}>
                        <TableCell>{r.label}</TableCell>
                        <TableCell><select className={selectCls} disabled={!isAdmin} value={r.debit_code} onChange={(e) => saveRule(r, { debitCode: e.target.value })}>{opts(r.debit_code)}</select></TableCell>
                        <TableCell>{isDefault ? "—" : <select className={selectCls} disabled={!isAdmin} value={r.credit_code} onChange={(e) => saveRule(r, { creditCode: e.target.value })}>{opts(r.credit_code)}</select>}</TableCell>
                        <TableCell><input type="checkbox" disabled={!isAdmin} checked={!!r.enabled} onChange={(e) => saveRule(r, { enabled: e.target.checked })} /></TableCell>
                      </TableRow>
                    );
                  })}
                </TableBody>
              </Table>
            </CardContent></Card>

          <Card><CardHeader><CardTitle className="text-base">Loan accounts by loan product</CardTitle></CardHeader>
            <CardContent className="overflow-x-auto">
              <Table>
                <TableHeader><TableRow><TableHead>Loan product</TableHead><TableHead>Ledger account</TableHead></TableRow></TableHeader>
                <TableBody>
                  {rules?.loanProducts.map((p) => (
                    <TableRow key={p.loan_product_id}>
                      <TableCell>{p.product_name}</TableCell>
                      <TableCell>
                        <select className={selectCls} disabled={!isAdmin} value={p.gl_code || ""} onChange={(e) => saveLoanProduct(p.loan_product_id, e.target.value)}>
                          <option value="">Use the default loan account</option>
                          {activeAccounts.map((a) => <option key={a.id} value={a.code}>{a.code} — {a.name}</option>)}
                        </select>
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </CardContent></Card>
        </TabsContent>

        {/* ------------------------------------------------ LEDGERS */}
        <TabsContent value="ledger" className="space-y-3">
          <Card><CardContent className="pt-4 grid gap-3 sm:grid-cols-2 lg:grid-cols-5 items-end">
            <div className="lg:col-span-2"><Label>Account ledger</Label>
              <select className={selectCls} value={ledgerAccount} onChange={(e) => { setLedgerAccount(e.target.value); setLedgerMember(""); }}>
                <option value="">Select account…</option>
                {accounts.map((a) => <option key={a.id} value={a.id}>{a.code} — {a.name}</option>)}
              </select></div>
            <div><Label>…or member number</Label><Input value={ledgerMember} onChange={(e) => { setLedgerMember(e.target.value); setLedgerAccount(""); }} /></div>
            <div><Label>From</Label><Input type="date" value={ledgerFrom} onChange={(e) => setLedgerFrom(e.target.value)} /></div>
            <div><Label>To</Label><Input type="date" value={ledgerTo} onChange={(e) => setLedgerTo(e.target.value)} /></div>
            <div className="flex gap-2 lg:col-span-5">
              <Button onClick={loadLedger}>Show</Button>
              <Button variant="outline" onClick={() => {
                const ex: Record<string, string> = { ...(ledgerFrom ? { from: ledgerFrom } : {}), ...(ledgerTo ? { to: ledgerTo } : {}) };
                if (ledgerMember.trim()) download("member", { ...ex, memberNumber: ledgerMember.trim() }, "xlsx");
                else if (ledgerAccount) download("ledger", { ...ex, accountId: ledgerAccount }, "xlsx");
                else toast({ title: "Choose an account or enter a member number", variant: "destructive" });
              }}><Download className="h-4 w-4 mr-1" />Excel</Button>
            </div>
          </CardContent></Card>
          {ledger && (
            <Card>
              <CardHeader><CardTitle className="text-base">
                {ledger.kind === "account" ? `${ledger.account.code} — ${ledger.account.name}` : `Member ${ledger.member.member_number} — ${ledger.member.full_name}`}
              </CardTitle></CardHeader>
              <CardContent className="overflow-x-auto">
                {ledger.kind === "account" && (
                  <p className="text-sm mb-2">Opening balance: <b>{fmt(ledger.openingBalance)}</b> · Closing balance: <b>{fmt(ledger.closingBalance)}</b> ({ledger.normalSide.toLowerCase()} account)</p>
                )}
                <Table>
                  <TableHeader><TableRow>
                    <TableHead>Date</TableHead><TableHead>Entry</TableHead><TableHead>Description</TableHead>
                    {ledger.kind === "member" && <TableHead>Account</TableHead>}
                    <TableHead className="text-right">Debit</TableHead><TableHead className="text-right">Credit</TableHead>
                    {ledger.kind === "account" && <TableHead className="text-right">Balance</TableHead>}
                  </TableRow></TableHeader>
                  <TableBody>
                    {ledger.rows.length === 0 && <TableRow><TableCell colSpan={7} className="text-center text-muted-foreground py-6">No approved postings in this period.</TableCell></TableRow>}
                    {ledger.rows.map((r: any, i: number) => (
                      <TableRow key={i}><TableCell className="whitespace-nowrap">{String(r.entry_date)}</TableCell><TableCell className="whitespace-nowrap">{r.entry_number}</TableCell>
                        <TableCell className="max-w-xs truncate">{r.description}</TableCell>
                        {ledger.kind === "member" && <TableCell>{r.account_code} {r.account_name}</TableCell>}
                        <TableCell className="text-right">{Number(r.debit) ? fmt(r.debit) : ""}</TableCell>
                        <TableCell className="text-right">{Number(r.credit) ? fmt(r.credit) : ""}</TableCell>
                        {ledger.kind === "account" && <TableCell className="text-right">{fmt(r.balance)}</TableCell>}</TableRow>
                    ))}
                  </TableBody>
                </Table>
              </CardContent>
            </Card>
          )}
        </TabsContent>
      </Tabs>

      <Dialog open={importOpen} onOpenChange={setImportOpen}>
        <DialogContent className="max-w-2xl">
          <DialogHeader><DialogTitle>Paste lines from Excel / CSV</DialogTitle></DialogHeader>
          <p className="text-sm text-muted-foreground">One line per row: <b>account code, debit, credit, member no (optional), narration (optional)</b>. Put the amount in either the debit or the credit column. Useful for opening balances.</p>
          <textarea className="w-full h-56 rounded-md border border-input bg-background p-2 text-sm font-mono" value={importText} onChange={(e) => setImportText(e.target.value)}
            placeholder={"1301,5000,,,\n2001,,5000,1013,Monthly contribution"} />
          <Button onClick={importLines} disabled={!importText.trim()}>Load lines</Button>
        </DialogContent>
      </Dialog>

      {/* ------------------------------------------------ DETAIL */}
      <Dialog open={!!detail} onOpenChange={(o) => !o && setDetail(null)}>
        <DialogContent className="max-w-3xl max-h-[90vh] overflow-y-auto">
          {detail && (
            <>
              <DialogHeader><DialogTitle className="flex items-center gap-2">
                {detail.entry_number}<Badge className={statusStyle[detail.status] || ""}>{detail.status}</Badge>
              </DialogTitle></DialogHeader>
              <div className="text-sm space-y-1">
                <p><b>Date:</b> {String(detail.entry_date)} · <b>Source:</b> {detail.source_type}{detail.reference ? <> · <b>Ref:</b> {detail.reference}</> : null}</p>
                <p><b>Description:</b> {detail.description}</p>
                <p><b>Created by:</b> {detail.created_by_name} on {String(detail.created_at).replace("T", " ").slice(0, 16)}
                  {detail.approved_by_name && <> · <b>{detail.status === "REJECTED" ? "Rejected by" : "Approved by"}:</b> {detail.approved_by_name}</>}</p>
                {detail.rejection_reason && <p className="text-red-700"><b>Rejection reason:</b> {detail.rejection_reason}</p>}
              </div>
              <Table>
                <TableHeader><TableRow><TableHead>Account</TableHead><TableHead>Member</TableHead><TableHead className="text-right">Debit</TableHead><TableHead className="text-right">Credit</TableHead></TableRow></TableHeader>
                <TableBody>
                  {detail.lines.map((l: any) => (
                    <TableRow key={l.line_no}>
                      <TableCell>{l.account_code} — {l.account_name}{l.narration ? <div className="text-xs text-muted-foreground">{l.narration}</div> : null}</TableCell>
                      <TableCell>{l.member_number ? `${l.member_number} ${l.member_name || ""}` : "—"}</TableCell>
                      <TableCell className="text-right">{Number(l.debit) ? fmt(l.debit) : ""}</TableCell>
                      <TableCell className="text-right">{Number(l.credit) ? fmt(l.credit) : ""}</TableCell>
                    </TableRow>
                  ))}
                  <TableRow className="font-bold"><TableCell colSpan={2}>Total</TableCell>
                    <TableCell className="text-right">{fmt(detail.lines.reduce((s: number, l: any) => s + Number(l.debit), 0))}</TableCell>
                    <TableCell className="text-right">{fmt(detail.lines.reduce((s: number, l: any) => s + Number(l.credit), 0))}</TableCell></TableRow>
                </TableBody>
              </Table>

              <div className="text-sm">
                <p className="font-semibold mb-1">History</p>
                <ul className="space-y-1">
                  {detail.history.map((h: any, i: number) => (
                    <li key={i} className="text-muted-foreground">{String(h.created_at).replace("T", " ").slice(0, 16)} — <b>{h.action}</b> by {h.actor_name}{h.note ? `: ${h.note}` : ""}</li>
                  ))}
                </ul>
              </div>

              {canApprove && detail.status === "PENDING" && (
                <div className="space-y-2 border-t pt-3">
                  {iAmCreator && <p className="text-sm text-amber-700">You created this entry, so another user must approve it.</p>}
                  <Input placeholder="Reason (required to reject)" value={actionNote} onChange={(e) => setActionNote(e.target.value)} />
                  <div className="flex gap-2">
                    <Button disabled={busy || !!iAmCreator} onClick={() => act("approve")}>Approve & post</Button>
                    <Button variant="destructive" disabled={busy || actionNote.trim().length < 3} onClick={() => act("reject")}>Reject</Button>
                  </div>
                </div>
              )}
              {canPost && detail.status === "APPROVED" && !detail.reverses_entry_id && !detail.reversed_by_entry_id && (
                <div className="space-y-2 border-t pt-3">
                  <Input placeholder="Reason for reversal (required)" value={actionNote} onChange={(e) => setActionNote(e.target.value)} />
                  <Button variant="outline" disabled={busy || actionNote.trim().length < 3} onClick={() => act("reverse")}>Create reversal entry</Button>
                  <p className="text-xs text-muted-foreground">Posted entries cannot be edited. A reversal swaps every debit and credit and must itself be approved.</p>
                </div>
              )}
            </>
          )}
        </DialogContent>
      </Dialog>
    </div>
  );
}

function StmtSection({ title, rows, total }: { title: string; rows: { code: string; name: string; amount: number | string }[]; total: number | string }) {
  return (
    <div>
      <p className="font-semibold mb-1">{title}</p>
      {rows.length === 0 && <p className="text-sm text-muted-foreground">Nothing posted yet.</p>}
      {rows.map((r) => (
        <div key={r.code} className="flex justify-between text-sm py-0.5"><span>{r.code} — {r.name}</span><span>{fmt(r.amount)}</span></div>
      ))}
      <div className="flex justify-between font-semibold border-t mt-1 pt-1"><span>Total {title.toLowerCase()}</span><span>KES {fmt(total)}</span></div>
    </div>
  );
}
