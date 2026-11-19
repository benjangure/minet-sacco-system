import { useCallback, useEffect, useState } from "react";
import { useAuth } from "@/contexts/AuthContext";
import { useRefresh } from "@/contexts/RefreshContext";
import { useToast } from "@/hooks/use-toast";
import { formatCurrency } from "@/lib/utils";
import api from "@/config/api";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Textarea } from "@/components/ui/textarea";
import { Badge } from "@/components/ui/badge";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Info } from "lucide-react";

interface Row {
  id: number;
  member_id: number;
  member_number: string;
  full_name: string;
  loan_number: string | null;
  amount: number;
  status: "HELD" | "REFUNDED" | "MOVED_TO_SAVINGS";
  source: string;
  note: string | null;
  received_date: string;
  settled_at: string | null;
  settlement_note: string | null;
}

const statusLabel: Record<string, string> = {
  HELD: "Held",
  REFUNDED: "Refunded",
  MOVED_TO_SAVINGS: "Moved to savings",
};
const statusStyle: Record<string, string> = {
  HELD: "bg-amber-100 text-amber-800",
  REFUNDED: "bg-gray-200 text-gray-700",
  MOVED_TO_SAVINGS: "bg-green-100 text-green-800",
};
const sourceLabel: Record<string, string> = { REPAYMENT: "Repayment screen", BULK_UPLOAD: "Bulk upload", MANUAL: "Recorded manually" };

const today = () => new Date().toISOString().split("T")[0];

export default function LoanOverpayments() {
  const { session } = useAuth();
  const { refreshKey } = useRefresh();
  const { toast } = useToast();
  const role = String(session?.user?.role || "").toUpperCase();
  const canSettle = role === "TREASURER" || role === "ADMIN";

  const [status, setStatus] = useState("HELD");
  const [rows, setRows] = useState<Row[]>([]);
  const [heldTotal, setHeldTotal] = useState(0);
  const [loading, setLoading] = useState(false);

  const [action, setAction] = useState<{ row: Row; kind: "refund" | "savings" } | null>(null);
  const [actionNote, setActionNote] = useState("");
  const [busy, setBusy] = useState(false);

  const [recordOpen, setRecordOpen] = useState(false);
  const [rec, setRec] = useState({ loanNumber: "", amount: "", date: today(), note: "", onLoan: true });

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const res = await api.get("/loan-overpayments", { params: { status } });
      setRows(res.data?.data?.rows || []);
      setHeldTotal(Number(res.data?.data?.heldTotal || 0));
    } catch (err: any) {
      toast({ title: "Could not load", description: err.response?.data?.message || "Try again.", variant: "destructive" });
    } finally {
      setLoading(false);
    }
  }, [status, toast]);

  useEffect(() => {
    load();
  }, [load, refreshKey]);

  async function settle() {
    if (!action) return;
    setBusy(true);
    try {
      const path = action.kind === "refund" ? "refund" : "move-to-savings";
      const res = await api.post(`/loan-overpayments/${action.row.id}/${path}`, { note: actionNote.trim() || null });
      toast({ title: res.data?.success ? "Done" : "Not done", description: res.data?.message });
      setAction(null);
      setActionNote("");
      load();
    } catch (err: any) {
      toast({ title: "Could not complete", description: err.response?.data?.message || "Try again.", variant: "destructive" });
    } finally {
      setBusy(false);
    }
  }

  async function record() {
    setBusy(true);
    try {
      const res = await api.post("/loan-overpayments/record", {
        loanNumber: rec.loanNumber.trim(),
        amount: Number(rec.amount),
        date: rec.date,
        note: rec.note.trim() || null,
        alreadyOnLoanAccount: rec.onLoan,
      });
      toast({ title: "Recorded", description: res.data?.message });
      setRecordOpen(false);
      setRec({ loanNumber: "", amount: "", date: today(), note: "", onLoan: true });
      setStatus("HELD");
      load();
    } catch (err: any) {
      toast({ title: "Could not record", description: err.response?.data?.message || "Check the details and try again.", variant: "destructive" });
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="p-6 space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">Loan Overpayments</h1>
          <p className="text-muted-foreground mt-1">
            Money received on a loan beyond what was owed. It belongs to the member, so it is held here and refunded (the default),
            or moved to the member's savings if they ask.
          </p>
        </div>
        {canSettle && <Button onClick={() => setRecordOpen(true)}>Record an overpayment</Button>}
      </div>

      <Card>
        <CardContent className="pt-4 flex flex-wrap items-center gap-6">
          <div>
            <div className="text-sm text-muted-foreground">Held for members now</div>
            <div className="text-2xl font-bold text-amber-700">{formatCurrency(heldTotal)}</div>
          </div>
          <div className="flex items-center gap-2">
            <Label htmlFor="status" className="text-sm">Show</Label>
            <select
              id="status"
              value={status}
              onChange={(e) => setStatus(e.target.value)}
              className="h-10 rounded-md border border-input bg-background px-2 text-sm"
            >
              <option value="HELD">Still held</option>
              <option value="REFUNDED">Refunded</option>
              <option value="MOVED_TO_SAVINGS">Moved to savings</option>
              <option value="ALL">All</option>
            </select>
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>{status === "ALL" ? "All overpayments" : statusLabel[status] || "Overpayments"}</CardTitle>
          <CardDescription>{loading ? "Loading..." : `${rows.length} record${rows.length === 1 ? "" : "s"}`}</CardDescription>
        </CardHeader>
        <CardContent className="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Received</TableHead>
                <TableHead>Member</TableHead>
                <TableHead>Loan</TableHead>
                <TableHead className="text-right">Amount</TableHead>
                <TableHead>Status</TableHead>
                <TableHead>How it arose</TableHead>
                {canSettle && <TableHead></TableHead>}
              </TableRow>
            </TableHeader>
            <TableBody>
              {rows.length === 0 && !loading && (
                <TableRow>
                  <TableCell colSpan={canSettle ? 7 : 6} className="text-center text-muted-foreground py-8">
                    Nothing here.
                  </TableCell>
                </TableRow>
              )}
              {rows.map((r) => (
                <TableRow key={r.id}>
                  <TableCell>{r.received_date}</TableCell>
                  <TableCell>
                    <div className="font-medium">{r.full_name}</div>
                    <div className="text-xs text-muted-foreground">{r.member_number}</div>
                  </TableCell>
                  <TableCell>{r.loan_number || "-"}</TableCell>
                  <TableCell className="text-right font-medium">{formatCurrency(r.amount)}</TableCell>
                  <TableCell><Badge className={statusStyle[r.status]}>{statusLabel[r.status]}</Badge></TableCell>
                  <TableCell className="text-xs max-w-xs">
                    <div>{sourceLabel[r.source] || r.source}</div>
                    {r.note && <div className="text-muted-foreground">{r.note}</div>}
                    {r.settlement_note && <div className="text-muted-foreground">Settled: {r.settlement_note}</div>}
                  </TableCell>
                  {canSettle && (
                    <TableCell className="text-right whitespace-nowrap">
                      {r.status === "HELD" && (
                        <>
                          <Button size="sm" onClick={() => { setAction({ row: r, kind: "refund" }); setActionNote(""); }}>Refund</Button>
                          <Button size="sm" variant="outline" className="ml-2" onClick={() => { setAction({ row: r, kind: "savings" }); setActionNote(""); }}>
                            Move to savings
                          </Button>
                        </>
                      )}
                    </TableCell>
                  )}
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </CardContent>
      </Card>

      {/* Refund / move to savings */}
      <Dialog open={!!action} onOpenChange={(o) => { if (!o) setAction(null); }}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{action?.kind === "refund" ? "Refund to the member" : "Move to the member's savings"}</DialogTitle>
            <DialogDescription>
              {action && `${action.row.full_name} (${action.row.member_number}) - ${formatCurrency(action.row.amount)}`}
            </DialogDescription>
          </DialogHeader>
          <div className="space-y-3">
            <Alert>
              <Info className="h-4 w-4" />
              <AlertDescription className="text-sm">
                {action?.kind === "refund"
                  ? "This records the refund in the books. Pay the member (bank or M-Pesa) and write the payment reference below."
                  : "Do this only because the member asked. The amount is added to their savings and taken off what the sacco owes them. This cannot be undone."}
              </AlertDescription>
            </Alert>
            <Label htmlFor="actionNote">{action?.kind === "refund" ? "Payment reference / note" : "Note (for example who asked, and when)"}</Label>
            <Textarea id="actionNote" rows={3} value={actionNote} onChange={(e) => setActionNote(e.target.value)} />
            <div className="flex justify-end gap-2">
              <Button variant="outline" onClick={() => setAction(null)} disabled={busy}>Cancel</Button>
              <Button onClick={settle} disabled={busy}>
                {busy ? "Working..." : action?.kind === "refund" ? "Confirm refund" : "Confirm move to savings"}
              </Button>
            </div>
          </div>
        </DialogContent>
      </Dialog>

      {/* Record one that is not in the system yet */}
      <Dialog open={recordOpen} onOpenChange={setRecordOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>Record an overpayment</DialogTitle>
            <DialogDescription>For money received on a loan that the system does not yet show as held for the member.</DialogDescription>
          </DialogHeader>
          <div className="space-y-3">
            <div>
              <Label htmlFor="loanNo">Loan number</Label>
              <Input id="loanNo" value={rec.loanNumber} onChange={(e) => setRec({ ...rec, loanNumber: e.target.value })} placeholder="e.g. LN-2025-00123" />
            </div>
            <div className="grid grid-cols-2 gap-3">
              <div>
                <Label htmlFor="amt">Amount (KES)</Label>
                <Input id="amt" type="number" min="0" step="0.01" value={rec.amount} onChange={(e) => setRec({ ...rec, amount: e.target.value })} />
              </div>
              <div>
                <Label htmlFor="rdate">Date received</Label>
                <Input id="rdate" type="date" max={today()} value={rec.date} onChange={(e) => setRec({ ...rec, date: e.target.value })} />
              </div>
            </div>
            <div>
              <Label htmlFor="rnote">Note</Label>
              <Input id="rnote" value={rec.note} onChange={(e) => setRec({ ...rec, note: e.target.value })} placeholder="e.g. paid at the bank and salary deduction also ran" />
            </div>
            <label className="flex items-start gap-2 text-sm">
              <input type="checkbox" className="mt-1" checked={rec.onLoan} onChange={(e) => setRec({ ...rec, onLoan: e.target.checked })} />
              <span>
                <b>The ledger already shows this on the loan account</b> (the loan has a minus balance). Tick this to move it off the loan
                and into "Loan overpayments payable". Leave it unticked if the money was never put in the books.
              </span>
            </label>
            <div className="flex justify-end gap-2">
              <Button variant="outline" onClick={() => setRecordOpen(false)} disabled={busy}>Cancel</Button>
              <Button onClick={record} disabled={busy || !rec.loanNumber.trim() || !(Number(rec.amount) > 0)}>
                {busy ? "Working..." : "Record"}
              </Button>
            </div>
          </div>
        </DialogContent>
      </Dialog>
    </div>
  );
}
