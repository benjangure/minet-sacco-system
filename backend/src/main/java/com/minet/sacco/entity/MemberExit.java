package com.minet.sacco.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "member_exits")
public class MemberExit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne
    @JoinColumn(name = "member_id", nullable = false)
    private Member member;

    @Column(name = "exit_reason", nullable = false, length = 50)
    private String exitReason; // RETIREMENT, RESIGNATION, TERMINATION, DECEASED, OTHER

    @ManyToOne
    @JoinColumn(name = "initiated_by", nullable = false)
    private User initiatedBy;

    @ManyToOne
    @JoinColumn(name = "approved_by")
    private User approvedBy;

    @Column(name = "savings_balance")
    private BigDecimal savingsBalance;

    @Column(name = "outstanding_loan")
    private BigDecimal outstandingLoan;

    @Column(name = "loan_deduction")
    private BigDecimal loanDeduction;

    @Column(name = "remaining_payout")
    private BigDecimal remainingPayout;

    @Column(name = "shares_refund")
    private BigDecimal sharesRefund = BigDecimal.ZERO;

    @Column(name = "exit_type", length = 40)
    private String exitType; // STAYS_AT_MINET or LEAVES_MINET

    @Column(name = "fee_rate")
    private BigDecimal feeRate;

    @Column(name = "exit_fee")
    private BigDecimal exitFee;

    @Column(name = "deposit_required")
    private BigDecimal depositRequired;

    @Column(name = "deposit_received")
    private BigDecimal depositReceived;

    @Column(name = "other_refund")
    private BigDecimal otherRefund;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "settlement_snapshot", columnDefinition = "LONGTEXT")
    private String settlementSnapshot;

    @ManyToOne
    @JoinColumn(name = "reverted_by")
    private User revertedBy;

    @Column(name = "reverted_at")
    private LocalDateTime revertedAt;

    @Column(name = "revert_reason", columnDefinition = "TEXT")
    private String revertReason;

    public String getSettlementSnapshot() { return settlementSnapshot; }
    public void setSettlementSnapshot(String settlementSnapshot) { this.settlementSnapshot = settlementSnapshot; }
    public User getRevertedBy() { return revertedBy; }
    public void setRevertedBy(User revertedBy) { this.revertedBy = revertedBy; }
    public LocalDateTime getRevertedAt() { return revertedAt; }
    public void setRevertedAt(LocalDateTime revertedAt) { this.revertedAt = revertedAt; }
    public String getRevertReason() { return revertReason; }
    public void setRevertReason(String revertReason) { this.revertReason = revertReason; }

    public String getExitType() { return exitType; }
    public void setExitType(String exitType) { this.exitType = exitType; }
    public BigDecimal getFeeRate() { return feeRate; }
    public void setFeeRate(BigDecimal feeRate) { this.feeRate = feeRate; }
    public BigDecimal getExitFee() { return exitFee; }
    public void setExitFee(BigDecimal exitFee) { this.exitFee = exitFee; }
    public BigDecimal getDepositRequired() { return depositRequired; }
    public void setDepositRequired(BigDecimal depositRequired) { this.depositRequired = depositRequired; }
    public BigDecimal getDepositReceived() { return depositReceived; }
    public void setDepositReceived(BigDecimal depositReceived) { this.depositReceived = depositReceived; }
    public BigDecimal getOtherRefund() { return otherRefund; }
    public void setOtherRefund(BigDecimal otherRefund) { this.otherRefund = otherRefund; }

    @Column(name = "total_payout")
    private BigDecimal totalPayout;

    @Column(name = "exit_date")
    private LocalDateTime exitDate;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @Column(name = "approval_notes", columnDefinition = "TEXT")
    private String approvalNotes;

    @Column(name = "status")
    private String status;

    @Column(name = "is_active_guarantor")
    private Boolean isActiveGuarantor = false;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        status = "PENDING";
    }

    // Getters and Setters
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Member getMember() { return member; }
    public void setMember(Member member) { this.member = member; }

    public String getExitReason() { return exitReason; }
    public void setExitReason(String exitReason) { this.exitReason = exitReason; }

    public User getInitiatedBy() { return initiatedBy; }
    public void setInitiatedBy(User initiatedBy) { this.initiatedBy = initiatedBy; }

    public User getApprovedBy() { return approvedBy; }
    public void setApprovedBy(User approvedBy) { this.approvedBy = approvedBy; }

    public BigDecimal getSavingsBalance() { return savingsBalance; }
    public void setSavingsBalance(BigDecimal savingsBalance) { this.savingsBalance = savingsBalance; }

    public BigDecimal getOutstandingLoan() { return outstandingLoan; }
    public void setOutstandingLoan(BigDecimal outstandingLoan) { this.outstandingLoan = outstandingLoan; }

    public BigDecimal getLoanDeduction() { return loanDeduction; }
    public void setLoanDeduction(BigDecimal loanDeduction) { this.loanDeduction = loanDeduction; }

    public BigDecimal getRemainingPayout() { return remainingPayout; }
    public void setRemainingPayout(BigDecimal remainingPayout) { this.remainingPayout = remainingPayout; }

    public BigDecimal getSharesRefund() { return sharesRefund; }
    public void setSharesRefund(BigDecimal sharesRefund) { this.sharesRefund = sharesRefund; }

    public BigDecimal getTotalPayout() { return totalPayout; }
    public void setTotalPayout(BigDecimal totalPayout) { this.totalPayout = totalPayout; }

    public LocalDateTime getExitDate() { return exitDate; }
    public void setExitDate(LocalDateTime exitDate) { this.exitDate = exitDate; }

    public LocalDateTime getApprovedAt() { return approvedAt; }
    public void setApprovedAt(LocalDateTime approvedAt) { this.approvedAt = approvedAt; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    public String getApprovalNotes() { return approvalNotes; }
    public void setApprovalNotes(String approvalNotes) { this.approvalNotes = approvalNotes; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public Boolean getIsActiveGuarantor() { return isActiveGuarantor; }
    public void setIsActiveGuarantor(Boolean isActiveGuarantor) { this.isActiveGuarantor = isActiveGuarantor; }
}
