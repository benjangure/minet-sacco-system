package com.minet.sacco.service;

import com.minet.sacco.entity.User;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Double-entry journal. The rules that make the money trail trustworthy live here:
 *  - every entry has at least two lines and total debits == total credits (to the cent), otherwise it cannot be saved;
 *  - a line is either a debit or a credit, never both, never zero or negative;
 *  - entries start PENDING and only count in balances once APPROVED by a different person;
 *  - approved entries are never edited or deleted - they are corrected with a reversing entry;
 *  - every step is written to journal_entry_history.
 */
@Service
public class JournalService {

    public static class JournalException extends RuntimeException {
        private final List<String> problems;
        public JournalException(String message) { super(message); this.problems = List.of(message); }
        public JournalException(List<String> problems) {
            super(String.join(" ", problems));
            this.problems = problems;
        }
        public List<String> getProblems() { return problems; }
    }

    public static class LineIn {
        public Integer glAccountId;
        public BigDecimal debit;
        public BigDecimal credit;
        public String narration;
        public String memberNumber;
    }

    public static class EntryIn {
        public LocalDate entryDate;
        public String description;
        public String reference;
        public String sourceType;
        public String sourceId;
        public List<LineIn> lines;
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired(required = false)
    private NotificationService notificationService;

    // ---------------------------------------------------------------- settings (approver roles, period lock)

    public String setting(String key) {
        List<String> v = jdbc.queryForList("SELECT setting_value FROM journal_settings WHERE setting_key = ?", String.class, key);
        return v.isEmpty() ? "" : v.get(0);
    }

    public List<String> approverRoles() {
        String raw = setting("approver_roles");
        List<String> roles = new ArrayList<>();
        for (String r : raw.split(",")) if (!r.isBlank()) roles.add(r.trim().toUpperCase());
        return roles.isEmpty() ? List.of("ADMIN", "TREASURER") : roles;
    }

    public LocalDate lockedThrough() {
        String v = setting("locked_through");
        try { return v == null || v.isBlank() ? null : LocalDate.parse(v.trim()); } catch (Exception e) { return null; }
    }

    public Map<String, Object> settings() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("approverRoles", approverRoles());
        out.put("lockedThrough", lockedThrough() == null ? "" : lockedThrough().toString());
        return out;
    }

    private static final Set<String> ALLOWED_APPROVER_ROLES = Set.of("ADMIN", "TREASURER", "CREDIT_COMMITTEE", "AUDITOR");

    @Transactional
    public Map<String, Object> updateSettings(List<String> roles, String lockedThrough) {
        if (roles == null || roles.isEmpty()) throw new JournalException("Choose at least one role that can approve journal entries.");
        List<String> clean = new ArrayList<>();
        for (String r : roles) {
            String u = r == null ? "" : r.trim().toUpperCase();
            if (!ALLOWED_APPROVER_ROLES.contains(u)) throw new JournalException("'" + r + "' cannot be an approver role.");
            if (!clean.contains(u)) clean.add(u);
        }
        String lock = "";
        if (lockedThrough != null && !lockedThrough.isBlank()) {
            try { lock = LocalDate.parse(lockedThrough.trim()).toString(); }
            catch (Exception e) { throw new JournalException("The close date is not a valid date."); }
        }
        jdbc.update("INSERT INTO journal_settings (setting_key, setting_value) VALUES ('approver_roles', ?) ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)", String.join(",", clean));
        jdbc.update("INSERT INTO journal_settings (setting_key, setting_value) VALUES ('locked_through', ?) ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)", lock);
        return settings();
    }

    private void assertCanApprove(User u) {
        String role = u.getRole() == null ? "" : u.getRole().toString();
        if (!approverRoles().contains(role))
            throw new JournalException("Your role (" + role + ") is not allowed to approve or reject journal entries. Allowed: " + String.join(", ", approverRoles()) + ".");
    }

    private void notifyApprovers(Long entryId, String entryNumber, BigDecimal total, User creator) {
        if (notificationService == null) return;
        try {
            String message = "Journal entry " + entryNumber + " (KES " + String.format("%,.2f", total) + ") from " + creator.getUsername() + " is waiting for your approval.";
            for (String role : approverRoles()) {
                for (Long uid : jdbc.queryForList("SELECT id FROM users WHERE role = ? AND id <> ?", Long.class, role, creator.getId())) {
                    notificationService.notifyUser(uid, message, "JOURNAL_APPROVAL");
                }
            }
        } catch (Exception ignored) { /* a notification problem must never stop the entry being saved */ }
    }

    private static BigDecimal money(BigDecimal v) {
        return v == null ? BigDecimal.ZERO.setScale(2) : v.setScale(2, RoundingMode.HALF_UP);
    }

    private static String kes(BigDecimal v) {
        return "KES " + String.format("%,.2f", v);
    }

    // ---------------------------------------------------------------- validation

    /** Returns every problem found (empty list = entry is valid). */
    public List<String> validate(EntryIn in) {
        List<String> problems = new ArrayList<>();
        if (in == null) { problems.add("No journal entry supplied."); return problems; }

        if (in.entryDate == null) problems.add("Entry date is required.");
        else if (in.entryDate.isAfter(LocalDate.now())) problems.add("Entry date " + in.entryDate + " is in the future. Use today or an earlier date.");
        else if (in.entryDate.isBefore(LocalDate.of(2000, 1, 1))) problems.add("Entry date " + in.entryDate + " is not valid.");
        else if (lockedThrough() != null && !in.entryDate.isAfter(lockedThrough()))
            problems.add("The period up to " + lockedThrough() + " is closed. Use a date after " + lockedThrough() + ", or ask an Admin to reopen the period.");

        if (in.description == null || in.description.trim().length() < 3)
            problems.add("A description (reason for the entry) is required.");
        else if (in.description.length() > 500) problems.add("Description is too long (maximum 500 characters).");

        if (in.lines == null || in.lines.size() < 2) {
            problems.add("A journal entry needs at least two lines: one debit and one credit.");
            return problems;
        }

        BigDecimal totalDebit = BigDecimal.ZERO, totalCredit = BigDecimal.ZERO;
        Set<Integer> seenAccounts = new HashSet<>();
        int n = 0;
        for (LineIn l : in.lines) {
            n++;
            String at = "Line " + n + ": ";
            if (l == null || l.glAccountId == null) { problems.add(at + "choose an account."); continue; }
            Integer active = jdbc.query("SELECT is_active FROM gl_accounts WHERE id = ?",
                    rs -> rs.next() ? rs.getInt(1) : null, l.glAccountId);
            if (active == null) { problems.add(at + "the selected account does not exist."); continue; }
            if (active == 0) { problems.add(at + "the selected account is inactive and cannot be posted to."); continue; }

            BigDecimal d = money(l.debit), c = money(l.credit);
            if ((l.debit != null && l.debit.signum() < 0) || (l.credit != null && l.credit.signum() < 0))
                problems.add(at + "amounts cannot be negative.");
            else if (d.signum() > 0 && c.signum() > 0)
                problems.add(at + "a line cannot have both a debit and a credit. Put them on separate lines.");
            else if (d.signum() == 0 && c.signum() == 0)
                problems.add(at + "enter an amount as either a debit or a credit.");
            if (l.debit != null && l.debit.scale() > 2 && l.debit.stripTrailingZeros().scale() > 2)
                problems.add(at + "amounts can have at most 2 decimal places.");
            if (l.credit != null && l.credit.scale() > 2 && l.credit.stripTrailingZeros().scale() > 2)
                problems.add(at + "amounts can have at most 2 decimal places.");
            if (l.narration != null && l.narration.length() > 255) problems.add(at + "narration is too long (maximum 255 characters).");

            if (l.memberNumber != null && !l.memberNumber.isBlank()) {
                Integer found = jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE member_number = ?", Integer.class, l.memberNumber.trim());
                if (found == null || found == 0) problems.add(at + "member number '" + l.memberNumber.trim() + "' was not found.");
            }
            totalDebit = totalDebit.add(d);
            totalCredit = totalCredit.add(c);
            seenAccounts.add(l.glAccountId);
        }

        if (totalDebit.compareTo(totalCredit) != 0) {
            BigDecimal diff = totalDebit.subtract(totalCredit).abs();
            problems.add("The entry is not balanced: total debits are " + kes(totalDebit) + " but total credits are " + kes(totalCredit)
                    + " (difference " + kes(diff) + "). " + (totalDebit.compareTo(totalCredit) > 0 ? "Add " + kes(diff) + " of credit or reduce the debits."
                    : "Add " + kes(diff) + " of debit or reduce the credits.") + " Debits must always equal credits.");
        } else if (totalDebit.signum() == 0 && problems.isEmpty()) {
            problems.add("The entry has no amounts.");
        }
        if (seenAccounts.size() == 1 && problems.isEmpty())
            problems.add("All lines use the same account, so the entry would have no effect. Use a different account for the opposite side.");
        return problems;
    }

    // ---------------------------------------------------------------- create / workflow

    @Transactional
    public Map<String, Object> create(EntryIn in, User user) {
        List<String> problems = validate(in);
        if (!problems.isEmpty()) throw new JournalException(problems);

        BigDecimal total = BigDecimal.ZERO;
        for (LineIn l : in.lines) total = total.add(money(l.debit));

        String source = in.sourceType == null || in.sourceType.isBlank() ? "MANUAL" : in.sourceType.trim().toUpperCase();
        Long id = insertEntry(in.entryDate, in.description.trim(), in.reference, source, in.sourceId, total, user.getId(), null);
        int no = 1;
        for (LineIn l : in.lines) {
            insertLine(id, no++, l.glAccountId, money(l.debit), money(l.credit), l.narration, l.memberNumber);
        }
        history(id, "CREATED", user, "Submitted for approval");
        Map<String, Object> saved = get(id);
        notifyApprovers(id, String.valueOf(saved.get("entry_number")), total, user);
        return saved;
    }

    private Long insertEntry(LocalDate date, String desc, String ref, String source, String sourceId,
                             BigDecimal total, Long createdBy, Long reverses) {
        jdbc.update("INSERT INTO journal_entries (entry_date, description, reference, source_type, source_id, status, total_amount, " +
                        "reverses_entry_id, created_by, created_at) VALUES (?,?,?,?,?, 'PENDING', ?,?,?,?)",
                Date.valueOf(date), desc, blankToNull(ref), source, blankToNull(sourceId), total, reverses, createdBy, LocalDateTime.now());
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("UPDATE journal_entries SET entry_number = ? WHERE id = ?",
                String.format("JE-%d-%06d", date.getYear(), id), id);
        return id;
    }

    private void insertLine(Long entryId, int no, Integer accountId, BigDecimal d, BigDecimal c, String narration, String memberNumber) {
        Long memberId = null;
        if (memberNumber != null && !memberNumber.isBlank()) {
            memberId = jdbc.queryForObject("SELECT id FROM members WHERE member_number = ?", Long.class, memberNumber.trim());
        }
        jdbc.update("INSERT INTO journal_lines (journal_entry_id, line_no, gl_account_id, debit, credit, narration, member_id) VALUES (?,?,?,?,?,?,?)",
                entryId, no, accountId, d, c, blankToNull(narration), memberId);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private void history(Long entryId, String action, User user, String note) {
        jdbc.update("INSERT INTO journal_entry_history (journal_entry_id, action, actor_id, actor_name, note, created_at) VALUES (?,?,?,?,?,?)",
                entryId, action, user.getId(), user.getUsername(), note, LocalDateTime.now());
    }

    private Map<String, Object> header(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM journal_entries WHERE id = ?", id);
        if (rows.isEmpty()) throw new JournalException("Journal entry not found.");
        return rows.get(0);
    }

    @Transactional
    public Map<String, Object> approve(Long id, User approver) {
        assertCanApprove(approver);
        Map<String, Object> h = header(id);
        if (!"PENDING".equals(h.get("status")))
            throw new JournalException("Only entries waiting for approval can be approved. This entry is " + h.get("status") + ".");
        java.sql.Date entryDate = (java.sql.Date) h.get("entry_date");
        if (entryDate != null && lockedThrough() != null && !entryDate.toLocalDate().isAfter(lockedThrough()) && h.get("reverses_entry_id") == null)
            throw new JournalException("This entry is dated " + entryDate + ", which is in a closed period (closed through " + lockedThrough() + "). Reject it and re-enter it with an open date, or ask an Admin to reopen the period.");
        if (Objects.equals(((Number) h.get("created_by")).longValue(), approver.getId()))
            throw new JournalException("You created this entry, so you cannot approve it. Another authorised user must approve it.");

        // Re-check balance straight from the stored lines: nothing unbalanced can ever be posted.
        Map<String, Object> sums = jdbc.queryForMap("SELECT COALESCE(SUM(debit),0) d, COALESCE(SUM(credit),0) c, COUNT(*) n FROM journal_lines WHERE journal_entry_id = ?", id);
        BigDecimal d = (BigDecimal) sums.get("d"), c = (BigDecimal) sums.get("c");
        if (d.compareTo(c) != 0 || ((Number) sums.get("n")).intValue() < 2)
            throw new JournalException("This entry is not balanced (debits " + kes(d) + ", credits " + kes(c) + ") and cannot be approved.");

        jdbc.update("UPDATE journal_entries SET status='APPROVED', approved_by=?, approved_at=?, rejection_reason=NULL WHERE id=?",
                approver.getId(), LocalDateTime.now(), id);
        Number reverses = (Number) h.get("reverses_entry_id");
        if (reverses != null) {
            jdbc.update("UPDATE journal_entries SET status='REVERSED', reversed_by_entry_id=? WHERE id=?", id, reverses.longValue());
            history(reverses.longValue(), "REVERSED", approver, "Reversed by " + h.get("entry_number"));
        }
        history(id, "APPROVED", approver, "Approved and posted");
        return get(id);
    }

    @Transactional
    public Map<String, Object> reject(Long id, User user, String reason) {
        assertCanApprove(user);
        Map<String, Object> h = header(id);
        if (!"PENDING".equals(h.get("status")))
            throw new JournalException("Only entries waiting for approval can be rejected. This entry is " + h.get("status") + ".");
        if (reason == null || reason.trim().length() < 3)
            throw new JournalException("Please give a reason for rejecting the entry.");
        jdbc.update("UPDATE journal_entries SET status='REJECTED', approved_by=?, approved_at=?, rejection_reason=? WHERE id=?",
                user.getId(), LocalDateTime.now(), reason.trim(), id);
        history(id, "REJECTED", user, reason.trim());
        return get(id);
    }

    /** Creates a PENDING entry that is the exact mirror of an approved one. Posting it marks the original REVERSED. */
    @Transactional
    public Map<String, Object> reverse(Long id, User user, String reason) {
        Map<String, Object> h = header(id);
        if (!"APPROVED".equals(h.get("status")))
            throw new JournalException("Only approved (posted) entries can be reversed. This entry is " + h.get("status") + ".");
        if (h.get("reverses_entry_id") != null)
            throw new JournalException("This entry is itself a reversal and cannot be reversed again. Create a new entry instead.");
        if (h.get("reversed_by_entry_id") != null)
            throw new JournalException("This entry has already been reversed.");
        Integer open = jdbc.queryForObject("SELECT COUNT(*) FROM journal_entries WHERE reverses_entry_id = ? AND status = 'PENDING'", Integer.class, id);
        if (open != null && open > 0)
            throw new JournalException("A reversal of this entry is already waiting for approval.");
        if (reason == null || reason.trim().length() < 3)
            throw new JournalException("Please give a reason for the reversal.");

        Long rid = insertEntry(LocalDate.now(), "Reversal of " + h.get("entry_number") + ": " + reason.trim(),
                (String) h.get("entry_number"), "REVERSAL", String.valueOf(id), (BigDecimal) h.get("total_amount"), user.getId(), id);
        // Debits become credits and credits become debits.
        jdbc.update("INSERT INTO journal_lines (journal_entry_id, line_no, gl_account_id, debit, credit, narration, member_id) " +
                        "SELECT ?, line_no, gl_account_id, credit, debit, narration, member_id FROM journal_lines WHERE journal_entry_id = ?", rid, id);
        history(rid, "CREATED", user, "Reversal of " + h.get("entry_number") + ": " + reason.trim());
        history(id, "REVERSAL_REQUESTED", user, reason.trim());
        return get(rid);
    }

    // ---------------------------------------------------------------- reads

    public Map<String, Object> get(Long id) {
        Map<String, Object> h = new LinkedHashMap<>(jdbc.queryForMap(
                "SELECT e.*, cu.username AS created_by_name, au.username AS approved_by_name " +
                        "FROM journal_entries e LEFT JOIN users cu ON cu.id = e.created_by LEFT JOIN users au ON au.id = e.approved_by WHERE e.id = ?", id));
        h.put("lines", jdbc.queryForList(
                "SELECT l.line_no, l.gl_account_id, a.code AS account_code, a.name AS account_name, l.debit, l.credit, l.narration, " +
                        "m.member_number, m.full_name AS member_name FROM journal_lines l JOIN gl_accounts a ON a.id = l.gl_account_id " +
                        "LEFT JOIN members m ON m.id = l.member_id WHERE l.journal_entry_id = ? ORDER BY l.line_no", id));
        h.put("history", jdbc.queryForList("SELECT action, actor_name, note, created_at FROM journal_entry_history WHERE journal_entry_id = ? ORDER BY id", id));
        return h;
    }

    public List<Map<String, Object>> list(String status, LocalDate from, LocalDate to, Integer accountId, String memberNumber, String q) {
        StringBuilder sql = new StringBuilder(
                "SELECT e.id, e.entry_number, e.entry_date, e.description, e.reference, e.source_type, e.status, e.total_amount, " +
                        "e.created_at, e.approved_at, e.rejection_reason, e.reverses_entry_id, e.reversed_by_entry_id, " +
                        "cu.username AS created_by_name, au.username AS approved_by_name FROM journal_entries e " +
                        "LEFT JOIN users cu ON cu.id = e.created_by LEFT JOIN users au ON au.id = e.approved_by WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) { sql.append(" AND e.status = ?"); args.add(status.toUpperCase()); }
        if (from != null) { sql.append(" AND e.entry_date >= ?"); args.add(Date.valueOf(from)); }
        if (to != null) { sql.append(" AND e.entry_date <= ?"); args.add(Date.valueOf(to)); }
        if (accountId != null) { sql.append(" AND EXISTS (SELECT 1 FROM journal_lines l WHERE l.journal_entry_id = e.id AND l.gl_account_id = ?)"); args.add(accountId); }
        if (memberNumber != null && !memberNumber.isBlank()) {
            sql.append(" AND EXISTS (SELECT 1 FROM journal_lines l JOIN members m ON m.id = l.member_id WHERE l.journal_entry_id = e.id AND m.member_number = ?)");
            args.add(memberNumber.trim());
        }
        if (q != null && !q.isBlank()) {
            sql.append(" AND (e.entry_number LIKE ? OR e.description LIKE ? OR e.reference LIKE ?)");
            String like = "%" + q.trim() + "%"; args.add(like); args.add(like); args.add(like);
        }
        sql.append(" ORDER BY e.entry_date DESC, e.id DESC LIMIT 1000");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    public List<Map<String, Object>> accounts() {
        return jdbc.queryForList("SELECT id, code, name, account_type, is_active, " +
                "CASE WHEN account_type IN ('ASSET','EXPENSE') THEN 'DEBIT' ELSE 'CREDIT' END AS normal_side " +
                "FROM gl_accounts ORDER BY display_order, code");
    }

    /** Ledger of one account: opening balance, every approved line, running balance on the account's normal side. */
    public Map<String, Object> accountLedger(Integer accountId, LocalDate from, LocalDate to) {
        List<Map<String, Object>> acc = jdbc.queryForList("SELECT id, code, name, account_type FROM gl_accounts WHERE id = ?", accountId);
        if (acc.isEmpty()) throw new JournalException("Account not found.");
        String type = (String) acc.get(0).get("account_type");
        boolean debitNormal = "ASSET".equals(type) || "EXPENSE".equals(type);

        BigDecimal opening = BigDecimal.ZERO;
        if (from != null) {
            Map<String, Object> o = jdbc.queryForMap("SELECT COALESCE(SUM(l.debit),0) d, COALESCE(SUM(l.credit),0) c FROM journal_lines l " +
                    "JOIN journal_entries e ON e.id = l.journal_entry_id WHERE l.gl_account_id = ? AND e.status IN ('APPROVED','REVERSED') AND e.entry_date < ?",
                    accountId, Date.valueOf(from));
            opening = side((BigDecimal) o.get("d"), (BigDecimal) o.get("c"), debitNormal);
        }
        StringBuilder sql = new StringBuilder("SELECT e.entry_date, e.entry_number, e.description, e.reference, e.source_type, l.debit, l.credit, l.narration, " +
                "m.member_number, m.full_name AS member_name FROM journal_lines l JOIN journal_entries e ON e.id = l.journal_entry_id " +
                "LEFT JOIN members m ON m.id = l.member_id WHERE l.gl_account_id = ? AND e.status IN ('APPROVED','REVERSED')");
        List<Object> args = new ArrayList<>(); args.add(accountId);
        if (from != null) { sql.append(" AND e.entry_date >= ?"); args.add(Date.valueOf(from)); }
        if (to != null) { sql.append(" AND e.entry_date <= ?"); args.add(Date.valueOf(to)); }
        sql.append(" ORDER BY e.entry_date, e.id, l.line_no");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());

        BigDecimal running = opening, td = BigDecimal.ZERO, tc = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) {
            BigDecimal d = (BigDecimal) r.get("debit"), c = (BigDecimal) r.get("credit");
            td = td.add(d); tc = tc.add(c);
            running = running.add(side(d, c, debitNormal));
            r.put("balance", running);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("account", acc.get(0));
        out.put("normalSide", debitNormal ? "DEBIT" : "CREDIT");
        out.put("openingBalance", opening);
        out.put("totalDebit", td);
        out.put("totalCredit", tc);
        out.put("closingBalance", running);
        out.put("rows", rows);
        return out;
    }

    private static BigDecimal side(BigDecimal d, BigDecimal c, boolean debitNormal) {
        return debitNormal ? d.subtract(c) : c.subtract(d);
    }

    /** Every posting that touched one member, in date order. */
    public Map<String, Object> memberLedger(String memberNumber, LocalDate from, LocalDate to) {
        List<Map<String, Object>> m = jdbc.queryForList("SELECT id, member_number, full_name FROM members WHERE member_number = ?", memberNumber == null ? "" : memberNumber.trim());
        if (m.isEmpty()) throw new JournalException("Member '" + memberNumber + "' was not found.");
        StringBuilder sql = new StringBuilder("SELECT e.entry_date, e.entry_number, e.description, e.source_type, a.code AS account_code, a.name AS account_name, " +
                "l.debit, l.credit, l.narration FROM journal_lines l JOIN journal_entries e ON e.id = l.journal_entry_id " +
                "JOIN gl_accounts a ON a.id = l.gl_account_id WHERE l.member_id = ? AND e.status IN ('APPROVED','REVERSED')");
        List<Object> args = new ArrayList<>(); args.add(m.get(0).get("id"));
        if (from != null) { sql.append(" AND e.entry_date >= ?"); args.add(Date.valueOf(from)); }
        if (to != null) { sql.append(" AND e.entry_date <= ?"); args.add(Date.valueOf(to)); }
        sql.append(" ORDER BY e.entry_date, e.id, l.line_no");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("member", m.get(0));
        out.put("rows", jdbc.queryForList(sql.toString(), args.toArray()));
        return out;
    }

    /** Trial balance of approved postings as at a date. total debits must equal total credits; the result says so explicitly. */
    public Map<String, Object> trialBalance(LocalDate asAt) {
        return trialBalance(null, asAt);
    }

    /**
     * Trial balance. With no {@code from} it is cumulative to {@code to} (as at). With a {@code from} it is a period report:
     * each account shows its opening balance (everything before {@code from}), the debits and credits posted in the period,
     * and the closing balance at {@code to}. The closing columns are the same debit_balance / credit_balance as the as-at report.
     */
    public Map<String, Object> trialBalance(LocalDate from, LocalDate to) {
        LocalDate date = to == null ? LocalDate.now() : to;
        if (from != null && from.isAfter(date)) throw new JournalException("The 'from' date must not be after the 'to' date.");
        Date fromSql = Date.valueOf(from == null ? LocalDate.of(1900, 1, 1) : from);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT a.id, a.code, a.name, a.account_type, COALESCE(SUM(l.debit),0) AS debit_total, COALESCE(SUM(l.credit),0) AS credit_total, " +
                        "COALESCE(SUM(CASE WHEN e.entry_date < ? THEN l.debit ELSE 0 END),0) AS open_debit, " +
                        "COALESCE(SUM(CASE WHEN e.entry_date < ? THEN l.credit ELSE 0 END),0) AS open_credit " +
                        "FROM gl_accounts a JOIN journal_lines l ON l.gl_account_id = a.id JOIN journal_entries e ON e.id = l.journal_entry_id " +
                        "WHERE e.status IN ('APPROVED','REVERSED') AND e.entry_date <= ? " +
                        // an entry and its reversal posted on the same date cancel out exactly; leave both out so they do not inflate the period movement
                        "AND NOT (e.status = 'REVERSED' AND EXISTS (SELECT 1 FROM journal_entries r WHERE r.reverses_entry_id = e.id AND r.entry_date = e.entry_date AND r.status IN ('APPROVED','REVERSED'))) " +
                        "AND NOT (e.reverses_entry_id IS NOT NULL AND EXISTS (SELECT 1 FROM journal_entries o WHERE o.id = e.reverses_entry_id AND o.entry_date = e.entry_date AND o.status IN ('APPROVED','REVERSED'))) " +
                        "GROUP BY a.id, a.code, a.name, a.account_type ORDER BY a.display_order, a.code",
                fromSql, fromSql, Date.valueOf(date));
        BigDecimal dr = BigDecimal.ZERO, cr = BigDecimal.ZERO, odr = BigDecimal.ZERO, ocr = BigDecimal.ZERO, pdr = BigDecimal.ZERO, pcr = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) {
            BigDecimal totD = (BigDecimal) r.get("debit_total"), totC = (BigDecimal) r.get("credit_total");
            BigDecimal opD = (BigDecimal) r.get("open_debit"), opC = (BigDecimal) r.get("open_credit");
            BigDecimal net = totD.subtract(totC);
            BigDecimal d = net.signum() > 0 ? net : BigDecimal.ZERO, c = net.signum() < 0 ? net.negate() : BigDecimal.ZERO;
            r.put("debit_balance", d); r.put("credit_balance", c);
            dr = dr.add(d); cr = cr.add(c);
            BigDecimal oNet = opD.subtract(opC);
            BigDecimal od = oNet.signum() > 0 ? oNet : BigDecimal.ZERO, oc = oNet.signum() < 0 ? oNet.negate() : BigDecimal.ZERO;
            r.put("opening_debit", od); r.put("opening_credit", oc);
            odr = odr.add(od); ocr = ocr.add(oc);
            BigDecimal pD = totD.subtract(opD), pC = totC.subtract(opC);
            r.put("period_debit", pD); r.put("period_credit", pC);
            pdr = pdr.add(pD); pcr = pcr.add(pC);
        }
        // a period report keeps accounts that were touched in the period or carry a balance; drop accounts with nothing at all
        if (from != null) rows.removeIf(r -> ((BigDecimal) r.get("period_debit")).signum() == 0 && ((BigDecimal) r.get("period_credit")).signum() == 0
                && ((BigDecimal) r.get("debit_balance")).signum() == 0 && ((BigDecimal) r.get("credit_balance")).signum() == 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from == null ? "" : from.toString());
        out.put("openingDebit", odr); out.put("openingCredit", ocr);
        out.put("periodDebit", pdr); out.put("periodCredit", pcr);
        out.put("asAt", date.toString());
        out.put("rows", rows);
        out.put("totalDebit", dr);
        out.put("totalCredit", cr);
        out.put("balanced", dr.compareTo(cr) == 0);
        out.put("difference", dr.subtract(cr).abs());
        return out;
    }

    // ---------------------------------------------------------------- financial statements (from posted entries only)

    private List<Map<String, Object>> typeBalances(String type, LocalDate from, LocalDate to) {
        boolean debitNormal = "ASSET".equals(type) || "EXPENSE".equals(type);
        StringBuilder sql = new StringBuilder("SELECT a.code, a.name, a.section_label, COALESCE(SUM(l.debit),0) AS d, COALESCE(SUM(l.credit),0) AS c " +
                "FROM gl_accounts a JOIN journal_lines l ON l.gl_account_id = a.id JOIN journal_entries e ON e.id = l.journal_entry_id " +
                "WHERE a.account_type = ? AND e.status IN ('APPROVED','REVERSED')");
        List<Object> args = new ArrayList<>(); args.add(type);
        if (from != null) { sql.append(" AND e.entry_date >= ?"); args.add(Date.valueOf(from)); }
        if (to != null) { sql.append(" AND e.entry_date <= ?"); args.add(Date.valueOf(to)); }
        sql.append(" GROUP BY a.code, a.name, a.section_label, a.display_order ORDER BY a.display_order, a.code");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            BigDecimal amt = side((BigDecimal) r.get("d"), (BigDecimal) r.get("c"), debitNormal);
            if (amt.signum() == 0) continue;
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("code", r.get("code")); o.put("name", r.get("name")); o.put("section", r.get("section_label")); o.put("amount", amt);
            out.add(o);
        }
        return out;
    }

    private static BigDecimal sum(List<Map<String, Object>> rows) {
        BigDecimal t = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) t = t.add((BigDecimal) r.get("amount"));
        return t;
    }

    /** Surplus (revenue less expenses) for a period, from posted entries. */
    public Map<String, Object> incomeStatement(LocalDate from, LocalDate to) {
        LocalDate end = to == null ? LocalDate.now() : to;
        List<Map<String, Object>> revenue = typeBalances("REVENUE", from, end), expenses = typeBalances("EXPENSE", from, end);
        BigDecimal r = sum(revenue), x = sum(expenses);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from == null ? "" : from.toString());
        out.put("to", end.toString());
        out.put("revenue", revenue); out.put("totalRevenue", r);
        out.put("expenses", expenses); out.put("totalExpenses", x);
        out.put("surplus", r.subtract(x));
        return out;
    }

    /** Assets = Liabilities + Equity + surplus not yet closed to reserves. The result says whether it balances. */
    public Map<String, Object> balanceSheet(LocalDate asAt) {
        LocalDate date = asAt == null ? LocalDate.now() : asAt;
        List<Map<String, Object>> assets = typeBalances("ASSET", null, date), liabilities = typeBalances("LIABILITY", null, date), equity = typeBalances("EQUITY", null, date);
        BigDecimal surplus = sum(typeBalances("REVENUE", null, date)).subtract(sum(typeBalances("EXPENSE", null, date)));
        BigDecimal a = sum(assets), l = sum(liabilities), e = sum(equity);
        BigDecimal right = l.add(e).add(surplus);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("asAt", date.toString());
        out.put("assets", assets); out.put("totalAssets", a);
        out.put("liabilities", liabilities); out.put("totalLiabilities", l);
        out.put("equity", equity); out.put("totalEquity", e);
        out.put("surplusNotClosed", surplus);
        out.put("totalLiabilitiesAndEquity", right);
        out.put("balanced", a.compareTo(right) == 0);
        out.put("difference", a.subtract(right).abs());
        return out;
    }

    // ---------------------------------------------------------------- export

    public byte[] toExcel(String title, List<String> headers, List<List<Object>> rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet(title.length() > 30 ? title.substring(0, 30) : title);
            Font bold = wb.createFont(); bold.setBold(true);
            CellStyle head = wb.createCellStyle(); head.setFont(bold);
            head.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex()); head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle num = wb.createCellStyle(); num.setDataFormat(wb.createDataFormat().getFormat("#,##0.00"));
            Row t = sh.createRow(0); Cell tc = t.createCell(0); tc.setCellValue(title); tc.setCellStyle(head);
            Row h = sh.createRow(2);
            for (int i = 0; i < headers.size(); i++) { Cell c = h.createCell(i); c.setCellValue(headers.get(i)); c.setCellStyle(head); }
            int r = 3;
            for (List<Object> row : rows) {
                Row rr = sh.createRow(r++);
                for (int i = 0; i < row.size(); i++) {
                    Object v = row.get(i); Cell c = rr.createCell(i);
                    if (v instanceof BigDecimal) { c.setCellValue(((BigDecimal) v).doubleValue()); c.setCellStyle(num); }
                    else if (v != null) c.setCellValue(v.toString());
                }
            }
            for (int i = 0; i < headers.size(); i++) sh.autoSizeColumn(i);
            wb.write(out);
            return out.toByteArray();
        }
    }

    public byte[] toCsv(List<String> headers, List<List<Object>> rows) {
        StringBuilder sb = new StringBuilder("﻿");
        sb.append(String.join(",", headers.stream().map(JournalService::csv).toList())).append("\r\n");
        for (List<Object> row : rows) {
            sb.append(String.join(",", row.stream().map(v -> csv(v == null ? "" : v.toString())).toList())).append("\r\n");
        }
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String csv(String s) {
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    /** Journal register: one row per line, so the file shows both sides of every entry. */
    public List<List<Object>> registerRows(List<Map<String, Object>> entries) {
        List<List<Object>> rows = new ArrayList<>();
        for (Map<String, Object> e : entries) {
            Map<String, Object> full = get(((Number) e.get("id")).longValue());
            @SuppressWarnings("unchecked") List<Map<String, Object>> lines = (List<Map<String, Object>>) full.get("lines");
            for (Map<String, Object> l : lines) {
                rows.add(Arrays.asList(e.get("entry_number"), String.valueOf(e.get("entry_date")), e.get("status"), e.get("source_type"),
                        e.get("description"), e.get("reference"), l.get("account_code"), l.get("account_name"),
                        l.get("debit"), l.get("credit"), l.get("narration"), l.get("member_number"), l.get("member_name"),
                        e.get("created_by_name"), e.get("approved_by_name"), String.valueOf(e.get("approved_at") == null ? "" : e.get("approved_at"))));
            }
        }
        return rows;
    }

    public static final List<String> REGISTER_HEADERS = List.of("Entry No", "Date", "Status", "Source", "Description", "Reference",
            "Account Code", "Account", "Debit", "Credit", "Narration", "Member No", "Member", "Created By", "Approved By", "Approved At");
}
