package com.minet.sacco.service;

import com.minet.sacco.dto.DepositRequest;
import com.minet.sacco.entity.Loan;
import com.minet.sacco.entity.LoanOverpayment;
import com.minet.sacco.entity.Member;
import com.minet.sacco.entity.Transaction;
import com.minet.sacco.entity.User;
import com.minet.sacco.repository.LoanOverpaymentRepository;
import com.minet.sacco.repository.LoanRepository;
import com.minet.sacco.repository.MemberRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Loan overpayments. Money that arrived on a loan beyond what was owed is NOT a negative loan: it is a debt of
 * the sacco to the member, held in ledger account 2107 until the treasurer settles it:
 *   - REFUND (the default): Dr 2107, Cr bank
 *   - MOVE TO SAVINGS (when the member asks): Dr 2107, Cr member deposits, and the member's savings goes up
 * Every step is one database transaction that changes the record and the ledger together, so they cannot drift.
 */
@Service
public class LoanOverpaymentService {

    @Autowired private LoanOverpaymentRepository repository;
    @Autowired private JournalPostingService journal;
    @Autowired private LoanRepository loanRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private AccountService accountService;
    @Autowired private AuditService auditService;
    @Autowired private JdbcTemplate jdbc;

    private static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Records money held for a member and posts it to the ledger.
     * @param alreadyOnLoanAccount true when the ledger already shows the excess on the loan account (a minus balance):
     *                             the entry then moves it off the loan (Dr loan, Cr 2107) instead of bringing in new cash.
     */
    @Transactional
    public LoanOverpayment hold(Member member, Loan loan, BigDecimal amountIn, LocalDate date, String source,
                                String note, User by, boolean alreadyOnLoanAccount) {
        return holdWithRule(member, loan, amountIn, date, source, note, by,
                alreadyOnLoanAccount ? "OVERPAYMENT_RECLASS" : "LOAN_OVERPAYMENT");
    }

    /** Same as {@link #hold}, but the caller chooses which posting rule books it (e.g. OPENING_OVERPAYMENT for migrations). */
    @Transactional
    public LoanOverpayment holdWithRule(Member member, Loan loan, BigDecimal amountIn, LocalDate date, String source,
                                        String note, User by, String ruleKey) {
        BigDecimal amount = money(amountIn);
        if (amount.signum() <= 0) throw new RuntimeException("The overpayment amount must be greater than zero.");
        LocalDate day = date == null ? LocalDate.now() : date;
        if (day.isAfter(LocalDate.now())) throw new RuntimeException("The date cannot be in the future.");

        LoanOverpayment o = new LoanOverpayment();
        o.setMemberId(member.getId());
        o.setLoanId(loan != null ? loan.getId() : null);
        o.setLoanNumber(loan != null ? loan.getLoanNumber() : null);
        o.setAmount(amount);
        o.setStatus(LoanOverpayment.HELD);
        o.setSource(source);
        o.setNote(note != null && note.length() > 500 ? note.substring(0, 500) : note);
        o.setReceivedDate(day);
        o.setCreatedBy(by != null ? by.getId() : null);
        o.setCreatedAt(LocalDateTime.now());
        o = repository.save(o);

        String text = "Loan overpayment held for member " + member.getMemberNumber()
                + (loan != null && loan.getLoanNumber() != null ? " - loan " + loan.getLoanNumber() : "")
                + (note != null && !note.isBlank() ? " (" + note.trim() + ")" : "");
        String problem = journal.postDirect("OVERPAYMENT_HOLD", String.valueOf(o.getId()), ruleKey,
                member.getId(), amount, day, text, by != null ? by.getId() : null);
        if (problem != null) {
            // The record and the ledger must agree: if the ledger cannot take it, nothing is kept
            throw new RuntimeException("The overpayment could not be posted to the ledger: " + problem);
        }
        auditService.logAction(by, "LOAN_OVERPAYMENT_HELD", "LoanOverpayment", o.getId(),
                "KES " + amount + " held for member " + member.getMemberNumber() + (o.getLoanNumber() != null ? " (loan " + o.getLoanNumber() + ")" : ""), null, null);
        return o;
    }

    private LoanOverpayment heldOrThrow(Long id) {
        LoanOverpayment o = repository.findById(id).orElseThrow(() -> new RuntimeException("Overpayment not found."));
        if (!LoanOverpayment.HELD.equals(o.getStatus())) {
            throw new RuntimeException("This overpayment has already been settled (" + o.getStatus().replace('_', ' ').toLowerCase() + ").");
        }
        return o;
    }

    /** The default settlement: pay the money back to the member. */
    @Transactional
    public LoanOverpayment refund(Long id, User by, String note) {
        LoanOverpayment o = heldOrThrow(id);
        Member m = memberRepository.findById(o.getMemberId()).orElseThrow(() -> new RuntimeException("Member not found."));
        String problem = journal.postDirect("OVERPAYMENT_REFUND", String.valueOf(o.getId()), "OVERPAYMENT_REFUND",
                m.getId(), o.getAmount(), LocalDate.now(),
                "Loan overpayment refunded to member " + m.getMemberNumber() + (o.getLoanNumber() != null ? " - loan " + o.getLoanNumber() : ""),
                by != null ? by.getId() : null);
        if (problem != null) throw new RuntimeException("The refund could not be posted to the ledger: " + problem);
        o.setStatus(LoanOverpayment.REFUNDED);
        o.setSettledBy(by != null ? by.getId() : null);
        o.setSettledAt(LocalDateTime.now());
        o.setSettlementNote(note);
        repository.save(o);
        auditService.logAction(by, "LOAN_OVERPAYMENT_REFUNDED", "LoanOverpayment", o.getId(),
                "KES " + o.getAmount() + " refunded to member " + m.getMemberNumber(), null, null);
        return o;
    }

    /** At the member's request: add it to their savings instead. Savings and ledger change together. */
    @Transactional
    public LoanOverpayment moveToSavings(Long id, User by, String note) {
        LoanOverpayment o = heldOrThrow(id);
        Member m = memberRepository.findById(o.getMemberId()).orElseThrow(() -> new RuntimeException("Member not found."));

        DepositRequest dep = new DepositRequest();
        dep.setMemberId(m.getId());
        dep.setAmount(o.getAmount());
        dep.setAccountType("SAVINGS");
        // This wording is what tells the ledger to take the money from 2107, not from the bank
        dep.setDescription("Overpayment moved to savings" + (o.getLoanNumber() != null ? " - loan " + o.getLoanNumber() : "") + " (#" + o.getId() + ")");
        Transaction tx = accountService.deposit(dep, by);

        o.setStatus(LoanOverpayment.MOVED_TO_SAVINGS);
        o.setSavingsTransactionId(tx.getId());
        o.setSettledBy(by != null ? by.getId() : null);
        o.setSettledAt(LocalDateTime.now());
        o.setSettlementNote(note);
        repository.save(o);
        auditService.logAction(by, "LOAN_OVERPAYMENT_TO_SAVINGS", "LoanOverpayment", o.getId(),
                "KES " + o.getAmount() + " moved to savings of member " + m.getMemberNumber(), null, null);
        return o;
    }

    /** Undo a hold (used when the bulk upload that created it is reversed). Only possible while it is still held. */
    @Transactional
    public void cancelHeld(Long id, String why) {
        LoanOverpayment o = heldOrThrow(id);
        journal.reverseDirect("OVERPAYMENT_HOLD", String.valueOf(o.getId()), why);
        repository.delete(o);
    }

    public Optional<LoanOverpayment> find(Long id) {
        return repository.findById(id);
    }

    /** For the Overpayments screen: rows with member and loan details, newest first. */
    public Map<String, Object> list(String status) {
        String where = (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)) ? "" : " WHERE o.status = ?";
        String sql = "SELECT o.id, o.member_id, m.member_number, m.full_name, o.loan_id, o.loan_number, o.amount, o.status, o.source, o.note, " +
                "o.received_date, o.created_at, o.settled_at, o.settlement_note, o.savings_transaction_id " +
                "FROM loan_overpayments o JOIN members m ON m.id = o.member_id" + where + " ORDER BY o.id DESC LIMIT 1000";
        List<Map<String, Object>> rows = where.isEmpty() ? jdbc.queryForList(sql) : jdbc.queryForList(sql, status.toUpperCase());
        BigDecimal held = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM loan_overpayments WHERE status = 'HELD'", BigDecimal.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("heldTotal", held);
        return out;
    }

    /** Manual entry: an overpayment that is not yet recorded (for example a loan showing a minus balance in the ledger). */
    @Transactional
    public LoanOverpayment recordManual(String loanNumber, BigDecimal amount, LocalDate date, String note, boolean alreadyOnLoanAccount, User by) {
        if (loanNumber == null || loanNumber.isBlank()) throw new RuntimeException("Enter the loan number.");
        Loan loan = loanRepository.findByLoanNumber(loanNumber.trim())
                .orElseThrow(() -> new RuntimeException("Loan '" + loanNumber.trim() + "' was not found."));
        return hold(loan.getMember(), loan, amount, date, "MANUAL", note, by, alreadyOnLoanAccount);
    }
}
