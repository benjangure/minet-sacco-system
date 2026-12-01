package com.minet.sacco.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automatic postings. Every row written to the transactions table (deposit, withdrawal, loan disbursement,
 * repayment, interest, fee ...) gets its own balanced, already-approved journal entry, in the same database
 * transaction, so the GL cannot miss a movement. What debits and credits what is data (gl_posting_rules),
 * so the accountants can change it without a release.
 *
 * Safety rules:
 *  - a transaction that is still PENDING / FAILED / CANCELLED / TIMEOUT is not posted (M-Pesa writes the row first);
 *  - it is posted exactly once (source_type + source_id);
 *  - if the transaction row is later deleted (rollback, loan deletion) the entry is reversed, never erased;
 *  - a posting problem (missing account, no rule) never blocks the member's transaction: it appears under
 *    "Unposted" with the reason, and can be posted in one click once fixed;
 *  - movements labelled as opening balances / migrated loans go against the suspense account, not the bank;
 *  - a transaction dated inside a closed period is posted on the first open day (original date kept in the text);
 *  - the Reconcile report compares the ledger with member balances and the loan book, so anything that bypasses
 *    transactions is still caught.
 */
@Service
public class JournalPostingService {
    private static final Logger log = LoggerFactory.getLogger(JournalPostingService.class);
    private static final Pattern LOAN_NO = Pattern.compile("(LN-\\d{4}-\\d+)");
    private static final String SRC = "TRANSACTION";

    /** Hibernate entity listeners are created by Hibernate, so they reach this bean through a static handle. */
    private static volatile JournalPostingService instance;
    public static JournalPostingService get() { return instance; }

    @Autowired private JdbcTemplate jdbc;

    @PostConstruct
    void register() { instance = this; }

    private static class Prep {
        String ruleKey, debitCode, creditCode, reason;
        Integer debitId, creditId;
        boolean waiting;   // not an error: the transaction simply is not final yet
        boolean ignored;   // failed / cancelled: never a movement of money
    }

    // ------------------------------------------------------------------ planning

    private static boolean isOpening(String description) {
        if (description == null) return false;
        String u = description.toUpperCase();
        return u.contains("OPENING BALANCE") || u.contains("[MIGRATED]");
    }

    private String ruleKeyFor(String type, String accountType, String description) {
        String d = description == null ? "" : description;
        boolean opening = isOpening(d);
        switch (type) {
            case "DEPOSIT":
                if (d.startsWith("Share transfer IN")) return "SHARE_TRANSFER_IN";
                // a held loan overpayment moved to savings comes from what the sacco owes the member, not from the bank
                if (d.startsWith("Overpayment moved to savings")) return "OVERPAYMENT_TO_SAVINGS";
                if (opening) return "SHARES".equals(accountType) ? "OPENING_SHARES" : "OPENING_DEPOSIT";
                return "DEPOSIT_" + bucket(accountType);
            case "WITHDRAWAL":
                if (d.startsWith("Share transfer OUT")) return "SHARE_TRANSFER_OUT";
                // a NEGATIVE opening balance (the member starts below zero) is the mirror of an opening deposit
                if (opening && !"SHARES".equals(accountType)) return "OPENING_DEPOSIT_NEG";
                return "WITHDRAWAL_" + bucket(accountType);
            case "LOAN_DISBURSEMENT": return opening ? "OPENING_LOAN" : "LOAN_DISBURSEMENT";
            case "LOAN_REPAYMENT": return d.toUpperCase().contains("SAVINGS_DEDUCTION") ? "LOAN_REPAYMENT_SAVINGS" : "LOAN_REPAYMENT";
            case "INTEREST": return "LOAN_INTEREST";
            case "LOAN_DEFAULT_DEBIT": return "LOAN_DEFAULT_DEBIT";
            case "ENTRANCE_FEE": return "ENTRANCE_FEE";
            case "BANK_CHARGE": return "BANK_CHARGE";
            default: return null;
        }
    }

    private static String bucket(String accountType) {
        if ("SAVINGS".equals(accountType)) return "SAVINGS";
        if ("SHARES".equals(accountType)) return "SHARES";
        return "OTHER";
    }

    private static boolean isFailed(String description) {
        if (description == null) return false;
        String u = description.toUpperCase();
        return u.contains("FAILED") || u.contains("CANCELLED") || u.contains("TIMEOUT");
    }

    private static boolean isPending(String description) {
        return description != null && description.toUpperCase().contains("PENDING");
    }

    private String loanAccountCode(String description) {
        if (description != null) {
            Matcher m = LOAN_NO.matcher(description);
            if (m.find()) {
                List<Long> product = jdbc.queryForList("SELECT loan_product_id FROM loans WHERE loan_number = ?", Long.class, m.group(1));
                if (!product.isEmpty() && product.get(0) != null) {
                    List<String> code = jdbc.queryForList("SELECT gl_code FROM gl_loan_product_accounts WHERE loan_product_id = ?", String.class, product.get(0));
                    if (!code.isEmpty()) return code.get(0);
                }
            }
        }
        List<String> def = jdbc.queryForList("SELECT debit_code FROM gl_posting_rules WHERE rule_key = 'LOAN_DEFAULT_ACCOUNT'", String.class);
        return def.isEmpty() ? null : def.get(0);
    }

    private Integer accountId(String code) {
        if (code == null) return null;
        List<Integer> ids = jdbc.queryForList("SELECT id FROM gl_accounts WHERE code = ? AND is_active = 1", Integer.class, code);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private Prep prepareRule(String ruleKey, String description) {
        Prep p = new Prep();
        p.ruleKey = ruleKey;
        if (ruleKey == null) { p.reason = "No posting rule for this kind of transaction"; return p; }
        List<Map<String, Object>> rule = jdbc.queryForList("SELECT debit_code, credit_code, enabled FROM gl_posting_rules WHERE rule_key = ?", ruleKey);
        if (rule.isEmpty()) { p.reason = "Posting rule " + ruleKey + " is missing"; return p; }
        Object enabled = rule.get(0).get("enabled");
        boolean on = enabled instanceof Boolean ? (Boolean) enabled : enabled instanceof Number && ((Number) enabled).intValue() != 0;
        if (!on) { p.reason = "Posting rule " + ruleKey + " is switched off"; return p; }

        p.debitCode = (String) rule.get(0).get("debit_code");
        p.creditCode = (String) rule.get(0).get("credit_code");
        if ("{LOAN}".equals(p.debitCode)) p.debitCode = loanAccountCode(description);
        if ("{LOAN}".equals(p.creditCode)) p.creditCode = loanAccountCode(description);

        p.debitId = accountId(p.debitCode);
        p.creditId = accountId(p.creditCode);
        if (p.debitId == null) { p.reason = "GL account " + p.debitCode + " (debit side of " + ruleKey + ") does not exist or is inactive"; return p; }
        if (p.creditId == null) { p.reason = "GL account " + p.creditCode + " (credit side of " + ruleKey + ") does not exist or is inactive"; return p; }
        if (p.debitId.equals(p.creditId)) { p.reason = "Rule " + ruleKey + " debits and credits the same account"; return p; }
        return p;
    }

    private Prep prepare(Map<String, Object> tx) {
        String type = String.valueOf(tx.get("transaction_type"));
        String description = (String) tx.get("description");
        if (isFailed(description)) { Prep p = new Prep(); p.ignored = true; p.reason = "Not a movement of money (failed, cancelled or timed out)"; return p; }
        if (isPending(description)) { Prep p = new Prep(); p.waiting = true; p.reason = "Waiting: the transaction is still pending"; return p; }
        return prepareRule(ruleKeyFor(type, (String) tx.get("account_type"), description), description);
    }

    private Map<String, Object> loadTx(long txId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT t.id, t.transaction_type, t.amount, t.description, t.transaction_date, t.created_by, a.account_type, a.member_id " +
                        "FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ?", txId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public boolean isPosted(String sourceType, String sourceId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM journal_entries WHERE source_type = ? AND source_id = ?", Integer.class, sourceType, sourceId);
        return n != null && n > 0;
    }

    private LocalDate lockedThrough() {
        List<String> v = jdbc.queryForList("SELECT setting_value FROM journal_settings WHERE setting_key = 'locked_through'", String.class);
        try { return v.isEmpty() || v.get(0) == null || v.get(0).isBlank() ? null : LocalDate.parse(v.get(0).trim()); } catch (Exception e) { return null; }
    }

    // ------------------------------------------------------------------ posting

    /** Writes one balanced, approved entry. Returns null when done, otherwise the reason it was not written. */
    private String insertAuto(Prep p, String sourceType, String sourceId, Long memberId, BigDecimal amountIn, LocalDate date, String text, long by, String note) {
        BigDecimal amount = amountIn.setScale(2, RoundingMode.HALF_UP);
        if (amount.signum() <= 0) return "Amount must be greater than zero";

        String suffix = "";
        LocalDate locked = lockedThrough();
        if (locked != null && !date.isAfter(locked)) {          // never change a closed period
            suffix = " (original date " + date + ", period closed)";
            date = locked.plusDays(1);
        }
        String desc = text + suffix;
        if (desc.length() > 490) desc = desc.substring(0, 490);

        jdbc.update("INSERT INTO journal_entries (entry_date, description, reference, source_type, source_id, status, total_amount, created_by, created_at, approved_at) " +
                        "VALUES (?,?,?,?,?, 'APPROVED', ?, ?, ?, ?)",
                java.sql.Date.valueOf(date), desc, ("TRANSACTION".equals(sourceType) ? "TX" : sourceType) + "-" + sourceId, sourceType, sourceId, amount, by, LocalDateTime.now(), LocalDateTime.now());
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        try {
            jdbc.update("UPDATE journal_entries SET entry_number = ? WHERE id = ?", String.format("JE-%d-%06d", date.getYear(), id), id);
            jdbc.update("INSERT INTO journal_lines (journal_entry_id, line_no, gl_account_id, debit, credit, narration, member_id) VALUES (?,1,?,?,0,?,?)",
                    id, p.debitId, amount, p.ruleKey, memberId);
            jdbc.update("INSERT INTO journal_lines (journal_entry_id, line_no, gl_account_id, debit, credit, narration, member_id) VALUES (?,2,?,0,?,?,?)",
                    id, p.creditId, amount, p.ruleKey, memberId);
            jdbc.update("INSERT INTO journal_entry_history (journal_entry_id, action, actor_id, actor_name, note, created_at) VALUES (?,?,?,?,?,?)",
                    id, "AUTO_POSTED", by, "System", note + " (" + p.ruleKey + ")", LocalDateTime.now());
        } catch (RuntimeException e) {
            // never leave a header without both lines
            jdbc.update("DELETE FROM journal_lines WHERE journal_entry_id = ?", id);
            jdbc.update("DELETE FROM journal_entry_history WHERE journal_entry_id = ?", id);
            jdbc.update("DELETE FROM journal_entries WHERE id = ?", id);
            throw e;
        }
        return null;
    }

    /** Posts one transaction. Returns null when posted (or already posted), otherwise the reason it was not. */
    @Transactional
    public String post(long txId) {
        Map<String, Object> tx = loadTx(txId);
        if (tx == null) return "Transaction not found";
        if (isPosted(SRC, String.valueOf(txId))) return null;
        Prep p = prepare(tx);
        if (p.reason != null) return p.reason;

        Object td = tx.get("transaction_date");
        LocalDate date = td instanceof Timestamp ? ((Timestamp) td).toLocalDateTime().toLocalDate()
                : td instanceof LocalDateTime ? ((LocalDateTime) td).toLocalDate() : LocalDate.now();
        Number createdBy = (Number) tx.get("created_by");
        Number memberId = (Number) tx.get("member_id");
        String label = String.valueOf(tx.get("transaction_type")).replace('_', ' ').toLowerCase();
        String text = "Auto: " + label + (tx.get("description") == null ? "" : " - " + tx.get("description"));
        return insertAuto(p, SRC, String.valueOf(txId), memberId == null ? null : memberId.longValue(),
                (BigDecimal) tx.get("amount"), date, text, createdBy == null ? 0L : createdBy.longValue(),
                "Posted automatically from transaction #" + txId);
    }

    /**
     * Posts a movement that has no transactions row (a new member's share capital, legacy data migration).
     * Done once per (sourceType, sourceId). Returns null when posted, or the reason it was not.
     */
    @Transactional
    public String postDirect(String sourceType, String sourceId, String ruleKey, Long memberId, BigDecimal amount, LocalDate date, String text, Long createdBy) {
        if (isPosted(sourceType, sourceId)) return null;
        Prep p = prepareRule(ruleKey, text);
        if (p.reason != null) return p.reason;
        return insertAuto(p, sourceType, sourceId, memberId, amount, date == null ? LocalDate.now() : date, text, createdBy == null ? 0L : createdBy,
                "Posted automatically (" + sourceType + " " + sourceId + ")");
    }

    /** Called when a transaction row is deleted: the journal entry is reversed (never erased). */
    @Transactional
    public void reverseForDeletedTransaction(long txId) {
        reverseEntry(SRC, String.valueOf(txId), "transaction #" + txId + " was removed from the system", "Transaction #" + txId + " was deleted");
    }

    /** Reverses the entry written by postDirect for (sourceType, sourceId), e.g. a held overpayment that is cancelled. */
    @Transactional
    public void reverseDirect(String sourceType, String sourceId, String why) {
        reverseEntry(sourceType, sourceId, why, why);
    }

    private void reverseEntry(String sourceType, String sourceId, String why, String historyNote) {
        List<Map<String, Object>> orig = jdbc.queryForList(
                "SELECT id, entry_number, total_amount, entry_date FROM journal_entries WHERE source_type = ? AND source_id = ? AND status = 'APPROVED' ORDER BY id LIMIT 1", sourceType, sourceId);
        if (orig.isEmpty()) return;
        long oid = ((Number) orig.get(0).get("id")).longValue();
        // An automatic reversal undoes the original as if it never happened, so it carries the ORIGINAL entry's date:
        // a trial balance as at any earlier date then shows the pair cancelling out instead of a stray one-sided amount.
        // Only if that date is in a closed period does it fall on the first open day.
        Object od = orig.get(0).get("entry_date");
        LocalDate date = od instanceof java.sql.Date ? ((java.sql.Date) od).toLocalDate() : LocalDate.now();
        LocalDate locked = lockedThrough();
        if (locked != null && !date.isAfter(locked)) date = locked.plusDays(1);
        jdbc.update("INSERT INTO journal_entries (entry_date, description, reference, source_type, source_id, status, total_amount, reverses_entry_id, created_by, created_at, approved_at) " +
                        "VALUES (?,?,?,?,?, 'APPROVED', ?, ?, 0, ?, ?)",
                java.sql.Date.valueOf(date), ("Auto-reversal: " + why).length() > 490 ? ("Auto-reversal: " + why).substring(0, 490) : "Auto-reversal: " + why,
                String.valueOf(orig.get(0).get("entry_number")), "REVERSAL", String.valueOf(oid), orig.get(0).get("total_amount"), oid, LocalDateTime.now(), LocalDateTime.now());
        Long rid = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("UPDATE journal_entries SET entry_number = ? WHERE id = ?", String.format("JE-%d-%06d", date.getYear(), rid), rid);
        jdbc.update("INSERT INTO journal_lines (journal_entry_id, line_no, gl_account_id, debit, credit, narration, member_id) " +
                "SELECT ?, line_no, gl_account_id, credit, debit, narration, member_id FROM journal_lines WHERE journal_entry_id = ?", rid, oid);
        jdbc.update("UPDATE journal_entries SET status = 'REVERSED', reversed_by_entry_id = ? WHERE id = ?", rid, oid);
        jdbc.update("INSERT INTO journal_entry_history (journal_entry_id, action, actor_id, actor_name, note, created_at) VALUES (?,?,0,'System',?,?)",
                rid, "AUTO_POSTED", "Reversal of " + orig.get(0).get("entry_number") + " because " + historyNote, LocalDateTime.now());
        jdbc.update("INSERT INTO journal_entry_history (journal_entry_id, action, actor_id, actor_name, note, created_at) VALUES (?,?,0,'System',?,?)",
                oid, "REVERSED", historyNote.length() > 490 ? historyNote.substring(0, 490) : historyNote, LocalDateTime.now());
    }

    // ------------------------------------------------------------------ reconciliation of postings

    private static final String NOT_POSTED = "NOT EXISTS (SELECT 1 FROM journal_entries e WHERE e.source_type = 'TRANSACTION' AND CAST(e.source_id AS UNSIGNED) = t.id)";
    private static final String REAL_MOVEMENT = "UPPER(COALESCE(t.description,'')) NOT LIKE '%FAILED%' AND UPPER(COALESCE(t.description,'')) NOT LIKE '%CANCELLED%' AND UPPER(COALESCE(t.description,'')) NOT LIKE '%TIMEOUT%'";

    /** Transactions with no journal entry, and why each has not been posted. Failed / cancelled ones are not listed. */
    public List<Map<String, Object>> unposted(int limit) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT t.id, t.transaction_type, t.amount, t.description, t.transaction_date, t.created_by, a.account_type, a.member_id, " +
                        "m.member_number, m.full_name FROM transactions t JOIN accounts a ON a.id = t.account_id LEFT JOIN members m ON m.id = a.member_id " +
                        "WHERE " + NOT_POSTED + " AND " + REAL_MOVEMENT + " ORDER BY t.id LIMIT " + Math.max(1, Math.min(limit, 2000)));
        for (Map<String, Object> r : rows) {
            Prep p = prepare(r);
            r.put("ready", p.reason == null);
            r.put("waiting", p.waiting);
            r.put("reason", p.reason == null ? "Ready to post" : p.reason);
            r.put("rule_key", p.ruleKey);
        }
        return rows;
    }

    /** Number that need attention: not counting transactions that are simply still pending. */
    public Map<String, Object> countUnposted() {
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM transactions t WHERE " + NOT_POSTED + " AND " + REAL_MOVEMENT +
                " AND UPPER(COALESCE(t.description,'')) NOT LIKE '%PENDING%'", Integer.class);
        return Map.of("unposted", total == null ? 0 : total);
    }

    /** Posts every unposted transaction that can be posted now. */
    @Transactional
    public Map<String, Object> postAllReady() {
        int posted = 0, skipped = 0;
        for (Map<String, Object> r : unposted(2000)) {
            if (Boolean.TRUE.equals(r.get("ready")) && post(((Number) r.get("id")).longValue()) == null) posted++;
            else skipped++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("posted", posted);
        out.put("stillUnposted", skipped);
        return out;
    }

    // ------------------------------------------------------------------ ledger vs member balances

    private String ruleCode(String key, boolean debit) {
        List<String> v = jdbc.queryForList("SELECT " + (debit ? "debit_code" : "credit_code") + " FROM gl_posting_rules WHERE rule_key = ?", String.class, key);
        return v.isEmpty() ? null : v.get(0);
    }

    private BigDecimal glBalance(List<String> codes, boolean debitNormal) {
        if (codes.isEmpty()) return BigDecimal.ZERO;
        String in = String.join(",", Collections.nCopies(codes.size(), "?"));
        Map<String, Object> r = jdbc.queryForMap("SELECT COALESCE(SUM(l.debit),0) d, COALESCE(SUM(l.credit),0) c FROM journal_lines l " +
                "JOIN journal_entries e ON e.id = l.journal_entry_id JOIN gl_accounts g ON g.id = l.gl_account_id " +
                "WHERE e.status IN ('APPROVED','REVERSED') AND g.code IN (" + in + ")", codes.toArray());
        BigDecimal d = (BigDecimal) r.get("d"), c = (BigDecimal) r.get("c");
        return debitNormal ? d.subtract(c) : c.subtract(d);
    }

    /**
     * Compares the ledger with the system's own records: member savings, member shares and the loan book.
     * Any difference is a movement that is in one place but not the other.
     */
    public Map<String, Object> reconcile() {
        String depCode = ruleCode("DEPOSIT_SAVINGS", false), shCode = ruleCode("DEPOSIT_SHARES", false);
        List<String> loanCodes = new ArrayList<>();
        String defLoan = ruleCode("LOAN_DEFAULT_ACCOUNT", true);
        if (defLoan != null) loanCodes.add(defLoan);
        for (String c : jdbc.queryForList("SELECT DISTINCT gl_code FROM gl_loan_product_accounts", String.class)) if (!loanCodes.contains(c)) loanCodes.add(c);

        BigDecimal glDep = glBalance(depCode == null ? List.of() : List.of(depCode), false);
        BigDecimal glSh = glBalance(shCode == null ? List.of() : List.of(shCode), false);
        BigDecimal glLoan = glBalance(loanCodes, true);
        BigDecimal sysDep = jdbc.queryForObject("SELECT COALESCE(SUM(balance),0) FROM accounts WHERE account_type <> 'SHARES'", BigDecimal.class);
        BigDecimal sysSh = jdbc.queryForObject("SELECT COALESCE(SUM(balance),0) FROM accounts WHERE account_type = 'SHARES'", BigDecimal.class);
        BigDecimal sysLoan = jdbc.queryForObject("SELECT COALESCE(SUM(outstanding_balance - COALESCE(interest_remaining,0)),0) FROM loans WHERE status IN ('DISBURSED','ACTIVE')", BigDecimal.class);

        List<String> suspense = jdbc.queryForList("SELECT code FROM gl_accounts WHERE code = '2900'", String.class);
        BigDecimal susp = suspense.isEmpty() ? BigDecimal.ZERO : glBalance(List.of("2900"), false);

        List<Map<String, Object>> checks = new ArrayList<>();
        checks.add(check("Member savings and funds", "Ledger account " + depCode + " vs total of member savings and fund balances", glDep, sysDep));
        checks.add(check("Share capital", "Ledger account " + shCode + " vs total of member share balances", glSh, sysSh));
        checks.add(check("Loan book", "Ledger loan accounts " + loanCodes + " vs principal still owed in the system (outstanding less interest remaining)", glLoan, sysLoan));
        // ...and each loan type on its own: Normal loan, Emergency loan 1, Emergency loan 2
        List<Map<String, Object>> book = loanBookByAccount();
        if (book.size() > 1) {
            for (Map<String, Object> b : book) {
                checks.add(check("Loan book - " + b.get("name") + " (" + b.get("code") + ")",
                        "Ledger account " + b.get("code") + " vs principal owed on the loans mapped to it",
                        (BigDecimal) b.get("ledger"), (BigDecimal) b.get("system")));
            }
        }

        // Money received on loans beyond what was owed: what the ledger says the sacco owes members vs the held overpayments
        try {
            BigDecimal glOver = glBalance(List.of("2107"), false);
            BigDecimal sysOver = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM loan_overpayments WHERE status = 'HELD'", BigDecimal.class);
            checks.add(check("Loan overpayments held", "Ledger account 2107 vs overpayments still held for members (refund them or move them to savings)", glOver, sysOver));
        } catch (RuntimeException e) {
            log.warn("Overpayment reconciliation skipped: {}", e.toString());
        }

        // per member
        List<Map<String, Object>> members = new ArrayList<>();
        if (depCode != null && shCode != null) {
            members = jdbc.queryForList(
                    "SELECT m.member_number, m.full_name, " +
                            "COALESCE((SELECT SUM(a.balance) FROM accounts a WHERE a.member_id = m.id AND a.account_type <> 'SHARES'),0) AS system_savings, " +
                            "COALESCE((SELECT SUM(l.credit - l.debit) FROM journal_lines l JOIN journal_entries e ON e.id = l.journal_entry_id JOIN gl_accounts g ON g.id = l.gl_account_id " +
                            "          WHERE l.member_id = m.id AND g.code = ? AND e.status IN ('APPROVED','REVERSED')),0) AS ledger_savings, " +
                            "COALESCE((SELECT SUM(a.balance) FROM accounts a WHERE a.member_id = m.id AND a.account_type = 'SHARES'),0) AS system_shares, " +
                            "COALESCE((SELECT SUM(l.credit - l.debit) FROM journal_lines l JOIN journal_entries e ON e.id = l.journal_entry_id JOIN gl_accounts g ON g.id = l.gl_account_id " +
                            "          WHERE l.member_id = m.id AND g.code = ? AND e.status IN ('APPROVED','REVERSED')),0) AS ledger_shares " +
                            "FROM members m ORDER BY m.member_number", depCode, shCode);
            members.removeIf(r -> ((BigDecimal) r.get("system_savings")).compareTo((BigDecimal) r.get("ledger_savings")) == 0
                    && ((BigDecimal) r.get("system_shares")).compareTo((BigDecimal) r.get("ledger_shares")) == 0);
            for (Map<String, Object> r : members) {
                r.put("savings_difference", ((BigDecimal) r.get("ledger_savings")).subtract((BigDecimal) r.get("system_savings")));
                r.put("shares_difference", ((BigDecimal) r.get("ledger_shares")).subtract((BigDecimal) r.get("system_shares")));
            }
            if (members.size() > 500) members = new ArrayList<>(members.subList(0, 500));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checks", checks);
        out.put("members", members);
        out.put("suspenseBalance", susp);
        out.put("suspenseExists", !suspense.isEmpty());
        out.put("unposted", countUnposted().get("unposted"));
        boolean ok = checks.stream().allMatch(c -> Boolean.TRUE.equals(c.get("matches"))) && susp.signum() == 0 && ((Number) out.get("unposted")).intValue() == 0;
        out.put("allClear", ok);
        return out;
    }

    /**
     * The loan book per ledger account: what the ledger holds on each loan account against the principal the system
     * says is owed on the loans whose product maps to that account (unmapped products use the default loan account).
     */
    public List<Map<String, Object>> loanBookByAccount() {
        String def = ruleCode("LOAN_DEFAULT_ACCOUNT", true);
        Map<String, BigDecimal> system = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT COALESCE(x.gl_code, ?) AS code, COALESCE(SUM(l.outstanding_balance - COALESCE(l.interest_remaining,0)),0) AS owed " +
                        "FROM loans l LEFT JOIN gl_loan_product_accounts x ON x.loan_product_id = l.loan_product_id " +
                        "WHERE l.status IN ('DISBURSED','ACTIVE') GROUP BY COALESCE(x.gl_code, ?)", def, def)) {
            if (r.get("code") != null) system.put((String) r.get("code"), (BigDecimal) r.get("owed"));
        }
        List<String> codes = new ArrayList<>();
        if (def != null) codes.add(def);
        for (String c : jdbc.queryForList("SELECT DISTINCT gl_code FROM gl_loan_product_accounts ORDER BY gl_code", String.class)) if (!codes.contains(c)) codes.add(c);
        for (String c : system.keySet()) if (!codes.contains(c)) codes.add(c);
        Collections.sort(codes);

        List<Map<String, Object>> out = new ArrayList<>();
        for (String code : codes) {
            List<String> nm = jdbc.queryForList("SELECT name FROM gl_accounts WHERE code = ?", String.class, code);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", code);
            row.put("name", nm.isEmpty() ? code : nm.get(0));
            row.put("ledger", glBalance(List.of(code), true));
            row.put("system", system.getOrDefault(code, BigDecimal.ZERO));
            out.add(row);
        }
        return out;
    }

    /**
     * Moves loan balances to the right ledger account. Loans posted before each product had its own account all sit
     * on the default loan account; this posts balanced entries (Dr the account that should hold more, Cr the one that
     * holds too much) until every loan account equals what the system owes on its loans.
     * Refused when the totals differ: then it is a real difference, not just the wrong account.
     */
    @Transactional
    public Map<String, Object> reallocateLoans(long by) {
        List<Map<String, Object>> book = loanBookByAccount();
        BigDecimal totalLedger = BigDecimal.ZERO, totalSystem = BigDecimal.ZERO;
        for (Map<String, Object> b : book) { totalLedger = totalLedger.add((BigDecimal) b.get("ledger")); totalSystem = totalSystem.add((BigDecimal) b.get("system")); }
        if (totalLedger.compareTo(totalSystem) != 0) {
            throw new JournalService.JournalException("The loan accounts together hold KES " + totalLedger.toPlainString() + " but the system says KES "
                    + totalSystem.toPlainString() + " is owed. That is a real difference, not only the wrong account - clear it first (see Reconcile).");
        }
        // positive = the ledger holds too much on this account; negative = too little
        List<Object[]> give = new ArrayList<>(), take = new ArrayList<>();
        for (Map<String, Object> b : book) {
            BigDecimal diff = ((BigDecimal) b.get("ledger")).subtract((BigDecimal) b.get("system"));
            if (diff.signum() > 0) give.add(new Object[]{b.get("code"), diff});
            else if (diff.signum() < 0) take.add(new Object[]{b.get("code"), diff.negate()});
        }
        List<Map<String, Object>> moves = new ArrayList<>();
        int gi = 0, ti = 0;
        String stamp = String.valueOf(System.currentTimeMillis());
        while (gi < give.size() && ti < take.size()) {
            BigDecimal g = (BigDecimal) give.get(gi)[1], t = (BigDecimal) take.get(ti)[1];
            BigDecimal amt = g.min(t);
            String from = (String) give.get(gi)[0], to = (String) take.get(ti)[0];

            Prep p = new Prep();
            p.ruleKey = "LOAN_REALLOCATION";
            p.debitCode = to; p.creditCode = from;
            p.debitId = accountId(to); p.creditId = accountId(from);
            if (p.debitId == null || p.creditId == null) throw new JournalService.JournalException("Ledger account " + (p.debitId == null ? to : from) + " does not exist or is inactive.");
            String problem = insertAuto(p, "LOAN_REALLOCATION", stamp + "-" + moves.size(), null, amt, LocalDate.now(),
                    "Loan balances moved to their own accounts: " + from + " to " + to, by, "Loan reallocation");
            if (problem != null) throw new JournalService.JournalException(problem);

            Map<String, Object> mv = new LinkedHashMap<>();
            mv.put("from", from); mv.put("to", to); mv.put("amount", amt);
            moves.add(mv);
            give.get(gi)[1] = g.subtract(amt); take.get(ti)[1] = t.subtract(amt);
            if (((BigDecimal) give.get(gi)[1]).signum() == 0) gi++;
            if (((BigDecimal) take.get(ti)[1]).signum() == 0) ti++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("moves", moves);
        out.put("moved", moves.size());
        return out;
    }

    private Map<String, Object> check(String name, String detail, BigDecimal ledger, BigDecimal system) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("detail", detail);
        m.put("ledger", ledger);
        m.put("system", system);
        m.put("difference", ledger.subtract(system));
        m.put("matches", ledger.compareTo(system) == 0);
        return m;
    }

    // ------------------------------------------------------------------ rules admin

    public List<Map<String, Object>> rules() {
        return jdbc.queryForList("SELECT r.rule_key, r.label, r.debit_code, r.credit_code, r.enabled, " +
                "(SELECT name FROM gl_accounts WHERE code = r.debit_code) AS debit_name, " +
                "(SELECT name FROM gl_accounts WHERE code = r.credit_code) AS credit_name FROM gl_posting_rules r ORDER BY r.sort_order");
    }

    @Transactional
    public void updateRule(String key, String debitCode, String creditCode, boolean enabled) {
        if (debitCode == null || creditCode == null || debitCode.isBlank() || creditCode.isBlank())
            throw new JournalService.JournalException("Choose both a debit and a credit account.");
        boolean loanKey = "LOAN_DEFAULT_ACCOUNT".equals(key);
        for (String code : new String[]{debitCode, creditCode}) {
            if ("{LOAN}".equals(code) && !loanKey) continue;
            if (accountId(code) == null) throw new JournalService.JournalException("GL account " + code + " does not exist or is inactive.");
        }
        if (!loanKey && debitCode.equals(creditCode)) throw new JournalService.JournalException("Debit and credit accounts must be different.");
        int n = jdbc.update("UPDATE gl_posting_rules SET debit_code = ?, credit_code = ?, enabled = ? WHERE rule_key = ?",
                debitCode, loanKey ? debitCode : creditCode, enabled ? 1 : 0, key);
        if (n == 0) throw new JournalService.JournalException("Unknown rule.");
    }

    public List<Map<String, Object>> loanProductAccounts() {
        return jdbc.queryForList("SELECT p.id AS loan_product_id, p.name AS product_name, x.gl_code, " +
                "(SELECT name FROM gl_accounts WHERE code = x.gl_code) AS gl_name " +
                "FROM loan_products p LEFT JOIN gl_loan_product_accounts x ON x.loan_product_id = p.id ORDER BY p.name");
    }

    @Transactional
    public void setLoanProductAccount(long productId, String glCode) {
        if (glCode == null || glCode.isBlank()) { jdbc.update("DELETE FROM gl_loan_product_accounts WHERE loan_product_id = ?", productId); return; }
        if (accountId(glCode) == null) throw new JournalService.JournalException("GL account " + glCode + " does not exist or is inactive.");
        jdbc.update("INSERT INTO gl_loan_product_accounts (loan_product_id, gl_code) VALUES (?,?) ON DUPLICATE KEY UPDATE gl_code = VALUES(gl_code)", productId, glCode);
    }
}
