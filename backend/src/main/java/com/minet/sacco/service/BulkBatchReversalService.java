package com.minet.sacco.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minet.sacco.entity.*;
import com.minet.sacco.repository.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Reverses a whole MONTHLY_CONTRIBUTIONS or MEMBER_REGISTRATION upload, completely or not at all.
 *
 * What makes it exact:
 *  - Every row records, when it is processed, what it created or changed (reversal_snapshot).
 *  - Before anything is touched the whole batch is checked. If a single row can no longer be undone cleanly
 *    (money withdrawn since, a loan changed since, a member who now has other activity ...) NOTHING is reversed
 *    and every reason is reported.
 *  - The reversal runs in ONE database transaction, so an unexpected error also leaves everything as it was.
 *  - Removing a ledger transaction automatically posts a reversing journal entry, so the GL stays balanced.
 *  - The batch is kept, marked REVERSED with who/when/why, and the action is written to the audit trail.
 */
@Service
public class BulkBatchReversalService {

    private static final Logger logger = LoggerFactory.getLogger(BulkBatchReversalService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OPENING = "Migration Opening Balance";

    public static final String TYPE_CONTRIBUTIONS = "MONTHLY_CONTRIBUTIONS";
    public static final String TYPE_MEMBERS = "MEMBER_REGISTRATION";

    @Autowired private BulkBatchRepository bulkBatchRepository;
    @Autowired private BulkTransactionItemRepository bulkTransactionItemRepository;
    @Autowired private BulkMemberItemRepository bulkMemberItemRepository;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private LoanRepository loanRepository;
    @Autowired private LoanRepaymentRepository loanRepaymentRepository;
    @Autowired private GuarantorRepository guarantorRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private MemberCredentialRepository memberCredentialRepository;
    @Autowired private BatchDeletionAuditRepository batchDeletionAuditRepository;
    @Autowired private AuditService auditService;
    @Autowired private LoanOverpaymentService loanOverpaymentService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @PersistenceContext private EntityManager em;

    public static boolean supports(String batchType) {
        return TYPE_CONTRIBUTIONS.equals(batchType) || TYPE_MEMBERS.equals(batchType);
    }

    // ------------------------------------------------------------------ preview (changes nothing)

    @Transactional(readOnly = true)
    public Map<String, Object> preview(Long batchId) {
        BulkBatch batch = bulkBatchRepository.findById(batchId)
                .orElseThrow(() -> new IllegalArgumentException("Batch not found with ID: " + batchId));
        Analysis a = new Analysis();
        String statusProblem = statusProblem(batch);
        if (statusProblem != null) a.blockers.add(statusProblem);
        else analyse(batch, a);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchNumber", batch.getBatchNumber());
        out.put("batchType", batch.getBatchType());
        out.put("canReverse", a.blockers.isEmpty());
        out.put("blockers", a.blockers);
        out.put("summary", a.summary);
        return out;
    }

    // ------------------------------------------------------------------ reverse

    /**
     * One database transaction: if anything fails, everything is rolled back and the failure is
     * recorded in its own separate transaction so the attempt is still visible in the audit trail.
     */
    @Transactional
    public Map<String, Object> reverse(Long batchId, User by, String reason) {
        try {
            return doReverse(batchId, by, reason);
        } catch (RuntimeException e) {
            logger.error("Reversal of batch {} failed: {}", batchId, e.getMessage());
            writeFailedAudit(batchId, by, reason, e.getMessage());
            throw e;
        }
    }

    private Map<String, Object> doReverse(Long batchId, User by, String reason) {
        if (reason == null || reason.trim().length() < 5) {
            throw new IllegalArgumentException("Please give a reason for the reversal (at least a few words).");
        }
        // Lock the batch row so two people cannot reverse it at the same moment.
        BulkBatch batch = em.find(BulkBatch.class, batchId, LockModeType.PESSIMISTIC_WRITE);
        if (batch == null) throw new IllegalArgumentException("Batch not found with ID: " + batchId);
        String statusProblem = statusProblem(batch);
        if (statusProblem != null) throw new IllegalArgumentException(statusProblem);

        Analysis check = new Analysis();
        analyse(batch, check);
        if (!check.blockers.isEmpty()) {
            throw new IllegalArgumentException("This upload cannot be reversed yet - nothing was changed. "
                    + String.join(" | ", check.blockers.subList(0, Math.min(check.blockers.size(), 8)))
                    + (check.blockers.size() > 8 ? " | ... and " + (check.blockers.size() - 8) + " more." : ""));
        }

        Counters c = new Counters();
        try {
            if (TYPE_CONTRIBUTIONS.equals(batch.getBatchType())) reverseContributions(batch, c);
            else reverseMembers(batch, c);
            em.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new IllegalArgumentException("This upload cannot be reversed: something it created is now used by "
                    + "other records in the system. Nothing was changed. (" + shortCause(e) + ")");
        }

        batch.setStatus("REVERSED");
        batch.setReversedAt(LocalDateTime.now());
        batch.setReversedBy(by.getUsername());
        batch.setReversalReason(reason.trim().length() > 500 ? reason.trim().substring(0, 500) : reason.trim());
        bulkBatchRepository.save(batch);

        BatchDeletionAudit audit = new BatchDeletionAudit();
        audit.setBatchId(batchId);
        audit.setBatchNumber(batch.getBatchNumber());
        audit.setBatchType(batch.getBatchType());
        audit.setDeletedByUserId(by.getId());
        audit.setDeletedByUsername(by.getUsername());
        audit.setReason(batch.getReversalReason());
        audit.setTransactionsReversed(c.transactions);
        audit.setAccountsAdjusted(c.accounts);
        audit.setRollbackStatus("COMPLETED");
        batchDeletionAuditRepository.save(audit);

        auditService.logAction(by, "BULK_REVERSE", "BulkBatch", batchId,
                "Reversed bulk batch " + batch.getBatchNumber() + " (" + batch.getBatchType() + "). Reason: " + batch.getReversalReason()
                        + " | items=" + c.items + ", transactions=" + c.transactions + ", accounts=" + c.accounts
                        + ", membersRemoved=" + c.membersRemoved + ", membersRestored=" + c.membersRestored
                        + ", repayments=" + c.repayments,
                null, null);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchNumber", batch.getBatchNumber());
        out.put("batchType", batch.getBatchType());
        out.put("itemsReversed", c.items);
        out.put("transactionsReversed", c.transactions);
        out.put("accountsAdjusted", c.accounts);
        out.put("membersRemoved", c.membersRemoved);
        out.put("membersRestored", c.membersRestored);
        out.put("repaymentsReversed", c.repayments);
        out.put("loansDeleted", 0);
        out.put("guarantorsReleased", 0);
        return out;
    }

    private void writeFailedAudit(Long batchId, User by, String reason, String message) {
        try {
            TransactionTemplate t = new TransactionTemplate(transactionManager);
            t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            t.execute(s -> {
                BatchDeletionAudit audit = new BatchDeletionAudit();
                bulkBatchRepository.findById(batchId).ifPresent(b -> {
                    audit.setBatchNumber(b.getBatchNumber());
                    audit.setBatchType(b.getBatchType());
                });
                audit.setBatchId(batchId);
                audit.setDeletedByUserId(by.getId());
                audit.setDeletedByUsername(by.getUsername());
                audit.setReason(reason != null && reason.length() > 500 ? reason.substring(0, 500) : reason);
                audit.setRollbackStatus("FAILED");
                audit.setErrorMessage(message != null && message.length() > 1000 ? message.substring(0, 1000) : message);
                batchDeletionAuditRepository.save(audit);
                return null;
            });
        } catch (Exception e) {
            logger.error("Could not record the failed reversal: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ checks

    private static class Analysis {
        final List<String> blockers = new ArrayList<>();
        final Map<String, Object> summary = new LinkedHashMap<>();
    }

    private static class Counters {
        int items, transactions, accounts, membersRemoved, membersRestored, repayments;
    }

    private String statusProblem(BulkBatch batch) {
        if ("REVERSED".equals(batch.getStatus())) return "This upload has already been reversed.";
        if (!"COMPLETED".equals(batch.getStatus()) && !"PARTIALLY_COMPLETED".equals(batch.getStatus())) {
            return "Only a processed upload (COMPLETED or PARTIALLY_COMPLETED) can be reversed. This one is " + batch.getStatus() + ".";
        }
        return null;
    }

    private void analyse(BulkBatch batch, Analysis a) {
        if (TYPE_CONTRIBUTIONS.equals(batch.getBatchType())) analyseContributions(batch, a);
        else analyseMembers(batch, a);
    }

    private List<Transaction> transactionsOf(BulkTransactionItem i) {
        List<Transaction> list = new ArrayList<>();
        for (Transaction t : new Transaction[]{i.getSavingsTransaction(), i.getSharesTransaction(),
                i.getBenevolentFundTransaction(), i.getDevelopmentFundTransaction(), i.getSchoolFeesTransaction(),
                i.getHolidayFundTransaction(), i.getEmergencyFundTransaction()}) {
            if (t != null) list.add(t);
        }
        return list;
    }

    /** How the row changed the balance: a deposit adds, a deduction (stored as a withdrawal) subtracts. */
    private static BigDecimal effect(Transaction t) {
        return t.getTransactionType() == Transaction.TransactionType.WITHDRAWAL ? t.getAmount().negate() : t.getAmount();
    }

    private String label(BulkTransactionItem i) {
        return "Row " + i.getRowNumber() + " (member " + i.getMemberNumber() + ")";
    }

    private void analyseContributions(BulkBatch batch, Analysis a) {
        List<BulkTransactionItem> items = new ArrayList<>(bulkTransactionItemRepository.findByBatch_IdAndStatus(batch.getId(), "SUCCESS"));
        items.sort(Comparator.comparing(BulkTransactionItem::getId).reversed());

        Map<Long, BigDecimal> removeByAccount = new LinkedHashMap<>();
        Map<Long, Map<String, Object>> loanNow = new HashMap<>();
        int txCount = 0, repayments = 0;
        BigDecimal total = BigDecimal.ZERO;

        for (BulkTransactionItem item : items) {
            for (Transaction t : transactionsOf(item)) {
                if (t.getAccount() == null) continue;
                removeByAccount.merge(t.getAccount().getId(), effect(t), BigDecimal::add);
                total = total.add(t.getAmount());
                txCount++;
            }
            // An overpayment this row created must still be held; once it was refunded or moved to savings it
            // cannot be undone automatically (money has already left or been re-assigned).
            Map<String, Object> opSnap = readJson(item.getReversalSnapshot());
            if (opSnap != null && opSnap.get("overpaymentId") != null) {
                long opId = ((Number) opSnap.get("overpaymentId")).longValue();
                LoanOverpayment op = loanOverpaymentService.find(opId).orElse(null);
                if (op == null) {
                    a.blockers.add(label(item) + ": its overpayment record no longer exists.");
                } else if (!LoanOverpayment.HELD.equals(op.getStatus())) {
                    a.blockers.add(label(item) + ": the KES " + op.getAmount().toPlainString() + " overpayment from this row has already been "
                            + op.getStatus().replace('_', ' ').toLowerCase() + ". Reverse that settlement first.");
                }
            }
            if (item.getLoanRepayment() != null) {
                repayments++;
                total = total.add(item.getLoanRepayment().getAmount() != null ? item.getLoanRepayment().getAmount() : BigDecimal.ZERO);
                Map<String, Object> snap = readJson(item.getReversalSnapshot());
                if (snap == null || snap.get("loanId") == null) {
                    a.blockers.add(label(item) + ": its loan repayment was made before reversal tracking existed, so it cannot be undone safely.");
                    continue;
                }
                long loanId = ((Number) snap.get("loanId")).longValue();
                Loan loan = loanRepository.findById(loanId).orElse(null);
                if (loan == null) {
                    a.blockers.add(label(item) + ": the loan " + loanId + " no longer exists.");
                    continue;
                }
                Map<String, Object> now = loanNow.computeIfAbsent(loanId, id -> stateOf(loan));
                @SuppressWarnings("unchecked") Map<String, Object> after = (Map<String, Object>) snap.get("loanAfter");
                @SuppressWarnings("unchecked") Map<String, Object> before = (Map<String, Object>) snap.get("loanBefore");
                if (!sameState(now, after)) {
                    a.blockers.add(label(item) + ": loan " + loan.getLoanNumber() + " has changed since this upload (balance is now KES "
                            + now.get("outstandingBalance") + ", status " + now.get("status") + "). Undo the later payment or change first.");
                } else {
                    loanNow.put(loanId, before);
                }
            }
        }

        for (Map.Entry<Long, BigDecimal> e : removeByAccount.entrySet()) {
            Account acc = accountRepository.findById(e.getKey()).orElse(null);
            if (acc == null) continue;
            BigDecimal bal = acc.getBalance() != null ? acc.getBalance() : BigDecimal.ZERO;
            // A negative net effect (a deduction from savings) is simply given back, so it can never be blocked.
            if (e.getValue().signum() > 0 && bal.subtract(e.getValue()).compareTo(BigDecimal.ZERO) < 0) {
                String who = acc.getMember() != null ? acc.getMember().getMemberNumber() : "?";
                a.blockers.add("Member " + who + " " + acc.getAccountType() + ": balance KES " + bal.toPlainString()
                        + " is lower than the KES " + e.getValue().toPlainString() + " this upload added (money was taken out since).");
            }
        }

        a.summary.put("rows", items.size());
        a.summary.put("ledgerTransactions", txCount);
        a.summary.put("loanRepayments", repayments);
        a.summary.put("totalAmount", total.toPlainString());
    }

    private void analyseMembers(BulkBatch batch, Analysis a) {
        int created = 0, updated = 0;
        for (BulkMemberItem item : bulkMemberItemRepository.findByBatch_Id(batch.getId())) {
            if (!"SUCCESS".equals(item.getStatus())) continue;
            String who = "Row " + item.getRowNumber() + " (" + item.getEmployeeId() + ")";
            Map<String, Object> snap = readJson(item.getReversalSnapshot());
            Member m = item.getMember();
            if (snap == null || snap.get("created") == null) {
                a.blockers.add(who + ": added before reversal tracking existed, so it cannot be undone safely.");
                continue;
            }
            if (m == null) {
                a.blockers.add(who + ": the member record no longer exists.");
                continue;
            }
            if (Boolean.TRUE.equals(snap.get("created"))) {
                created++;
                if (!loanRepository.findByMemberId(m.getId()).isEmpty())
                    a.blockers.add(who + ": member " + m.getMemberNumber() + " now has a loan.");
                if (!guarantorRepository.findByMemberId(m.getId()).isEmpty())
                    a.blockers.add(who + ": member " + m.getMemberNumber() + " is now a guarantor / has guarantors.");
                Integer other = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE a.member_id = ? " +
                                "AND (t.description IS NULL OR t.description NOT LIKE ?)", Integer.class, m.getId(), OPENING + "%");
                if (other != null && other > 0)
                    a.blockers.add(who + ": member " + m.getMemberNumber() + " has " + other + " other transaction(s) since the upload.");
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT a.account_type, a.balance, COALESCE(a.frozen_savings,0) AS frozen, COALESCE(SUM(CASE WHEN t.transaction_type = 'WITHDRAWAL' THEN -t.amount ELSE t.amount END),0) AS txsum " +
                                "FROM accounts a LEFT JOIN transactions t ON t.account_id = a.id WHERE a.member_id = ? GROUP BY a.id, a.account_type, a.balance, a.frozen_savings", m.getId());
                for (Map<String, Object> r : rows) {
                    BigDecimal bal = toBd(r.get("balance")), sum = toBd(r.get("txsum")), frozen = toBd(r.get("frozen"));
                    if (bal.compareTo(sum) != 0)
                        a.blockers.add(who + ": " + r.get("account_type") + " balance of member " + m.getMemberNumber()
                                + " (KES " + bal.toPlainString() + ") is no longer the opening balance (KES " + sum.toPlainString() + ").");
                    if (frozen.compareTo(BigDecimal.ZERO) != 0)
                        a.blockers.add(who + ": member " + m.getMemberNumber() + " has frozen savings.");
                }
            } else {
                updated++;
                for (String kind : new String[]{"savings", "shares"}) {
                    @SuppressWarnings("unchecked") Map<String, Object> ap = (Map<String, Object>) snap.get(kind);
                    if (ap == null) continue;
                    Account acc = accountRepository.findById(((Number) ap.get("accountId")).longValue()).orElse(null);
                    BigDecimal applied = new BigDecimal(String.valueOf(ap.get("amount")));
                    if (acc == null || acc.getBalance() == null || acc.getBalance().compareTo(applied) != 0)
                        a.blockers.add(who + ": " + kind + " of member " + m.getMemberNumber()
                                + " is no longer the opening balance this upload set, so it cannot be undone.");
                    if (!transactionRepository.existsById(((Number) ap.get("transactionId")).longValue()))
                        a.blockers.add(who + ": the opening-balance ledger entry for " + kind + " no longer exists.");
                }
            }
        }
        a.summary.put("membersCreated", created);
        a.summary.put("existingMembersUpdated", updated);
    }

    // ------------------------------------------------------------------ doing it: contributions

    private void reverseContributions(BulkBatch batch, Counters c) {
        List<BulkTransactionItem> items = new ArrayList<>(bulkTransactionItemRepository.findByBatch_IdAndStatus(batch.getId(), "SUCCESS"));
        items.sort(Comparator.comparing(BulkTransactionItem::getId).reversed()); // newest first: exact order of undoing

        for (BulkTransactionItem item : items) {
            List<Transaction> txs = transactionsOf(item);
            for (Transaction t : txs) {
                Account acc = t.getAccount();
                acc.setBalance(acc.getBalance().subtract(effect(t)));
                accountRepository.save(acc);
                c.accounts++;
            }

            List<Long> repaymentTxIds = new ArrayList<>();
            LoanRepayment repayment = item.getLoanRepayment();
            if (repayment != null) {
                Map<String, Object> snap = readJson(item.getReversalSnapshot());
                restoreLoan(snap);
                Object ids = snap.get("transactionIds");
                if (ids instanceof List<?>) for (Object o : (List<?>) ids) repaymentTxIds.add(((Number) o).longValue());
            }

            // money held for the member because the deduction was more than the loan owed: take it back out
            Map<String, Object> opSnap = readJson(item.getReversalSnapshot());
            if (opSnap != null && opSnap.get("overpaymentId") != null) {
                loanOverpaymentService.cancelHeld(((Number) opSnap.get("overpaymentId")).longValue(),
                        "bulk upload " + batch.getBatchNumber() + " was reversed");
            }

            // the bulk-month counter was raised once for this row
            if (item.getMemberNumber() != null) {
                memberRepository.findByMemberNumber(item.getMemberNumber()).ifPresent(m -> {
                    int cur = m.getConsecutiveMonthsCounter() != null ? m.getConsecutiveMonthsCounter() : 0;
                    m.setConsecutiveMonthsCounter(Math.max(0, cur - 1));
                    memberRepository.save(m);
                });
            }

            item.setSavingsTransaction(null);
            item.setSharesTransaction(null);
            item.setBenevolentFundTransaction(null);
            item.setDevelopmentFundTransaction(null);
            item.setSchoolFeesTransaction(null);
            item.setHolidayFundTransaction(null);
            item.setEmergencyFundTransaction(null);
            item.setLoanRepayment(null);
            item.setStatus("REVERSED");
            bulkTransactionItemRepository.saveAndFlush(item);

            for (Transaction t : txs) {
                transactionRepository.deleteById(t.getId()); // also posts the reversing journal entry
                c.transactions++;
            }
            for (Long id : repaymentTxIds) {
                if (transactionRepository.existsById(id)) {
                    transactionRepository.deleteById(id);
                    c.transactions++;
                }
            }
            if (repayment != null) {
                loanRepaymentRepository.deleteById(repayment.getId());
                c.repayments++;
            }
            em.flush();
            c.items++;
        }
    }

    @SuppressWarnings("unchecked")
    private void restoreLoan(Map<String, Object> snap) {
        long loanId = ((Number) snap.get("loanId")).longValue();
        Loan loan = loanRepository.findById(loanId).orElseThrow(() -> new IllegalArgumentException("Loan " + loanId + " no longer exists."));
        Map<String, Object> before = (Map<String, Object>) snap.get("loanBefore");
        loan.setOutstandingBalance(new BigDecimal(String.valueOf(before.get("outstandingBalance"))));
        if (before.get("interestCollected") != null) loan.setInterestCollected(new BigDecimal(String.valueOf(before.get("interestCollected"))));
        if (before.get("status") != null) loan.setStatus(Loan.Status.valueOf(String.valueOf(before.get("status"))));
        loanRepository.save(loan);

        Map<String, Object> g = (Map<String, Object>) snap.get("guaranteesBefore");
        if (g != null) {
            List<Map<String, Object>> guarantors = (List<Map<String, Object>>) g.get("guarantors");
            if (guarantors != null) for (Map<String, Object> gs : guarantors) {
                guarantorRepository.findById(((Number) gs.get("id")).longValue()).ifPresent(gu -> {
                    if (gs.get("pledgeAmount") != null) gu.setPledgeAmount(new BigDecimal(String.valueOf(gs.get("pledgeAmount"))));
                    if (gs.get("status") != null) gu.setStatus(Guarantor.Status.valueOf(String.valueOf(gs.get("status"))));
                    guarantorRepository.save(gu);
                });
            }
            List<Map<String, Object>> accounts = (List<Map<String, Object>>) g.get("accounts");
            if (accounts != null) for (Map<String, Object> as : accounts) {
                accountRepository.findById(((Number) as.get("id")).longValue()).ifPresent(acc -> {
                    if (as.get("frozenSavings") != null) acc.setFrozenSavings(new BigDecimal(String.valueOf(as.get("frozenSavings"))));
                    accountRepository.save(acc);
                });
            }
        }
    }

    // ------------------------------------------------------------------ doing it: members

    @SuppressWarnings("unchecked")
    private void reverseMembers(BulkBatch batch, Counters c) {
        List<BulkMemberItem> items = new ArrayList<>(bulkMemberItemRepository.findByBatch_Id(batch.getId()));
        items.sort(Comparator.comparing(BulkMemberItem::getId).reversed());

        for (BulkMemberItem item : items) {
            if (!"SUCCESS".equals(item.getStatus())) continue;
            Map<String, Object> snap = readJson(item.getReversalSnapshot());
            Member m = item.getMember();
            Long memberId = m.getId();

            if (Boolean.TRUE.equals(snap.get("created"))) {
                // 1. the login made for this member (or the link to an existing one)
                memberCredentialRepository.findByMemberId(memberId).ifPresent(memberCredentialRepository::delete);
                if (snap.get("createdUserId") != null) {
                    userRepository.findById(((Number) snap.get("createdUserId")).longValue()).ifPresent(u -> {
                        if (u.getRole() == User.Role.MEMBER && memberId.equals(u.getMemberId())) userRepository.delete(u);
                    });
                } else if (snap.get("linkedUserId") != null) {
                    userRepository.findById(((Number) snap.get("linkedUserId")).longValue()).ifPresent(u -> {
                        u.setMemberId(null);
                        userRepository.save(u);
                    });
                }
                em.flush();

                // 2. detach the row from the member, then remove ledger entries, accounts and the member
                item.setMember(null);
                item.setStatus("REVERSED");
                bulkMemberItemRepository.saveAndFlush(item);

                List<Long> txIds = jdbc.queryForList("SELECT t.id FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE a.member_id = ?", Long.class, memberId);
                for (Long id : txIds) { transactionRepository.deleteById(id); c.transactions++; }
                em.flush();
                List<Long> accIds = jdbc.queryForList("SELECT id FROM accounts WHERE member_id = ?", Long.class, memberId);
                for (Long id : accIds) { accountRepository.deleteById(id); c.accounts++; }
                em.flush();
                memberRepository.deleteById(memberId);
                em.flush();
                c.membersRemoved++;
            } else {
                for (String kind : new String[]{"savings", "shares"}) {
                    Map<String, Object> ap = (Map<String, Object>) snap.get(kind);
                    if (ap == null) continue;
                    Account acc = accountRepository.findById(((Number) ap.get("accountId")).longValue()).orElse(null);
                    transactionRepository.deleteById(((Number) ap.get("transactionId")).longValue());
                    c.transactions++;
                    em.flush();
                    if (acc != null) {
                        if (Boolean.TRUE.equals(ap.get("accountCreated"))) accountRepository.delete(acc);
                        else { acc.setBalance(BigDecimal.ZERO); accountRepository.save(acc); }
                        c.accounts++;
                    }
                }
                Map<String, Object> prev = (Map<String, Object>) snap.get("previous");
                if (prev != null) restoreProfile(m, prev);
                memberRepository.save(m);
                item.setStatus("REVERSED");
                bulkMemberItemRepository.save(item);
                em.flush();
                c.membersRestored++;
            }
            c.items++;
        }
    }

    private void restoreProfile(Member m, Map<String, Object> p) {
        if (p.get("fullName") != null) m.setFullName((String) p.get("fullName"));
        if (p.get("firstName") != null) m.setFirstName((String) p.get("firstName"));
        m.setEmail((String) p.get("email"));
        m.setPhone((String) p.get("phone"));
        m.setNationalId((String) p.get("nationalId"));
        m.setDateOfBirth(p.get("dateOfBirth") != null ? LocalDate.parse((String) p.get("dateOfBirth")) : null);
        m.setDepartment((String) p.get("department"));
        m.setEmployer((String) p.get("employer"));
        m.setBankName((String) p.get("bankName"));
        m.setBankAccountNumber((String) p.get("bankAccountNumber"));
        m.setBankBranch((String) p.get("bankBranch"));
        m.setNextOfKinName((String) p.get("nextOfKinName"));
        m.setNextOfKinPhone((String) p.get("nextOfKinPhone"));
        m.setNextOfKinRelationship((String) p.get("nextOfKinRelationship"));
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return JSON.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> stateOf(Loan l) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("outstandingBalance", l.getOutstandingBalance() != null ? l.getOutstandingBalance().toPlainString() : null);
        s.put("interestCollected", l.getInterestCollected() != null ? l.getInterestCollected().toPlainString() : null);
        s.put("status", l.getStatus() != null ? l.getStatus().name() : null);
        return s;
    }

    private boolean sameState(Map<String, Object> a, Map<String, Object> b) {
        if (a == null || b == null) return false;
        if (!Objects.equals(a.get("status"), b.get("status"))) return false;
        return sameNumber(a.get("outstandingBalance"), b.get("outstandingBalance"))
                && sameNumber(a.get("interestCollected"), b.get("interestCollected"));
    }

    private boolean sameNumber(Object x, Object y) {
        if (x == null || y == null) return x == y;
        return new BigDecimal(String.valueOf(x)).compareTo(new BigDecimal(String.valueOf(y))) == 0;
    }

    private BigDecimal toBd(Object o) {
        return o == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(o));
    }

    private String shortCause(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        String m = t.getMessage() != null ? t.getMessage() : t.toString();
        return m.length() > 200 ? m.substring(0, 200) : m;
    }
}
