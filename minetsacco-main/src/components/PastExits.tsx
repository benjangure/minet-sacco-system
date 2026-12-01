import { useState } from 'react';
import api from '../config/api';

interface Entry { memberNumber: string; exitDate: string; reason: string }
interface Result {
  memberNumber: string;
  memberName?: string;
  exitDate?: string;
  status: 'READY' | 'RECORDED' | 'NEEDS_SETTLEMENT' | 'SKIPPED' | 'ERROR';
  message: string;
}

const REASONS = ['RESIGNATION', 'RETIREMENT', 'TERMINATION', 'DECEASED', 'OTHER'];

const LABEL: Record<Result['status'], string> = {
  READY: 'Ready to record',
  RECORDED: 'Recorded',
  NEEDS_SETTLEMENT: 'Needs a normal exit',
  SKIPPED: 'Skipped',
  ERROR: 'Fix this line',
};

const TONE: Record<Result['status'], string> = {
  READY: 'text-green-700',
  RECORDED: 'text-green-700',
  NEEDS_SETTLEMENT: 'text-orange-700',
  SKIPPED: 'text-gray-500',
  ERROR: 'text-red-700',
};

const field = 'w-full px-3 py-2 border border-gray-300 rounded-lg';

/** Accepts 2024-03-31 or 31/03/2024 (day first). Anything else is returned unchanged so the server rejects it. */
function isoDate(text: string): string {
  const m = text.match(/^(\d{1,2})[/.-](\d{1,2})[/.-](\d{4})$/);
  return m ? `${m[3]}-${m[2].padStart(2, '0')}-${m[1].padStart(2, '0')}` : text;
}

/** One member per line: "number" or "number, date, reason". Tabs (pasted from Excel) work too. */
function parseLines(text: string, defaultDate: string, defaultReason: string): Entry[] {
  return text
    .split('\n')
    .map((line) => line.split(/[,;\t]/).map((p) => p.trim()))
    .filter((parts) => parts[0] && !/^member/i.test(parts[0]))
    .map((parts) => ({
      memberNumber: parts[0],
      exitDate: isoDate(parts[1] || defaultDate),
      reason: parts[2] || defaultReason,
    }));
}

export default function PastExits({ onRecorded }: { onRecorded: () => void }) {
  const [lines, setLines] = useState('');
  const [date, setDate] = useState('');
  const [reason, setReason] = useState('');
  const [results, setResults] = useState<Result[] | null>(null);
  const [checked, setChecked] = useState<Entry[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const send = async (entries: Entry[], commit: boolean) => {
    setBusy(true);
    setError('');
    try {
      const res = await api.post('/members/exits/past', { entries, commit });
      const rows: Result[] = res.data.data;
      setResults(rows);
      if (commit) {
        setChecked([]);
        setLines('');
        onRecorded();
      } else {
        setChecked(entries.filter((_, i) => rows[i]?.status === 'READY'));
      }
    } catch (err: any) {
      setError(err?.response?.data?.message || 'Could not check these members');
    } finally {
      setBusy(false);
    }
  };

  const check = () => {
    const entries = parseLines(lines, date, reason);
    if (entries.length === 0) {
      setError('Enter at least one member number');
      return;
    }
    send(entries, false);
  };

  const record = () => {
    if (!window.confirm(`Record ${checked.length} member(s) as already exited? No money moves.`)) return;
    send(checked, true);
  };

  const edited = () => { setResults(null); setChecked([]); };
  const count = (status: Result['status']) => results?.filter((r) => r.status === status).length || 0;

  return (
    <div className="bg-white rounded-lg shadow p-6 space-y-4">
      <div>
        <h2 className="text-lg font-semibold">Record members who already left</h2>
        <p className="text-sm text-gray-600">
          For people who left before this system and have no money to settle. This keeps a record of the exit; no money
          moves, nothing is posted to the ledger and no second approval is needed. Members with a balance or a loan are
          listed for a normal exit.
        </p>
      </div>
      <label className="text-sm block">Member numbers, one per line. Add a date and reason on a line if they differ: <span className="font-mono">9090, 31/03/2024, RETIREMENT</span>
        <textarea className={`${field} font-mono`} rows={5} value={lines}
          onChange={(e) => { setLines(e.target.value); edited(); }} />
      </label>
      <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
        <label className="text-sm">Date they left (for lines without a date)
          <input type="date" className={field} value={date} onChange={(e) => { setDate(e.target.value); edited(); }} />
        </label>
        <label className="text-sm">Reason (for lines without a reason)
          <select className={field} value={reason} onChange={(e) => { setReason(e.target.value); edited(); }}>
            <option value="">Select reason</option>
            {REASONS.map((r) => <option key={r} value={r}>{r.charAt(0) + r.slice(1).toLowerCase()}</option>)}
          </select>
        </label>
      </div>
      <div className="flex flex-wrap gap-2">
        <button onClick={check} disabled={busy || !lines.trim()} className="bg-gray-600 text-white px-4 py-2 rounded-lg disabled:bg-gray-400">
          {busy ? 'Working...' : 'Check these members'}
        </button>
        {checked.length > 0 && (
          <button onClick={record} disabled={busy} className="bg-primary text-primary-foreground hover:bg-primary/90 px-4 py-2 rounded-lg">
            Record {checked.length} as exited
          </button>
        )}
      </div>
      {error && <p role="alert" className="p-3 bg-red-50 border border-red-300 rounded-lg text-sm text-red-800">{error}</p>}
      {results && (
        <>
          <p className="text-sm font-medium">
            {count('RECORDED') > 0 && `${count('RECORDED')} recorded. `}
            {count('READY') > 0 && `${count('READY')} ready. `}
            {count('NEEDS_SETTLEMENT')} need a normal exit, {count('SKIPPED')} skipped, {count('ERROR')} to fix.
          </p>
          <div className="overflow-auto max-h-96">
            <table className="w-full text-sm">
              <thead className="bg-gray-50 border-b text-left">
                <tr>{['Member', 'Name', 'Left on', 'Result', 'Details'].map((h) => <th key={h} className="px-3 py-2">{h}</th>)}</tr>
              </thead>
              <tbody className="divide-y">
                {results.map((r, i) => (
                  <tr key={i}>
                    <td className="px-3 py-2">{r.memberNumber}</td>
                    <td className="px-3 py-2">{r.memberName || '-'}</td>
                    <td className="px-3 py-2">{r.exitDate || '-'}</td>
                    <td className={`px-3 py-2 font-medium ${TONE[r.status]}`}>{LABEL[r.status]}</td>
                    <td className="px-3 py-2">{r.message}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
    </div>
  );
}
