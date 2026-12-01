package com.minet.sacco.service;

import com.minet.sacco.entity.*;
import com.minet.sacco.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Member exit settlement.
 *
 * The member pays each outstanding loan plus an exit fee (a percentage of the outstanding loan: one rate when they stay
 * at Minet, a lower one when they leave Minet too). Both come out of the member's savings; whatever savings do not cover
 * is deposited first. The fee is recorded as the interest part of the final repayment, so it lands in loan interest
 * income. What is left of savings, shares and any other fund is then paid back to the member.
 */
@Service
public class MemberExitService {

    public static final String STAYS_AT_MINET = "STAYS_AT_MINET";
    public static final String LEAVES_MINET = "LEAVES_MINET";

    private static final String KEY_STAY = "exit_fee_stay_pct";
    private static final String KEY_LEAVE = "exit_fee_leave_pct";
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    /** The share capital every member pays on joining. It stays with the SACCO when they exit. */
    private static final BigDecimal NON_REFUNDABLE_SHARES = new BigDecimal("3000.00");

    @Autowired private MemberExitRepository memberExitRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private LoanRepository loanRepository;
    @Autowired private LoanRepaymentRepository loanRepaymentRepository;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private GuarantorRepository guarantorRepository;
    @Autowired private GuarantorTrackingService guarantorTrackingService;
    @Autowired private AuditService auditService;
    @Autowired private NotificationService notificationService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private com.fasterxml.jackson.databind.ObjectMapper json;

    public List<MemberExit> getAllExits() {
        return memberExitRepository.findAll();
    }

    public List<MemberExit> getPendingExits() {
        return memberExitRepository.findByApprovedByIsNull();
    }

    public List<MemberExit> getApprovedExits() {
        return memberExitRepository.findByApprovedByIsNotNull().stream()
                .filter(e -> !"REVERSED".equals(e.getStatus())).toList();
    }

    // ------------------------------------------------------------------ fee rates

    private BigDecimal setting(String key, String fallback) {
        List<String> v = jdbc.queryForList("SELECT setting_value FROM journal_settings WHERE setting_key = ?", String.class, key);
        try {
            return new BigDecimal(v.isEmpty() || v.get(0) == null || v.get(0).isBlank() ? fallback : v.get(0).trim());
        } catch (NumberFormatException e) {
            return new BigDecimal(fallback);
        }
    }

    public Map<String, Object> getRates() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("staysAtMinet", setting(KEY_STAY, "5"));
        out.put("leavesMinet", setting(KEY_LEAVE, "1"));
        return out;
    }

    @Transactional
    public Map<String, Object> setRates(BigDecimal stays, BigDecimal leaves, User by) {
        checkRate(stays);
        checkRate(leaves);
        for (Object[] s : new Object[][]{{KEY_STAY, stays}, {KEY_LEAVE, leaves}}) {
            jdbc.update("INSERT INTO journal_settings (setting_key, setting_value) VALUES (?,?) ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)",
                    s[0], ((BigDecimal) s[1]).toPlainString());
        }
        auditService.logAction(by, "EXIT_FEE_RATES_CHANGED", "MemberExit", 0L,
                "Stays at Minet: " + stays + "%, leaves Minet: " + leaves + "%", "Exit fee rates changed", "SUCCESS");
        return getRates();
    }

    private static void checkRate(BigDecimal rate) {
        if (rate == null || rate.signum() < 0 || rate.compareTo(new BigDecimal("100")) > 0) {
            throw new RuntimeException("The exit fee must be a percentage between 0 and 100");
        }
    }

    private BigDecimal defaultRate(String exitType) {
        if (STAYS_AT_MINET.equals(exitType)) return setting(KEY_STAY, "5");
        if (LEAVES_MINET.equals(exitType)) return setting(KEY_LEAVE, "1");
        throw new RuntimeException("Choose whether the member is staying at Minet or leaving Minet too");
    }

    // ------------------------------------------------------------------ calculation

    private static BigDecimal money(BigDecimal v) {
        return v == null ? ZERO : v.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal feeOn(BigDecimal outstanding, BigDecimal rate) {
        return outstanding.multiply(rate).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
    }

    private List<Loan> loansOwing(Long memberId, Loan.Status status) {
        return loanRepository.findByMemberIdAndStatus(memberId, status).stream()
                .filter(l -> money(l.getOutstandingBalance()).signum() > 0)
                .toList();
    }

    /** Guarantees this member still gives on OTHER members' running loans. */
    private List<Guarantor> guaranteesForOthers(Long memberId) {
        return guarantorRepository.findByMemberIdAndSelfGuaranteeIsFalseAndStatus(memberId, Guarantor.Status.ACTIVE).stream()
                .filter(g -> g.getLoan() != null && g.getLoan().getStatus() == Loan.Status.DISBURSED
                        && !g.getLoan().getMember().getId().equals(memberId))
                .toList();
    }

    private static class Settlement {
        BigDecimal savings = ZERO, shares = ZERO, otherFunds = ZERO, outstandingLoan = ZERO, fee = ZERO;
        BigDecimal loanAndFee() { return outstandingLoan.add(fee); }
        /** What the member still has to pay in so that savings cover loan plus fee (also clears negative savings). */
        BigDecimal depositRequired() { return loanAndFee().subtract(savings).max(ZERO); }
        BigDecimal savingsRefund() { return savings.add(depositRequired()).subtract(loanAndFee()); }
        BigDecimal sharesKept() { return shares.min(NON_REFUNDABLE_SHARES); }
        /** Only shares held above the joining amount are paid back. */
        BigDecimal sharesRefund() { return shares.subtract(sharesKept()); }
        BigDecimal totalPayout() { return savingsRefund().add(sharesRefund()).add(otherFunds); }
    }

    private Settlement settle(Long memberId, BigDecimal rate) {
        Settlement s = new Settlement();
        for (Account a : accountRepository.findByMemberId(memberId)) {
            BigDecimal balance = money(a.getBalance());
            if (a.getAccountType() == Account.AccountType.SAVINGS) s.savings = balance;
            else if (a.getAccountType() == Account.AccountType.SHARES) s.shares = balance.max(ZERO);
            else s.otherFunds = s.otherFunds.add(balance.max(ZERO));
        }
        for (Loan loan : loansOwing(memberId, Loan.Status.DISBURSED)) {
            BigDecimal owed = money(loan.getOutstandingBalance());
            s.outstandingLoan = s.outstandingLoan.add(owed);
            s.fee = s.fee.add(feeOn(owed, rate));
        }
        return s;
    }

    public Map<String, Object> calculateExitSummary(Long memberId, String exitType, BigDecimal customRate) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new RuntimeException("Member not found"));
        BigDecimal rate = customRate != null ? customRate : defaultRate(exitType);
        checkRate(rate);
        Settlement s = settle(memberId, rate);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("memberId", memberId);
        out.put("memberNumber", member.getMemberNumber());
        out.put("memberName", member.getFirstName() + " " + member.getLastName());
        out.put("exitType", exitType);
        out.put("feeRate", rate);
        out.put("savingsBalance", s.savings);
        out.put("sharesBalance", s.shares);
        out.put("sharesKept", s.sharesKept());
        out.put("sharesRefund", s.sharesRefund());
        out.put("otherFunds", s.otherFunds);
        out.put("outstandingLoan", s.outstandingLoan);
        out.put("exitFee", s.fee);
        out.put("loanAndFee", s.loanAndFee());
        out.put("depositRequired", s.depositRequired());
        out.put("savingsRefund", s.savingsRefund());
        out.put("totalPayout", s.totalPayout());
        out.put("activeGuarantorCount", guaranteesForOthers(memberId).size());
        out.put("guaranteesWithoutBackup", guaranteesForOthers(memberId).stream().filter(g -> g.getNextOfKinGuarantor() == null).count());
        out.put("defaultedLoans", loansOwing(memberId, Loan.Status.DEFAULTED).size());
        return out;
    }

    private static void apply(MemberExit exit, Settlement s) {
        exit.setSavingsBalance(s.savings);
        exit.setOutstandingLoan(s.outstandingLoan);
        exit.setExitFee(s.fee);
        exit.setLoanDeduction(s.loanAndFee());
        exit.setDepositRequired(s.depositRequired());
        exit.setRemainingPayout(s.savingsRefund());
        exit.setSharesRefund(s.sharesRefund());
        exit.setOtherRefund(s.otherFunds);
        exit.setTotalPayout(s.totalPayout());
    }

    // ------------------------------------------------------------------ past exits (record only)

    /**
     * Members who left before this system was in use. Each one is analysed first; only a member with no money at all
     * (nothing saved, nothing owed, no other funds, no shares above the joining amount) can be recorded this way.
     * Anyone with a figure must go through a normal exit. With commit = false nothing is changed.
     */
    @Transactional
    public List<Map<String, Object>> recordPastExits(List<Map<String, Object>> entries, boolean commit, User by) {
        if (entries == null || entries.isEmpty()) throw new RuntimeException("Add at least one member");
        if (entries.size() > 1000) throw new RuntimeException("Record at most 1000 members at a time");
        List<Map<String, Object>> results = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (Map<String, Object> entry : entries) {
            String number = value(entry, "memberNumber");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("memberNumber", number);
            results.add(row);

            Member member = number.isEmpty() ? null : memberRepository.findByMemberNumber(number).orElse(null);
            if (member == null) { outcome(row, "ERROR", "No member with this number"); continue; }
            row.put("memberName", (member.getFirstName() + " " + member.getLastName()).trim());
            if (!seen.add(member.getId())) { outcome(row, "ERROR", "Listed more than once"); continue; }
            if (member.getStatus() == Member.Status.EXITED) { outcome(row, "SKIPPED", "Already marked as exited"); continue; }

            LocalDate date;
            try {
                date = LocalDate.parse(value(entry, "exitDate"));
            } catch (RuntimeException e) {
                outcome(row, "ERROR", "Give the date the member left"); continue;
            }
            if (date.isAfter(LocalDate.now())) { outcome(row, "ERROR", "The exit date is in the future"); continue; }
            row.put("exitDate", date.toString());
            String reason = value(entry, "reason").toUpperCase();
            if (reason.isEmpty()) { outcome(row, "ERROR", "Give the reason the member left"); continue; }
            if (reason.length() > 50) reason = reason.substring(0, 50);

            Settlement s = settle(member.getId(), BigDecimal.ZERO);
            BigDecimal defaulted = loansOwing(member.getId(), Loan.Status.DEFAULTED).stream()
                    .map(l -> money(l.getOutstandingBalance())).reduce(ZERO, BigDecimal::add);
            List<String> money = new ArrayList<>();
            if (s.savings.signum() != 0) money.add("savings " + s.savings.toPlainString());
            if (s.outstandingLoan.add(defaulted).signum() != 0) money.add("loan owing " + s.outstandingLoan.add(defaulted).toPlainString());
            if (s.otherFunds.signum() != 0) money.add("other funds " + s.otherFunds.toPlainString());
            if (s.sharesRefund().signum() != 0) money.add("shares above the joining amount " + s.sharesRefund().toPlainString());
            if (!money.isEmpty()) {
                outcome(row, "NEEDS_SETTLEMENT", "Has " + String.join(", ", money) + ". Use a normal exit, or correct the figures first.");
                continue;
            }

            int guaranteed = guaranteesForOthers(member.getId()).size();
            String warning = guaranteed > 0 ? " Still listed as guarantor on " + guaranteed + " loan(s)." : "";
            if (!commit) { outcome(row, "READY", "No money to settle." + warning); continue; }
            savePastExit(member, date, reason, s, by);
            outcome(row, "RECORDED", "Recorded as exited." + warning);
        }
        return results;
    }

    private static String value(Map<String, Object> entry, String key) {
        Object v = entry == null ? null : entry.get(key);
        return v == null ? "" : v.toString().trim();
    }

    private static void outcome(Map<String, Object> row, String status, String message) {
        row.put("status", status);
        row.put("message", message);
    }

    private void savePastExit(Member member, LocalDate date, String reason, Settlement s, User by) {
        LocalDateTime now = LocalDateTime.now();
        ExitSnapshot snapshot = new ExitSnapshot(); // only the member changes, so that is all a revert has to restore
        snapshot.member.status = member.getStatus().name();
        snapshot.member.exitDate = ExitSnapshot.text(member.getExitDate());
        snapshot.member.exitReason = member.getExitReason();

        // an exit already waiting for approval for this member becomes the record
        MemberExit exit = memberExitRepository.findFirstByMemberIdAndStatus(member.getId(), "PENDING").orElseGet(() -> {
            MemberExit created = new MemberExit();
            created.setMember(member);
            created.setInitiatedBy(by);
            created.setExitReason(reason);
            return memberExitRepository.save(created);
        });
        exit.setExitReason(reason);
        exit.setSavingsBalance(ZERO);
        exit.setOutstandingLoan(ZERO);
        exit.setLoanDeduction(ZERO);
        exit.setRemainingPayout(ZERO);
        exit.setSharesRefund(ZERO);
        exit.setTotalPayout(ZERO);
        exit.setExitFee(null);   // null marks a record with no settlement
        exit.setFeeRate(null);
        exit.setDepositRequired(null);
        exit.setDepositReceived(null);
        exit.setIsActiveGuarantor(!guaranteesForOthers(member.getId()).isEmpty());
        exit.setApprovalNotes("Past exit, record only: no money moved. Joining shares kept: " + s.sharesKept().toPlainString());
        exit.setApprovedBy(by);
        exit.setApprovedAt(now);
        exit.setExitDate(date.atTime(12, 0));
        try {
            exit.setSettlementSnapshot(json.writeValueAsString(snapshot));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new RuntimeException("Could not save the exit record", e);
        }
        exit.setStatus("APPROVED"); // after the first save, which always starts a record as PENDING
        memberExitRepository.save(exit);

        member.setStatus(Member.Status.EXITED);
        member.setExitDate(date.atTime(12, 0));
        member.setExitReason(reason);
        member.setUpdatedAt(now);
        memberRepository.save(member);

        auditService.logAction(by, "MEMBER_PAST_EXIT_RECORDED", "Member", member.getId(),
                "Member " + member.getMemberNumber() + " left on " + date + " (" + reason + "), no money moved",
                "Past exit recorded", "SUCCESS");
    }

    // ------------------------------------------------------------------ workflow

    @Transactional
    public MemberExit initiateMemberExit(Long memberId, String exitReason, String exitType, BigDecimal customRate, User initiatedBy) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new RuntimeException("Member not found"));
        if (member.getStatus() == Member.Status.EXITED) {
            throw new RuntimeException("This member has already exited");
        }
        if (memberExitRepository.findFirstByMemberIdAndStatus(memberId, "PENDING").isPresent()) {
            throw new RuntimeException("An exit is already waiting for approval for this member");
        }
        BigDecimal rate = customRate != null ? customRate : defaultRate(exitType);
        defaultRate(exitType); // validates the exit type even when a custom rate is given
        checkRate(rate);

        MemberExit exit = new MemberExit();
        exit.setMember(member);
        exit.setExitReason(exitReason);
        exit.setExitType(exitType);
        exit.setFeeRate(rate);
        exit.setInitiatedBy(initiatedBy);
        apply(exit, settle(memberId, rate));
        exit.setIsActiveGuarantor(!guaranteesForOthers(memberId).isEmpty());
        exit.setStatus("PENDING");
        MemberExit saved = memberExitRepository.save(exit);

        auditService.logAction(initiatedBy, "MEMBER_EXIT_INITIATED", "Member", memberId,
                "Exit reason: " + exitReason + ", " + exitType + ", fee " + rate + "% = " + saved.getExitFee()
                        + ", payout: " + saved.getTotalPayout(),
                "Member exit started - pending approval", "SUCCESS");
        notificationService.notifyUsersByRole("TREASURER",
                "Member exit pending approval: " + member.getFirstName() + " " + member.getLastName() + " (" + member.getMemberNumber() + ")",
                "EXIT_PENDING", null, memberId, "MEMBER_EXIT");
        return saved;
    }

    private MemberExit pending(Long exitId) {
        MemberExit exit = memberExitRepository.findById(exitId)
                .orElseThrow(() -> new RuntimeException("Exit not found"));
        if (exit.getApprovedBy() != null || "APPROVED".equals(exit.getStatus())) {
            throw new RuntimeException("This exit is already approved");
        }
        return exit;
    }

    /** Treasurer changes the exit type or the fee percentage of an exit that is not yet approved. */
    @Transactional
    public MemberExit updatePendingExit(Long exitId, String exitType, BigDecimal customRate, User by) {
        MemberExit exit = pending(exitId);
        BigDecimal standard = defaultRate(exitType);
        BigDecimal rate = customRate != null ? customRate : standard;
        checkRate(rate);
        exit.setExitType(exitType);
        exit.setFeeRate(rate);
        apply(exit, settle(exit.getMember().getId(), rate));
        auditService.logAction(by, "MEMBER_EXIT_UPDATED", "MemberExit", exitId,
                exitType + ", fee " + rate + "% = " + exit.getExitFee(), "Pending exit changed", "SUCCESS");
        return memberExitRepository.save(exit);
    }

    @Transactional
    public void cancelPendingExit(Long exitId, User by) {
        MemberExit exit = pending(exitId);
        auditService.logAction(by, "MEMBER_EXIT_CANCELLED", "Member", exit.getMember().getId(),
                "Pending exit " + exitId + " cancelled (" + exit.getExitReason() + ")", "Pending exit cancelled", "SUCCESS");
        memberExitRepository.delete(exit);
    }

    /**
     * Approves the exit and moves the money, all in one database transaction: records the member's top-up deposit,
     * repays every loan plus the fee from savings, pays back what is left, and marks the member EXITED.
     */
    @Transactional
    @CacheEvict(value = {"allLoans", "loansByMember", "loansByStatus", "loanById"}, allEntries = true)
    public MemberExit approveMemberExit(Long exitId, BigDecimal depositReceived, String depositReference,
                                        String approvalNotes, User approvedBy) {
        MemberExit exit = pending(exitId);
        Member member = exit.getMember();
        Long memberId = member.getId();
        if (member.getStatus() == Member.Status.EXITED) {
            throw new RuntimeException("This member has already exited");
        }
        if (exit.getExitType() == null || exit.getFeeRate() == null) {
            throw new RuntimeException("This exit has no exit type or fee yet. Edit it first.");
        }
        if (!loansOwing(memberId, Loan.Status.DEFAULTED).isEmpty()) {
            throw new RuntimeException("This member has a defaulted loan with a balance. Settle it before the exit.");
        }

        // Replacing a guarantor is optional: a guarantee with no backup stays on the loan and can be replaced later.
        List<Guarantor> guarantees = guaranteesForOthers(memberId);
        long withoutBackup = guarantees.stream().filter(g -> g.getNextOfKinGuarantor() == null).count();

        BigDecimal rate = exit.getFeeRate();
        Settlement s = settle(memberId, rate); // live figures, not the ones saved when the exit was started
        BigDecimal deposit = money(depositReceived);
        if (deposit.signum() < 0) {
            throw new RuntimeException("The deposit cannot be negative");
        }
        if (deposit.compareTo(s.depositRequired()) < 0) {
            throw new RuntimeException("Savings do not cover the loan plus the exit fee. The member must deposit at least KES "
                    + s.depositRequired().toPlainString() + " (you entered KES " + deposit.toPlainString() + ").");
        }

        LocalDateTime now = LocalDateTime.now();
        String reference = depositReference == null || depositReference.isBlank() ? "" : " - Ref: " + depositReference.trim();
        List<Loan> loans = loansOwing(memberId, Loan.Status.DISBURSED);
        Account savings = accountRepository.findByMemberIdAndAccountType(memberId, Account.AccountType.SAVINGS)
                .orElse(null);
        if (savings == null && (deposit.signum() > 0 || !loans.isEmpty())) {
            throw new RuntimeException("This member has no savings account");
        }

        // remember how everything looks now, so the exit can be reverted exactly
        ExitSnapshot snapshot = new ExitSnapshot();
        snapshot.member.status = member.getStatus().name();
        snapshot.member.exitDate = ExitSnapshot.text(member.getExitDate());
        snapshot.member.exitReason = member.getExitReason();
        Map<Long, Guarantor> touched = new LinkedHashMap<>();
        for (Loan loan : loans) {
            snapshot.loans.add(ExitSnapshot.before(loan));
            for (Guarantor g : guarantorRepository.findByLoanId(loan.getId())) touched.put(g.getId(), g);
        }
        for (Guarantor g : guarantees) {
            touched.put(g.getId(), g);
            if (g.getNextOfKinGuarantor() != null) touched.put(g.getNextOfKinGuarantor().getId(), g.getNextOfKinGuarantor());
        }
        Map<Long, Account> watched = new LinkedHashMap<>();
        for (Account a : accountRepository.findByMemberId(memberId)) watched.put(a.getId(), a);
        for (Guarantor g : touched.values()) {
            snapshot.guarantors.add(ExitSnapshot.before(g));
            // repaying the loan unfreezes savings of the people who guaranteed it
            accountRepository.findByMemberIdAndAccountType(g.getMember().getId(), Account.AccountType.SAVINGS)
                    .ifPresent(a -> watched.put(a.getId(), a));
        }
        for (Account a : watched.values()) snapshot.accounts.add(ExitSnapshot.before(a));

        // 1. money the member pays in
        if (deposit.signum() > 0) {
            savings.setBalance(money(savings.getBalance()).add(deposit));
            snapshot.transactionIds.add(record(savings, Transaction.TransactionType.DEPOSIT, deposit,
                    "Member exit deposit" + reference, now, approvedBy));
        }

        // 2. each loan plus its fee comes out of savings; the fee is the interest part, so it goes to interest income
        for (Loan loan : loans) {
            BigDecimal owed = money(loan.getOutstandingBalance());
            BigDecimal fee = feeOn(owed, rate);
            BigDecimal total = owed.add(fee);

            LoanRepayment repayment = new LoanRepayment();
            repayment.setLoan(loan);
            repayment.setAmount(total);
            repayment.setPrincipalAmount(owed);
            repayment.setInterestAmount(fee);
            repayment.setPaymentMethod(LoanRepayment.PaymentMethod.OTHER);
            repayment.setReferenceNumber("MEMBER-EXIT-" + exitId);
            repayment.setPaymentDate(now);
            repayment.setRecordedBy(approvedBy);
            repayment.setCreatedAt(now);
            repayment.setUpdatedAt(now);
            snapshot.repaymentIds.add(loanRepaymentRepository.save(repayment).getId());

            savings.setBalance(money(savings.getBalance()).subtract(total));
            // SAVINGS_DEDUCTION in the text selects the ledger rule "loan repaid from savings"
            snapshot.transactionIds.add(record(savings, Transaction.TransactionType.LOAN_REPAYMENT, total,
                    "Loan repayment - Loan #" + loan.getLoanNumber() + " - Method: SAVINGS_DEDUCTION - member exit", now, approvedBy));
            if (fee.signum() > 0) {
                snapshot.transactionIds.add(record(savings, Transaction.TransactionType.INTEREST, fee,
                        "Interest income - Loan #" + loan.getLoanNumber() + " - exit fee " + rate.stripTrailingZeros().toPlainString() + "%", now, approvedBy));
            }

            loan.setOutstandingBalance(BigDecimal.ZERO);
            if (loan.getInterestRemaining() != null) loan.setInterestRemaining(BigDecimal.ZERO);
            guarantorTrackingService.trackPledgeReduction(loan, owed);
            loan.setStatus(Loan.Status.REPAID);
            loanRepository.save(loan);
            guarantorTrackingService.releaseAllPledges(loan);
        }

        // 3. hand this member's guarantees on other loans to the backup guarantors
        for (Guarantor guarantee : guarantees) {
            Guarantor backup = guarantee.getNextOfKinGuarantor();
            if (backup == null) continue;
            backup.setStatus(Guarantor.Status.ACTIVATED_FROM_NOK);
            guarantorRepository.save(backup);
            guarantee.setStatus(Guarantor.Status.REPLACED_DUE_TO_EXIT);
            guarantee.setReplacedAt(now);
            guarantee.setReplacedByGuarantorId(backup.getId());
            guarantee.setReplacementReason("Member exited from SACCO");
            guarantorRepository.save(guarantee);
        }

        // 4. pay back whatever is left in every account, except the joining shares, which are not refundable
        for (Account account : accountRepository.findByMemberId(memberId)) {
            BigDecimal balance = money(account.getBalance());
            boolean isShares = account.getAccountType() == Account.AccountType.SHARES;
            BigDecimal left = isShares ? s.sharesRefund() : balance;
            if (left.signum() > 0) {
                account.setBalance(balance.subtract(left));
                snapshot.transactionIds.add(record(account, Transaction.TransactionType.WITHDRAWAL, left,
                        "Member exit payout - " + account.getAccountType().name().toLowerCase().replace('_', ' '), now, approvedBy));
            }
            account.setFrozenSavings(BigDecimal.ZERO);
            account.setUpdatedAt(now);
            accountRepository.save(account);
        }

        // the stored record shows what was actually settled
        apply(exit, s);
        BigDecimal extra = deposit.subtract(s.depositRequired()); // paid in beyond what was needed, returned with the payout
        exit.setDepositReceived(deposit);
        exit.setRemainingPayout(s.savingsRefund().add(extra));
        exit.setTotalPayout(s.totalPayout().add(extra));
        exit.setApprovalNotes(approvalNotes);
        exit.setApprovedBy(approvedBy);
        exit.setApprovedAt(now);
        exit.setExitDate(now);
        exit.setStatus("APPROVED");

        member.setStatus(Member.Status.EXITED);
        member.setExitDate(now);
        member.setExitReason(exit.getExitReason());
        member.setUpdatedAt(now);
        memberRepository.save(member);

        for (ExitSnapshot.AccountState state : snapshot.accounts) {
            accountRepository.findById(state.id).ifPresent(a -> {
                state.balanceAfter = ExitSnapshot.text(a.getBalance());
                state.frozenAfter = ExitSnapshot.text(a.getFrozenSavings());
            });
        }
        for (ExitSnapshot.LoanState state : snapshot.loans) {
            Loan l = loanRepository.findById(state.id).orElseThrow(() -> new RuntimeException("Loan not found"));
            state.statusAfter = l.getStatus().name();
            state.outstandingAfter = ExitSnapshot.text(l.getOutstandingBalance());
        }
        for (ExitSnapshot.GuarantorState state : snapshot.guarantors) {
            Guarantor g = guarantorRepository.findById(state.id).orElseThrow(() -> new RuntimeException("Guarantor not found"));
            state.statusAfter = g.getStatus() == null ? null : g.getStatus().name();
            state.pledgeAfter = ExitSnapshot.text(g.getPledgeAmount());
        }
        try {
            exit.setSettlementSnapshot(json.writeValueAsString(snapshot));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new RuntimeException("Could not save the exit snapshot", e);
        }

        MemberExit saved = memberExitRepository.save(exit);
        auditService.logAction(approvedBy, "MEMBER_EXIT_APPROVED", "MemberExit", exitId,
                "Deposit " + deposit + ", loans " + s.outstandingLoan + ", exit fee " + s.fee + " (" + rate + "%), paid out " + saved.getTotalPayout()
                        + ", joining shares kept " + s.sharesKept() + ", guarantees left without a backup: " + withoutBackup,
                "Member exit approved and settled", "SUCCESS");
        return saved;
    }

    /**
     * Puts an approved exit back exactly as it was: removes the transactions and repayments it created (the ledger
     * reverses itself), and restores balances, loans, guarantors and the member. All or nothing.
     */
    @Transactional
    @CacheEvict(value = {"allLoans", "loansByMember", "loansByStatus", "loanById"}, allEntries = true)
    public MemberExit revertMemberExit(Long exitId, String reason, User by) {
        if (reason == null || reason.isBlank()) {
            throw new RuntimeException("Give the reason for reverting this exit");
        }
        MemberExit exit = memberExitRepository.findById(exitId)
                .orElseThrow(() -> new RuntimeException("Exit not found"));
        if (!"APPROVED".equals(exit.getStatus()) && !(exit.getStatus() == null && exit.getApprovedBy() != null)) {
            throw new RuntimeException("Only an approved exit can be reverted");
        }
        Member member = exit.getMember();
        LocalDateTime now = LocalDateTime.now();

        if (exit.getSettlementSnapshot() == null) {
            if (exit.getExitFee() != null) {
                throw new RuntimeException("This exit was settled before reverting was available, so there is no record of the earlier balances. It cannot be reverted automatically.");
            }
            // an old approval only changed the member's status; no money moved
            member.setStatus(Member.Status.ACTIVE);
            member.setExitDate(null);
            member.setExitReason(null);
        } else {
            restore(exit, member, now);
        }
        member.setUpdatedAt(now);
        memberRepository.save(member);

        exit.setStatus("REVERSED");
        exit.setRevertReason(reason.trim());
        exit.setRevertedBy(by);
        exit.setRevertedAt(now);
        MemberExit saved = memberExitRepository.save(exit);
        auditService.logAction(by, "MEMBER_EXIT_REVERTED", "MemberExit", exitId,
                "Member " + member.getMemberNumber() + " - reason: " + reason.trim(), "Member exit reverted", "SUCCESS");
        return saved;
    }

    private void restore(MemberExit exit, Member member, LocalDateTime now) {
        ExitSnapshot snapshot;
        try {
            snapshot = json.readValue(exit.getSettlementSnapshot(), ExitSnapshot.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new RuntimeException("The saved record of this exit cannot be read", e);
        }

        // refuse if someone has since changed a loan or guarantor the exit touched: reverting would overwrite that work
        List<String> changed = new ArrayList<>();
        for (ExitSnapshot.LoanState state : snapshot.loans) {
            Loan l = loanRepository.findById(state.id).orElse(null);
            if (l == null || !l.getStatus().name().equals(state.statusAfter)
                    || money(l.getOutstandingBalance()).compareTo(money(ExitSnapshot.number(state.outstandingAfter))) != 0) {
                changed.add("loan " + state.loanNumber);
            }
        }
        for (ExitSnapshot.GuarantorState state : snapshot.guarantors) {
            Guarantor g = guarantorRepository.findById(state.id).orElse(null);
            String status = g == null || g.getStatus() == null ? null : g.getStatus().name();
            if (g == null || !Objects.equals(status, state.statusAfter)
                    || money(g.getPledgeAmount()).compareTo(money(ExitSnapshot.number(state.pledgeAfter))) != 0) {
                changed.add("a guarantor record (#" + state.id + ")");
            }
        }
        if (!changed.isEmpty()) {
            throw new RuntimeException("Cannot revert: changed after the exit - " + String.join(", ", changed) + ".");
        }

        for (Long id : snapshot.repaymentIds) {
            if (loanRepaymentRepository.existsById(id)) loanRepaymentRepository.deleteById(id);
        }
        for (Long id : snapshot.transactionIds) {
            if (transactionRepository.existsById(id)) transactionRepository.deleteById(id); // also reverses its ledger entry
        }

        // balances are moved back by exactly what the exit changed, so anything recorded afterwards is kept
        for (ExitSnapshot.AccountState state : snapshot.accounts) {
            accountRepository.findById(state.id).ifPresent(a -> {
                BigDecimal balanceChange = ExitSnapshot.orZero(state.balanceBefore).subtract(ExitSnapshot.orZero(state.balanceAfter));
                BigDecimal frozenChange = ExitSnapshot.orZero(state.frozenBefore).subtract(ExitSnapshot.orZero(state.frozenAfter));
                if (balanceChange.signum() == 0 && frozenChange.signum() == 0) return;
                a.setBalance((a.getBalance() == null ? ZERO : a.getBalance()).add(balanceChange));
                a.setFrozenSavings((a.getFrozenSavings() == null ? ZERO : a.getFrozenSavings()).add(frozenChange).max(BigDecimal.ZERO));
                a.setUpdatedAt(now);
                accountRepository.save(a);
            });
        }
        for (ExitSnapshot.LoanState state : snapshot.loans) {
            Loan l = loanRepository.findById(state.id).orElseThrow(() -> new RuntimeException("Loan not found"));
            l.setStatus(Loan.Status.valueOf(state.statusBefore));
            l.setOutstandingBalance(ExitSnapshot.number(state.outstandingBefore));
            l.setInterestRemaining(ExitSnapshot.number(state.interestRemainingBefore));
            loanRepository.save(l);
        }
        for (ExitSnapshot.GuarantorState state : snapshot.guarantors) {
            Guarantor g = guarantorRepository.findById(state.id).orElseThrow(() -> new RuntimeException("Guarantor not found"));
            g.setStatus(state.statusBefore == null ? null : Guarantor.Status.valueOf(state.statusBefore));
            g.setPledgeAmount(ExitSnapshot.number(state.pledgeBefore));
            g.setReplacedAt(ExitSnapshot.time(state.replacedAtBefore));
            g.setReplacedByGuarantorId(state.replacedByBefore);
            g.setReplacementReason(state.replacementReasonBefore);
            guarantorRepository.save(g);
        }

        member.setStatus(Member.Status.valueOf(snapshot.member.status));
        member.setExitDate(ExitSnapshot.time(snapshot.member.exitDate));
        member.setExitReason(snapshot.member.exitReason);
    }

    private Long record(Account account, Transaction.TransactionType type, BigDecimal amount, String description,
                        LocalDateTime when, User by) {
        accountRepository.save(account);
        Transaction tx = new Transaction();
        tx.setAccount(account);
        tx.setTransactionType(type);
        tx.setAmount(amount);
        tx.setDescription(description.length() > 255 ? description.substring(0, 255) : description);
        tx.setTransactionDate(when);
        tx.setCreatedBy(by);
        return transactionRepository.save(tx).getId();
    }

    public Optional<MemberExit> getPendingExit(Long memberId) {
        return memberExitRepository.findFirstByMemberIdAndStatus(memberId, "PENDING");
    }
}
