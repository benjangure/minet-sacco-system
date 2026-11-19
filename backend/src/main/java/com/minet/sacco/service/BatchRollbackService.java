package com.minet.sacco.service;

import com.minet.sacco.entity.*;
import com.minet.sacco.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Service to handle batch rollback operations for LOAN_MIGRATION and MONTHLY_CONTRIBUTIONS batches.
 * Supports reverting data imported via bulk batch uploads with full audit trail.
 */
@Service
public class BatchRollbackService {

    private static final Logger logger = LoggerFactory.getLogger(BatchRollbackService.class);
    
    private static final int ROLLBACK_DAYS_LIMIT = 30;
    private static final String BATCH_TYPE_LOAN_MIGRATION = "LOAN_MIGRATION";
    private static final String BATCH_STATUS_COMPLETED = "COMPLETED";
    private static final String BATCH_STATUS_PARTIALLY_COMPLETED = "PARTIALLY_COMPLETED";

    @Autowired
    private BulkBatchRepository bulkBatchRepository;

    @Autowired
    private LoanMigrationItemRepository loanMigrationItemRepository;

    @Autowired
    private GuarantorRepository guarantorRepository;

    @Autowired
    private LoanRepository loanRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private BulkTransactionItemRepository bulkTransactionItemRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private LoanRepaymentRepository loanRepaymentRepository;

    @Autowired
    private BatchDeletionAuditRepository batchDeletionAuditRepository;

    @Autowired
    private LoanMigrationSnapshotRepository loanMigrationSnapshotRepository;

    @Autowired
    private LoanOverpaymentService loanOverpaymentService;

    /**
     * Rollback a batch based on its type (LOAN_MIGRATION or MONTHLY_CONTRIBUTIONS).
     * Performs comprehensive safety checks before attempting rollback.
     * If rollback fails, writes audit record with FAILED status and error message.
     *
     * @param batchId ID of the batch to rollback
     * @param deletedBy User performing the rollback
     * @param reason Reason for rollback
     * @return Map containing rollback statistics (loansDeleted, guarantorsReleased, etc.)
     * @throws IllegalArgumentException if safety checks fail
     */
    @Transactional
    public Map<String, Object> rollbackBatch(Long batchId, User deletedBy, String reason) {
        int loansDeleted = 0;
        int guarantorsReleased = 0;
        int transactionsReversed = 0;
        int accountsAdjusted = 0;
        String errorMessage = null;

        try {
            // SAFETY CHECK 1: Batch must exist
            BulkBatch batch = bulkBatchRepository.findById(batchId)
                    .orElseThrow(() -> new IllegalArgumentException("Batch not found with ID: " + batchId));

            // SAFETY CHECK 2: Batch status must be COMPLETED or PARTIALLY_COMPLETED
            String batchStatus = batch.getStatus();
            if (!batchStatus.equals(BATCH_STATUS_COMPLETED) && !batchStatus.equals(BATCH_STATUS_PARTIALLY_COMPLETED)) {
                throw new IllegalArgumentException(
                        "Cannot rollback batch with status: " + batchStatus + 
                        ". Only COMPLETED or PARTIALLY_COMPLETED batches can be rolled back."
                );
            }

            // SAFETY CHECK 3: This service only handles LOAN_MIGRATION.
            // MONTHLY_CONTRIBUTIONS and MEMBER_REGISTRATION are reversed by BulkBatchReversalService.
            String batchType = batch.getBatchType();
            if (!batchType.equals(BATCH_TYPE_LOAN_MIGRATION)) {
                throw new IllegalArgumentException(
                        "Rollback not supported for this batch type: " + batchType
                );
            }

            // SAFETY CHECK 4: no fixed time limit. Instead the batch is checked loan by loan and refused
            // if anything has happened to the migrated loans since (see blockers()).
            if (reason == null || reason.trim().length() < 5) {
                throw new IllegalArgumentException("Please give a reason for the reversal (at least a few words).");
            }
            List<String> blockers = blockers(batchId);
            if (!blockers.isEmpty()) {
                throw new IllegalArgumentException("This migration cannot be reversed yet - nothing was changed. "
                        + String.join(" | ", blockers.subList(0, Math.min(blockers.size(), 8)))
                        + (blockers.size() > 8 ? " | ... and " + (blockers.size() - 8) + " more." : ""));
            }

            // Execute rollback logic based on batch type
            if (batchType.equals(BATCH_TYPE_LOAN_MIGRATION)) {
                Map<String, Integer> result = rollbackLoanMigration(batchId);
                loansDeleted = result.get("loansDeleted");
                guarantorsReleased = result.get("guarantorsReleased");
            }

            // Delete items using native query to avoid validation cascade
            // This prevents Hibernatevalidation from triggering on related Loan entities
            try {
                if (batchType.equals(BATCH_TYPE_LOAN_MIGRATION)) {
                    loanMigrationItemRepository.deleteByBatch_Id(batchId);
                }
            } catch (Exception e) {
                logger.warn("Standard batch deletion had validation issues, using fallback deletion: {}", e.getMessage());
                // Fallback: delete items one-by-one (slower but avoids cascade validation)
                if (batchType.equals(BATCH_TYPE_LOAN_MIGRATION)) {
                    List<LoanMigrationItem> items = loanMigrationItemRepository.findByBatch_Id(batchId);
                    for (LoanMigrationItem item : items) {
                        loanMigrationItemRepository.deleteById(item.getId());
                    }
                }
            }

            // Write successful audit record
            BatchDeletionAudit audit = new BatchDeletionAudit();
            audit.setBatchId(batchId);
            audit.setBatchNumber(batch.getBatchNumber());
            audit.setBatchType(batchType);
            audit.setDeletedByUserId(deletedBy.getId());
            audit.setDeletedByUsername(deletedBy.getUsername());
            audit.setReason(reason);
            audit.setLoansDeleted(loansDeleted);
            audit.setGuarantorsReleased(guarantorsReleased);
            audit.setTransactionsReversed(transactionsReversed);
            audit.setAccountsAdjusted(accountsAdjusted);
            audit.setRollbackStatus("COMPLETED");
            batchDeletionAuditRepository.save(audit);

            // Delete the batch
            bulkBatchRepository.deleteById(batchId);

            logger.info("Batch {} rolled back successfully. Loans deleted: {}, Guarantors released: {}, " +
                    "Transactions reversed: {}, Accounts adjusted: {}",
                    batchId, loansDeleted, guarantorsReleased, transactionsReversed, accountsAdjusted);

        } catch (Exception e) {
            errorMessage = e.getMessage();
            logger.error("Rollback failed for batch {}: {}", batchId, errorMessage, e);

            // Write failed audit record
            try {
                BulkBatch batch = bulkBatchRepository.findById(batchId).orElse(null);
                BatchDeletionAudit audit = new BatchDeletionAudit();
                if (batch != null) {
                    audit.setBatchId(batchId);
                    audit.setBatchNumber(batch.getBatchNumber());
                    audit.setBatchType(batch.getBatchType());
                }
                audit.setDeletedByUserId(deletedBy.getId());
                audit.setDeletedByUsername(deletedBy.getUsername());
                audit.setReason(reason);
                audit.setRollbackStatus("FAILED");
                audit.setErrorMessage(errorMessage);
                batchDeletionAuditRepository.save(audit);
            } catch (Exception auditEx) {
                logger.error("Failed to write audit record for failed rollback: {}", auditEx.getMessage(), auditEx);
            }

            throw e;
        }

        // Build and return result map
        Map<String, Object> result = new HashMap<>();
        BulkBatch batch = bulkBatchRepository.findById(batchId).orElse(null);
        if (batch != null) {
            result.put("batchNumber", batch.getBatchNumber());
            result.put("batchType", batch.getBatchType());
        }
        result.put("loansDeleted", loansDeleted);
        result.put("guarantorsReleased", guarantorsReleased);
        result.put("transactionsReversed", transactionsReversed);
        result.put("accountsAdjusted", accountsAdjusted);
        return result;
    }

    /**
     * What stops this migration from being reversed cleanly. Empty = safe to reverse.
     * CREATE loans must still be untouched (no repayment recorded since); UPDATE rows need their saved snapshot.
     */
    public List<String> blockers(Long batchId) {
        List<String> out = new ArrayList<>();
        for (LoanMigrationItem item : loanMigrationItemRepository.findByBatch_Id(batchId)) {
            String who = "Row " + item.getRowNumber() + " (" + item.getEmployeeId() + ")";
            // a negative balance that was imported as money held for the member: it must still be held
            if (item.getOverpaymentId() != null) {
                LoanOverpayment op = loanOverpaymentService.find(item.getOverpaymentId()).orElse(null);
                if (op == null) out.add(who + ": its overpayment record no longer exists.");
                else if (!LoanOverpayment.HELD.equals(op.getStatus()))
                    out.add(who + ": the KES " + op.getAmount().toPlainString() + " overpayment was already "
                            + op.getStatus().replace('_', ' ').toLowerCase() + ", so it cannot be undone automatically.");
                continue;
            }
            Loan loan = item.getLoan();
            if (loan == null) continue; // failed row: nothing was created
            if ("CREATE".equals(item.getMigrationMode())) {
                int repayments = loanRepaymentRepository.findByLoanIdOrderByPaymentDateDesc(loan.getId()).size();
                if (repayments > 0)
                    out.add(who + ": loan " + loan.getLoanNumber() + " already has " + repayments
                            + " repayment(s) recorded since the migration, which a reversal would erase.");
            } else if ("UPDATE".equals(item.getMigrationMode()) && item.getSnapshot() == null) {
                out.add(who + ": loan " + loan.getLoanNumber() + " was updated but its previous values were not saved, so it cannot be put back.");
            }
        }
        return out;
    }

    /** Preview for the screen: can it be reversed, why not, and how many loans it would remove. */
    public Map<String, Object> preview(Long batchId) {
        BulkBatch batch = bulkBatchRepository.findById(batchId)
                .orElseThrow(() -> new IllegalArgumentException("Batch not found with ID: " + batchId));
        List<String> blockers = new ArrayList<>();
        String st = batch.getStatus();
        if (!BATCH_STATUS_COMPLETED.equals(st) && !BATCH_STATUS_PARTIALLY_COMPLETED.equals(st)) {
            blockers.add("Only a processed migration (COMPLETED or PARTIALLY_COMPLETED) can be reversed. This one is " + st + ".");
        } else {
            blockers.addAll(blockers(batchId));
        }
        int creates = 0, updates = 0, overpayments = 0;
        for (LoanMigrationItem item : loanMigrationItemRepository.findByBatch_Id(batchId)) {
            if (item.getOverpaymentId() != null) { overpayments++; continue; }
            if (item.getLoan() == null) continue;
            if ("UPDATE".equals(item.getMigrationMode())) updates++; else creates++;
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("loansToRemove", creates);
        summary.put("loansToRestore", updates);
        if (overpayments > 0) summary.put("overpaymentsToRemove", overpayments);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchNumber", batch.getBatchNumber());
        out.put("batchType", batch.getBatchType());
        out.put("canReverse", blockers.isEmpty());
        out.put("blockers", blockers);
        out.put("summary", summary);
        return out;
    }

    /**
     * Rollback logic for LOAN_MIGRATION batches with MODE-AWARE handling.
     * 
     * CREATE mode (loan_number is blank):
     *   - Delete entire loan record
     *   - Release active guarantors and restore frozen savings
     *   - Delete all guarantor records
     *   - Delete loan repayments
     *   - Delete disbursement transactions
     * 
     * UPDATE mode (loan_number is populated):
     *   - DO NOT delete the loan
     *   - Restore loan fields from pre-update snapshot (outstanding_balance, term_months, etc.)
     *   - Handle guarantor changes based on what was snapshot
     *
     * @param batchId ID of the batch to rollback
     * @return Map with loansDeleted and guarantorsReleased counts
     */
    private Map<String, Integer> rollbackLoanMigration(Long batchId) {
        int loansDeleted = 0;
        int guarantorsReleased = 0;

        // Get all LoanMigrationItem records for this batch
        List<LoanMigrationItem> items = loanMigrationItemRepository.findByBatch_Id(batchId);

        for (LoanMigrationItem item : items) {
            // negative balances that were imported as money held for the member: take them back out
            if (item.getOverpaymentId() != null) {
                loanOverpaymentService.cancelHeld(item.getOverpaymentId(), "loan migration batch " + item.getBatch().getBatchNumber() + " was reversed");
                continue;
            }
            Loan loan = item.getLoan();
            if (loan != null) {
                String migrationMode = item.getMigrationMode();

                if ("CREATE".equals(migrationMode)) {
                    // ============ CREATE MODE: Delete entire loan ============
                    // The migration item itself points at the loan (foreign key), so let go of it first
                    item.setLoan(null);
                    loanMigrationItemRepository.saveAndFlush(item);
                    loansDeleted += rollbackCreateModeLoan(loan);
                } else if ("UPDATE".equals(migrationMode)) {
                    // ============ UPDATE MODE: Restore from snapshot ============
                    guarantorsReleased += rollbackUpdateModeLoan(loan, item);
                }
            }
        }

        Map<String, Integer> result = new HashMap<>();
        result.put("loansDeleted", loansDeleted);
        result.put("guarantorsReleased", guarantorsReleased);
        return result;
    }

    /**
     * Rollback CREATE mode: Delete entire loan and all related data.
     */
    private int rollbackCreateModeLoan(Loan loan) {
        Long loanId = loan.getId();
        Long memberId = loan.getMember().getId();

        // Release all active guarantors and restore frozen savings
        List<Guarantor> guarantors = guarantorRepository.findByLoanId(loanId);
        int guarantorsReleased = 0;

        for (Guarantor guarantor : guarantors) {
            if (guarantor.getStatus().name().equals("ACTIVE")) {
                // Find guarantor's savings account
                Account savingsAccount = accountRepository.findByMemberIdAndAccountType(
                        guarantor.getMember().getId(), Account.AccountType.SAVINGS
                ).orElse(null);

                if (savingsAccount != null && guarantor.getPledgeAmount() != null) {
                    // Subtract pledge amount from frozen savings (never go below zero)
                    BigDecimal newFrozenSavings = savingsAccount.getFrozenSavings()
                            .subtract(guarantor.getPledgeAmount());
                    if (newFrozenSavings.compareTo(BigDecimal.ZERO) < 0) {
                        newFrozenSavings = BigDecimal.ZERO;
                    }
                    savingsAccount.setFrozenSavings(newFrozenSavings);
                    accountRepository.save(savingsAccount);
                }
                guarantorsReleased++;
            }
        }

        // Delete all guarantors for this loan
        guarantorRepository.deleteByLoanId(loanId);

        // Delete any loan repayments associated with this loan
        List<LoanRepayment> repayments = loanRepaymentRepository.findByLoanIdOrderByPaymentDateDesc(loanId);
        for (LoanRepayment repayment : repayments) {
            loanRepaymentRepository.deleteById(repayment.getId());
        }

        // Delete LOAN_DISBURSEMENT transactions created for this member
        List<Transaction> disbursementTxns = transactionRepository.findByTransactionType(
            Transaction.TransactionType.LOAN_DISBURSEMENT
        );
        for (Transaction txn : disbursementTxns) {
            if (txn.getAccount() != null && txn.getAccount().getMember().getId().equals(memberId) &&
                txn.getDescription() != null && txn.getDescription().contains(loan.getLoanNumber())) {
                transactionRepository.deleteById(txn.getId());
            }
        }

        // Delete the loan
        loanRepository.deleteById(loanId);

        logger.info("CREATE mode loan {} rolled back (entire loan deleted)", loanId);
        return 1;
    }

    /**
     * Rollback UPDATE mode: Restore loan fields from pre-update snapshot.
     * The loan itself is NOT deleted, only reverted to pre-update state.
     */
    private int rollbackUpdateModeLoan(Loan loan, LoanMigrationItem item) {
        LoanMigrationSnapshot snapshot = item.getSnapshot();
        if (snapshot == null) {
            logger.warn("UPDATE mode loan {} has no snapshot, cannot restore", loan.getId());
            return 0; // No snapshot means nothing to restore
        }

        // Restore loan fields from snapshot
        loan.setOutstandingBalance(snapshot.getOutstandingBalance());
        loan.setTermMonths(snapshot.getTermMonths());
        loan.setInterestCollected(snapshot.getInterestCollected());
        loan.setDisbursementDate(snapshot.getDisbursementDate());

        loanRepository.save(loan);

        logger.info("UPDATE mode loan {} rolled back (restored to pre-update state)", loan.getId());
        return 0; // UPDATE mode rollback doesn't delete loans, just restores them
    }
}
