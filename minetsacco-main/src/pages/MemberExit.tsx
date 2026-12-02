import { useState, useEffect } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useRefresh } from '@/contexts/RefreshContext';
import { formatCurrency } from '@/lib/utils';
import { AlertCircle, CheckCircle, Loader, LogOut, CheckCheck } from 'lucide-react';
import api from '../config/api';
import PastExits from '@/components/PastExits';
import { useAuth } from '../contexts/AuthContext';

type ExitType = 'STAYS_AT_MINET' | 'LEAVES_MINET';

interface Person { firstName?: string; lastName?: string; username?: string }

interface ExitRecord {
  id: number;
  member: { id: number; memberNumber?: string; employeeId?: string; firstName: string; lastName: string };
  exitReason: string;
  exitType?: ExitType;
  feeRate?: number;
  exitFee?: number;
  outstandingLoan: number;
  depositReceived?: number;
  totalPayout: number;
  approvedBy?: Person;
  approvedAt?: string;
  exitDate?: string;
  initiatedBy?: Person;
  status?: string;
  revertedBy?: Person;
  revertedAt?: string;
  revertReason?: string;
}

interface ExitSummary {
  memberId: number;
  memberNumber: string;
  memberName: string;
  feeRate: number;
  savingsBalance: number;
  sharesKept: number;
  sharesRefund: number;
  otherFunds: number;
  outstandingLoan: number;
  exitFee: number;
  loanAndFee: number;
  depositRequired: number;
  savingsRefund: number;
  totalPayout: number;
  activeGuarantorCount: number;
  guaranteesWithoutBackup: number;
  defaultedLoans: number;
}

const TYPE_LABEL: Record<ExitType, string> = {
  STAYS_AT_MINET: 'Leaving the SACCO, staying at Minet',
  LEAVES_MINET: 'Leaving the SACCO and Minet',
};

const personName = (p?: Person) => (p ? [p.firstName, p.lastName].filter(Boolean).join(' ') || p.username || '-' : '-');

const field = 'w-full px-3 py-2 border border-gray-300 rounded-lg';

function SummaryBox({ s }: { s: ExitSummary }) {
  const row = (label: string, value: number, bold = false) => (
    <div className={`flex justify-between gap-3 ${bold ? 'font-bold' : ''}`}>
      <span className="text-gray-600">{label}</span>
      <span>{formatCurrency(value)}</span>
    </div>
  );
  return (
    <div className="p-4 bg-gray-50 rounded-lg border border-gray-200 text-sm space-y-1">
      <h3 className="font-semibold mb-2">{s.memberName} ({s.memberNumber})</h3>
      {row('Savings', s.savingsBalance)}
      {row('Outstanding loan', s.outstandingLoan)}
      {Number(s.outstandingLoan) > 0
        ? row(`Exit fee (${Number(s.feeRate)}% of the loan, goes to loan interest)`, s.exitFee)
        : row('Exit fee (no loan, so no fee)', 0)}
      {row('Loan + fee, taken from savings', s.loanAndFee, true)}
      {row('Member must first deposit', s.depositRequired, true)}
      <div className="border-t my-2" />
      {row('Savings left to pay back', s.savingsRefund)}
      {row('Joining shares kept by the SACCO (not refundable)', s.sharesKept)}
      {Number(s.sharesRefund) > 0 && row('Shares above the joining amount, to pay back', s.sharesRefund)}
      {Number(s.otherFunds) > 0 && row('Other funds to pay back', s.otherFunds)}
      {row('Total paid to member', s.totalPayout, true)}
      {s.defaultedLoans > 0 && <p className="pt-2 text-red-700">This member has a defaulted loan. Settle it before approving the exit.</p>}
      {s.activeGuarantorCount > 0 && (
        <p className="pt-2 text-orange-700">
          Guarantees {s.activeGuarantorCount} loan(s) of other members.
          {s.guaranteesWithoutBackup > 0
            ? ` ${s.guaranteesWithoutBackup} have no backup guarantor. You can still approve; replacing the guarantor is optional and can be done later.`
            : ' Backup guarantors will take over on approval.'}
        </p>
      )}
    </div>
  );
}

export default function MemberExit() {
  const { role } = useAuth();
  const { refreshKey } = useRefresh();
  const [params] = useSearchParams();
  const r = (role || '').toUpperCase();
  const isTreasurer = r === 'TREASURER';
  const canInitiate = ['TREASURER', 'ADMIN', 'CREDIT_COMMITTEE'].includes(r);
  const canApprove = r === 'TREASURER' || r === 'ADMIN';

  const [exits, setExits] = useState<ExitRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [success, setSuccess] = useState('');

  const [rates, setRates] = useState({ staysAtMinet: '5', leavesMinet: '1' });

  const [memberNumber, setMemberNumber] = useState(params.get('member') || '');
  const [exitType, setExitType] = useState<ExitType>('STAYS_AT_MINET');
  const [feeRate, setFeeRate] = useState(''); // blank = standard rate
  const [exitReason, setExitReason] = useState('');
  const [summary, setSummary] = useState<ExitSummary | null>(null);

  const [editing, setEditing] = useState<{ exit: ExitRecord; exitType: ExitType; feeRate: string } | null>(null);
  const [approving, setApproving] = useState<{ exit: ExitRecord; summary: ExitSummary; deposit: string; reference: string; notes: string; error?: string } | null>(null);

  const [reverting, setReverting] = useState<{ exit: ExitRecord; reason: string } | null>(null);

  const fail = (err: any, fallback: string) => {
    setSuccess('');
    setError(err?.response?.data?.message || fallback);
  };
  const done = (message: string) => {
    setError('');
    setSuccess(message);
  };

  const load = async () => {
    try {
      const [all, rateRes] = await Promise.all([api.get('/members/exits/all'), api.get('/members/exits/fee-rates')]);
      if (all.data.success) setExits(all.data.data);
      if (rateRes.data.success) {
        setRates({ staysAtMinet: String(rateRes.data.data.staysAtMinet), leavesMinet: String(rateRes.data.data.leavesMinet) });
      }
    } catch (err) {
      fail(err, 'Failed to load member exits');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => { load(); }, [refreshKey]);

  const [members, setMembers] = useState<{ memberNumber: string; name: string }[]>([]);
  const [memberSearch, setMemberSearch] = useState('');
  const [pickerOpen, setPickerOpen] = useState(false);
  useEffect(() => {
    api.get('/members').then((res) => {
      const list = Array.isArray(res.data?.data) ? res.data.data : res.data?.data?.content || [];
      setMembers(list
        .filter((m: any) => m.memberNumber && m.status !== 'EXITED')
        .map((m: any) => ({ memberNumber: String(m.memberNumber), name: `${m.firstName || ''} ${m.lastName || ''}`.trim() }))
        .sort((a: any, b: any) => a.name.localeCompare(b.name)));
    }).catch(() => { /* picker stays empty; typing a number still works */ });
  }, []);
  const chosen = members.find((m) => m.memberNumber === memberNumber);
  const matches = members.filter((m) => {
    const q = memberSearch.trim().toLowerCase();
    return !q || m.name.toLowerCase().includes(q) || m.memberNumber.toLowerCase().includes(q);
  }).slice(0, 50);

  const run = async (action: () => Promise<void>, fallback: string) => {
    setBusy(true);
    try {
      await action();
    } catch (err) {
      fail(err, fallback);
    } finally {
      setBusy(false);
    }
  };

  const saveRates = () => run(async () => {
    await api.put('/members/exits/fee-rates', rates);
    setSummary(null);
    done('Exit fee rates saved. They apply to exits started from now on.');
    await load();
  }, 'Failed to save the rates');

  const calculate = () => run(async () => {
    const q = new URLSearchParams({ memberNumber: memberNumber.trim(), exitType });
    if (isTreasurer && feeRate.trim() !== '') q.set('feeRate', feeRate.trim());
    const res = await api.get(`/members/exits/summary?${q.toString()}`);
    setSummary(res.data.data);
    setError('');
  }, 'Failed to calculate the exit');

  const resetForm = () => { setMemberNumber(''); setExitReason(''); setFeeRate(''); setSummary(null); };

  const start = () => {
    if (!summary) return;
    if (!window.confirm(`Start the exit of ${summary.memberName}? No money moves until it is approved.`)) return;
    run(async () => {
      await api.post(`/members/${summary.memberId}/exit/initiate`, {
        exitReason, exitType, ...(isTreasurer && feeRate.trim() !== '' ? { feeRate: feeRate.trim() } : {}),
      });
      resetForm();
      done('Exit started. A different Treasurer or Admin must now approve it.');
      await load();
    }, 'Failed to start the exit');
  };

  const saveEdit = () => {
    if (!editing) return;
    run(async () => {
      await api.put(`/members/exit/${editing.exit.id}`, { exitType: editing.exitType, feeRate: editing.feeRate });
      setEditing(null);
      done('Exit updated');
      await load();
    }, 'Failed to update the exit');
  };

  const cancelExit = (exit: ExitRecord) => {
    if (!window.confirm(`Cancel the pending exit of ${exit.member.firstName} ${exit.member.lastName}?`)) return;
    run(async () => {
      await api.delete(`/members/exit/${exit.id}`);
      done('Pending exit cancelled');
      await load();
    }, 'Failed to cancel the exit');
  };

  const openApprove = (exit: ExitRecord) => run(async () => {
    const res = await api.get(`/members/exit/${exit.id}/summary`);
    const s: ExitSummary = res.data.data;
    setError('');
    setApproving({ exit, summary: s, deposit: String(s.depositRequired), reference: '', notes: '' });
  }, 'Failed to load the figures');

  const approve = () => {
    if (!approving) return;
    const current = approving;
    setApproving({ ...current, error: undefined });
    run(async () => {
      try {
        await api.post(`/members/exit/${current.exit.id}/approve`, {
          depositReceived: current.deposit || '0',
          depositReference: current.reference,
          approvalNotes: current.notes,
        });
      } catch (err: any) {
        setApproving({ ...current, error: err?.response?.data?.message || 'Failed to approve the exit' });
        return;
      }
      setApproving(null);
      done('Exit approved: loan and fee settled, balance paid out, member marked as exited.');
      await load();
    }, 'Failed to approve the exit');
  };

  const revert = () => {
    if (!reverting) return;
    run(async () => {
      try {
        await api.post(`/members/exit/${reverting.exit.id}/revert`, { reason: reverting.reason });
        done('Exit reverted. The member, balances and loans are back to how they were before the exit.');
        await load();
      } finally {
        setReverting(null);
      }
    }, 'Failed to revert the exit');
  };

  if (loading) {
    return (
      <div className="flex items-center justify-center h-app">
        <Loader className="w-8 h-8 animate-spin text-primary" />
      </div>
    );
  }

  if (!canInitiate) {
    return (
      <div className="p-6 max-w-6xl mx-auto">
        <h1 className="text-3xl font-bold mb-6">Member Exit Management</h1>
        <p className="bg-red-50 border border-red-200 rounded-lg p-6 text-red-800">
          Only the Treasurer, Admin and Credit Committee can manage member exits.
        </p>
      </div>
    );
  }

  const pending = exits.filter((e) => !e.approvedBy);
  const approved = exits.filter((e) => e.approvedBy && e.status !== 'REVERSED');
  const reverted = exits.filter((e) => e.status === 'REVERSED');

  return (
    <div className="p-6 max-w-6xl mx-auto space-y-6">
      <h1 className="text-3xl font-bold">Member Exit Management</h1>

      {error && (
        <div className="p-4 bg-red-50 border border-red-200 rounded-lg flex items-start gap-3">
          <AlertCircle className="w-5 h-5 text-red-600 mt-0.5 flex-shrink-0" />
          <p className="text-red-800">{error}</p>
        </div>
      )}
      {success && (
        <div className="p-4 bg-green-50 border border-green-200 rounded-lg flex items-start gap-3">
          <CheckCircle className="w-5 h-5 text-green-600 mt-0.5 flex-shrink-0" />
          <p className="text-green-800">{success}</p>
        </div>
      )}

      <div className="bg-white rounded-lg shadow p-6">
        <h2 className="text-lg font-semibold">Exit fee (percentage of the outstanding loan)</h2>
        <p className="text-sm text-gray-600 mb-3">{isTreasurer ? 'Change the standard rates here.' : 'Only the Treasurer can change these rates.'} The fee is charged only on a loan the member still owes. A member with no loan pays no exit fee.</p>
        <div className="flex flex-wrap gap-4 items-end">
          <label className="text-sm">Staying at Minet (%)
            <input type="number" min="0" max="100" step="0.01" className={field} disabled={!isTreasurer}
              value={rates.staysAtMinet} onChange={(e) => setRates({ ...rates, staysAtMinet: e.target.value })} />
          </label>
          <label className="text-sm">Leaving Minet too (%)
            <input type="number" min="0" max="100" step="0.01" className={field} disabled={!isTreasurer}
              value={rates.leavesMinet} onChange={(e) => setRates({ ...rates, leavesMinet: e.target.value })} />
          </label>
          {isTreasurer && (
            <button onClick={saveRates} disabled={busy} className="bg-primary text-primary-foreground hover:bg-primary/90 px-4 py-2 rounded-lg disabled:bg-gray-400">Save rates</button>
          )}
        </div>
      </div>

      <div className="bg-white rounded-lg shadow p-6 space-y-4">
        <h2 className="text-lg font-semibold flex items-center gap-2"><LogOut className="w-4 h-4" />Start a member exit</h2>
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
          <div className="text-sm relative">
            <label htmlFor="exit-member">Member (search by name or number)</label>
            <input id="exit-member" className={field} autoComplete="off" placeholder="Type a name or number"
              value={pickerOpen ? memberSearch : chosen ? `${chosen.memberNumber} - ${chosen.name}` : memberNumber}
              onFocus={() => { setMemberSearch(''); setPickerOpen(true); }}
              onBlur={() => setTimeout(() => setPickerOpen(false), 150)}
              onChange={(e) => { setMemberSearch(e.target.value); setMemberNumber(''); setSummary(null); setPickerOpen(true); }} />
            {pickerOpen && (
              <ul className="absolute z-20 mt-1 w-full max-h-64 overflow-auto bg-white border border-gray-300 rounded-lg shadow-lg">
                {matches.length === 0 && <li className="px-3 py-2 text-gray-500">No member found</li>}
                {matches.map((m) => (
                  <li key={m.memberNumber}
                    onMouseDown={(e) => { e.preventDefault(); setMemberNumber(m.memberNumber); setPickerOpen(false); setSummary(null); }}
                    className="px-3 py-2 cursor-pointer hover:bg-gray-100">
                    <span className="font-mono">{m.memberNumber}</span> - {m.name}
                  </li>
                ))}
              </ul>
            )}
          </div>
          <label className="text-sm">Type of exit
            <select className={field} value={exitType} onChange={(e) => { setExitType(e.target.value as ExitType); setSummary(null); }}>
              <option value="STAYS_AT_MINET">{TYPE_LABEL.STAYS_AT_MINET} ({rates.staysAtMinet}%)</option>
              <option value="LEAVES_MINET">{TYPE_LABEL.LEAVES_MINET} ({rates.leavesMinet}%)</option>
            </select>
          </label>
          {isTreasurer && (
            <label className="text-sm">Fee % for this member only (optional)
              <input type="number" min="0" max="100" step="0.01" className={field} value={feeRate} placeholder="Standard rate"
                onChange={(e) => { setFeeRate(e.target.value); setSummary(null); }} />
            </label>
          )}
          <label className="text-sm">Reason
            <select className={field} value={exitReason} onChange={(e) => setExitReason(e.target.value)}>
              <option value="">Select reason</option>
              <option value="RETIREMENT">Retirement</option>
              <option value="RESIGNATION">Resignation</option>
              <option value="TERMINATION">Termination</option>
              <option value="DECEASED">Deceased</option>
              <option value="OTHER">Other</option>
            </select>
          </label>
        </div>
        <button onClick={calculate} disabled={busy || !memberNumber.trim()} className="bg-gray-600 text-white px-4 py-2 rounded-lg disabled:bg-gray-400">
          Calculate
        </button>
        {summary && (
          <>
            <SummaryBox s={summary} />
            <div className="flex gap-2">
              <button onClick={start} disabled={busy || !exitReason} className="bg-primary text-primary-foreground hover:bg-primary/90 px-4 py-2 rounded-lg disabled:bg-gray-400">
                Start exit
              </button>
              <button onClick={resetForm} className="bg-gray-200 text-gray-700 px-4 py-2 rounded-lg">Clear</button>
            </div>
            {!exitReason && <p className="text-sm text-gray-600">Select a reason to start the exit.</p>}
          </>
        )}
      </div>

      {canApprove && <PastExits onRecorded={load} />}

      <div className="bg-white rounded-lg shadow overflow-hidden">
        <div className="p-4 border-b bg-yellow-50"><h2 className="text-lg font-semibold">Pending approval ({pending.length})</h2></div>
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-gray-50 border-b text-left">
              <tr>{['Member', 'Type', 'Fee %', 'Loan', 'Fee', 'Started by', 'Actions'].map((h) => <th key={h} className="px-4 py-3">{h}</th>)}</tr>
            </thead>
            <tbody className="divide-y">
              {pending.length === 0 && <tr><td colSpan={7} className="px-4 py-6 text-center text-gray-500">No exits waiting.</td></tr>}
              {pending.map((e) => (
                <tr key={e.id}>
                  <td className="px-4 py-3 font-medium">{e.member.firstName} {e.member.lastName} ({e.member.memberNumber || e.member.employeeId})</td>
                  <td className="px-4 py-3">{e.exitType ? TYPE_LABEL[e.exitType] : 'Not set: edit it'}</td>
                  <td className="px-4 py-3">{e.feeRate != null ? `${Number(e.feeRate)}%` : '-'}</td>
                  <td className="px-4 py-3">{formatCurrency(e.outstandingLoan)}</td>
                  <td className="px-4 py-3">{formatCurrency(e.exitFee || 0)}</td>
                  <td className="px-4 py-3">{personName(e.initiatedBy)}</td>
                  <td className="px-4 py-3">
                    <div className="flex gap-3">
                      {canApprove && (
                        <button onClick={() => openApprove(e)} disabled={busy} className="text-green-700 flex items-center gap-1">
                          <CheckCheck className="w-4 h-4" />Approve
                        </button>
                      )}
                      {isTreasurer && (
                        <button onClick={() => setEditing({ exit: e, exitType: e.exitType || 'STAYS_AT_MINET', feeRate: e.feeRate != null ? String(Number(e.feeRate)) : rates.staysAtMinet })}
                          className="text-primary">Edit fee</button>
                      )}
                      {canApprove && <button onClick={() => cancelExit(e)} disabled={busy} className="text-red-700">Cancel</button>}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      <div className="bg-white rounded-lg shadow overflow-hidden">
        <div className="p-4 border-b bg-green-50"><h2 className="text-lg font-semibold">Approved exits ({approved.length})</h2></div>
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-gray-50 border-b text-left">
              <tr>{['Member', 'Reason', 'Fee', 'Deposited', 'Paid to member', 'Approved by', 'Date', 'Actions'].map((h) => <th key={h} className="px-4 py-3">{h}</th>)}</tr>
            </thead>
            <tbody className="divide-y">
              {approved.length === 0 && <tr><td colSpan={8} className="px-4 py-6 text-center text-gray-500">None yet.</td></tr>}
              {approved.map((e) => (
                <tr key={e.id}>
                  <td className="px-4 py-3 font-medium">{e.member.firstName} {e.member.lastName} ({e.member.memberNumber || e.member.employeeId})</td>
                  <td className="px-4 py-3">{e.exitReason}</td>
                  <td className="px-4 py-3">{e.exitFee == null ? 'Record only' : `${formatCurrency(e.exitFee)}${e.feeRate != null ? ` (${Number(e.feeRate)}%)` : ''}`}</td>
                  <td className="px-4 py-3">{formatCurrency(e.depositReceived || 0)}</td>
                  <td className="px-4 py-3 font-semibold">{formatCurrency(e.totalPayout)}</td>
                  <td className="px-4 py-3">{personName(e.approvedBy)}</td>
                  <td className="px-4 py-3">{e.exitDate || e.approvedAt ? new Date((e.exitDate || e.approvedAt) as string).toLocaleDateString() : '-'}</td>
                  <td className="px-4 py-3">
                    {canApprove && <button onClick={() => setReverting({ exit: e, reason: '' })} disabled={busy} className="text-primary">Revert</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      {reverted.length > 0 && (
        <div className="bg-white rounded-lg shadow overflow-hidden">
          <div className="p-4 border-b bg-gray-50"><h2 className="text-lg font-semibold">Reverted exits ({reverted.length})</h2></div>
          <div className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-gray-50 border-b text-left">
                <tr>{['Member', 'Reverted by', 'Date', 'Reason for reverting'].map((h) => <th key={h} className="px-4 py-3">{h}</th>)}</tr>
              </thead>
              <tbody className="divide-y">
                {reverted.map((e) => (
                  <tr key={e.id}>
                    <td className="px-4 py-3 font-medium">{e.member.firstName} {e.member.lastName} ({e.member.memberNumber || e.member.employeeId})</td>
                    <td className="px-4 py-3">{personName(e.revertedBy)}</td>
                    <td className="px-4 py-3">{e.revertedAt ? new Date(e.revertedAt).toLocaleDateString() : '-'}</td>
                    <td className="px-4 py-3">{e.revertReason || '-'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {reverting && (
        <div className="fixed inset-0 bg-black/50 flex items-center justify-center z-50 p-4">
          <div className="bg-white rounded-lg shadow-xl max-w-md w-full p-6 space-y-3">
            <h3 className="text-lg font-semibold">Revert exit: {reverting.exit.member.firstName} {reverting.exit.member.lastName}</h3>
            <p className="text-sm text-gray-700">
              The member becomes active again. Savings, shares, loans and guarantors go back to how they were before the exit,
              and the exit deposit, loan repayment, fee and payout are reversed in the ledger.
              If any money actually changed hands, sort that out with the member.
            </p>
            <label className="text-sm block">Reason for reverting (required)
              <textarea className={field} rows={3} value={reverting.reason}
                onChange={(e) => setReverting({ ...reverting, reason: e.target.value })} />
            </label>
            <div className="flex gap-2">
              <button onClick={revert} disabled={busy || !reverting.reason.trim()}
                className="flex-1 bg-primary text-primary-foreground hover:bg-primary/90 px-4 py-2 rounded-lg disabled:bg-gray-400">
                {busy ? 'Reverting...' : 'Revert exit'}
              </button>
              <button onClick={() => setReverting(null)} disabled={busy} className="flex-1 bg-gray-200 px-4 py-2 rounded-lg">Close</button>
            </div>
          </div>
        </div>
      )}

      {editing && (
        <div className="fixed inset-0 bg-black/50 flex items-center justify-center z-50 p-4">
          <div className="bg-white rounded-lg shadow-xl max-w-md w-full p-6 space-y-3">
            <h3 className="text-lg font-semibold">Edit exit fee: {editing.exit.member.firstName} {editing.exit.member.lastName}</h3>
            <label className="text-sm block">Type of exit
              <select className={field} value={editing.exitType}
                onChange={(e) => {
                  const t = e.target.value as ExitType;
                  setEditing({ ...editing, exitType: t, feeRate: t === 'STAYS_AT_MINET' ? rates.staysAtMinet : rates.leavesMinet });
                }}>
                <option value="STAYS_AT_MINET">{TYPE_LABEL.STAYS_AT_MINET}</option>
                <option value="LEAVES_MINET">{TYPE_LABEL.LEAVES_MINET}</option>
              </select>
            </label>
            <label className="text-sm block">Fee (% of the loan)
              <input type="number" min="0" max="100" step="0.01" className={field} value={editing.feeRate}
                onChange={(e) => setEditing({ ...editing, feeRate: e.target.value })} />
            </label>
            <div className="flex gap-2">
              <button onClick={saveEdit} disabled={busy} className="flex-1 bg-primary text-primary-foreground hover:bg-primary/90 px-4 py-2 rounded-lg">Save</button>
              <button onClick={() => setEditing(null)} className="flex-1 bg-gray-200 px-4 py-2 rounded-lg">Close</button>
            </div>
          </div>
        </div>
      )}

      {approving && (
        <div className="fixed inset-0 bg-black/50 flex items-center justify-center z-50 p-4">
          <div className="bg-white rounded-lg shadow-xl max-w-lg w-full p-6 space-y-3 max-h-[90vh] overflow-y-auto">
            <h3 className="text-lg font-semibold">Approve and settle exit</h3>
            <SummaryBox s={approving.summary} />
            <label className="text-sm block">Amount the member has deposited for this exit (KES)
              <input type="number" min="0" step="0.01" className={field} value={approving.deposit}
                onChange={(e) => setApproving({ ...approving, deposit: e.target.value })} />
            </label>
            <label className="text-sm block">Deposit reference (optional)
              <input className={field} value={approving.reference} onChange={(e) => setApproving({ ...approving, reference: e.target.value })} />
            </label>
            <label className="text-sm block">Notes (optional)
              <input className={field} value={approving.notes} onChange={(e) => setApproving({ ...approving, notes: e.target.value })} />
            </label>
            <p className="text-sm text-red-700">
              Approving records the deposit and the payout as real bank movements, repays the loan and closes the membership.
              Approve only once the deposit has been received. Whoever started the exit cannot approve it.
            </p>
            {approving.error && (
              <p role="alert" className="p-3 bg-red-50 border border-red-300 rounded-lg text-sm text-red-800 font-medium">{approving.error}</p>
            )}
            <div className="flex gap-2">
              <button onClick={approve} disabled={busy || Number(approving.deposit || 0) < Number(approving.summary.depositRequired)}
                className="flex-1 bg-green-600 text-white px-4 py-2 rounded-lg disabled:bg-gray-400">
                {busy ? 'Processing...' : 'Approve and settle'}
              </button>
              <button onClick={() => setApproving(null)} disabled={busy} className="flex-1 bg-gray-200 px-4 py-2 rounded-lg">Close</button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
