package com.minet.sacco.entity;

import com.minet.sacco.service.JournalPostingService;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the general ledger in step with the transactions table: every transaction that is recorded gets its
 * balanced journal entry in the same database transaction. A posting problem is logged and shown under
 * "Unposted" in the GL Journal; it never stops a member's deposit, withdrawal or repayment.
 */
public class TransactionJournalListener {
    private static final Logger log = LoggerFactory.getLogger(TransactionJournalListener.class);

    @PostPersist
    @PostUpdate
    public void onSave(Transaction t) {
        JournalPostingService svc = JournalPostingService.get();
        if (svc == null || t == null || t.getId() == null) return;
        try {
            String problem = svc.post(t.getId());
            if (problem != null && !problem.startsWith("Waiting")) {
                log.warn("Transaction {} not posted to the journal: {}", t.getId(), problem);
            }
        } catch (Exception e) {
            log.error("Journal posting failed for transaction {}: {}", t.getId(), e.toString());
        }
    }

    @PostRemove
    public void onRemove(Transaction t) {
        JournalPostingService svc = JournalPostingService.get();
        if (svc == null || t == null || t.getId() == null) return;
        try {
            svc.reverseForDeletedTransaction(t.getId());
        } catch (Exception e) {
            log.error("Journal reversal failed for deleted transaction {}: {}", t.getId(), e.toString());
        }
    }
}
