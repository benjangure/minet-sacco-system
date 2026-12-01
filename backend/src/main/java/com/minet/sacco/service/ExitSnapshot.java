package com.minet.sacco.service;

import com.minet.sacco.entity.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Everything an approved member exit changes, saved with the exit so it can be put back exactly. Stored as JSON. */
public class ExitSnapshot {

    public static class MemberState {
        public String status;
        public String exitDate;
        public String exitReason;
    }

    public static class AccountState {
        public Long id;
        public String balanceBefore, balanceAfter;
        public String frozenBefore, frozenAfter;
    }

    public static class LoanState {
        public Long id;
        public String loanNumber;
        public String statusBefore, statusAfter;
        public String outstandingBefore, outstandingAfter;
        public String interestRemainingBefore;
    }

    public static class GuarantorState {
        public Long id;
        public String statusBefore, statusAfter;
        public String pledgeBefore, pledgeAfter;
        public String replacedAtBefore;
        public Long replacedByBefore;
        public String replacementReasonBefore;
    }

    public MemberState member = new MemberState();
    public List<AccountState> accounts = new ArrayList<>();
    public List<LoanState> loans = new ArrayList<>();
    public List<GuarantorState> guarantors = new ArrayList<>();
    public List<Long> transactionIds = new ArrayList<>();
    public List<Long> repaymentIds = new ArrayList<>();

    static String text(BigDecimal v) { return v == null ? null : v.toPlainString(); }
    static String text(LocalDateTime v) { return v == null ? null : v.toString(); }
    static BigDecimal number(String v) { return v == null ? null : new BigDecimal(v); }
    static LocalDateTime time(String v) { return v == null ? null : LocalDateTime.parse(v); }
    static BigDecimal orZero(String v) { return v == null ? BigDecimal.ZERO : new BigDecimal(v); }

    static AccountState before(Account a) {
        AccountState s = new AccountState();
        s.id = a.getId();
        s.balanceBefore = text(a.getBalance());
        s.frozenBefore = text(a.getFrozenSavings());
        return s;
    }

    static LoanState before(Loan l) {
        LoanState s = new LoanState();
        s.id = l.getId();
        s.loanNumber = l.getLoanNumber();
        s.statusBefore = l.getStatus().name();
        s.outstandingBefore = text(l.getOutstandingBalance());
        s.interestRemainingBefore = text(l.getInterestRemaining());
        return s;
    }

    static GuarantorState before(Guarantor g) {
        GuarantorState s = new GuarantorState();
        s.id = g.getId();
        s.statusBefore = g.getStatus() == null ? null : g.getStatus().name();
        s.pledgeBefore = text(g.getPledgeAmount());
        s.replacedAtBefore = text(g.getReplacedAt());
        s.replacedByBefore = g.getReplacedByGuarantorId();
        s.replacementReasonBefore = g.getReplacementReason();
        return s;
    }
}
