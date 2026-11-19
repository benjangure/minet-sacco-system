package com.minet.sacco.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Money received on a loan beyond what was owed. Held as a liability to the member until the treasurer
 * refunds it (default) or moves it to the member's savings at their request.
 */
@Entity
@Table(name = "loan_overpayments")
public class LoanOverpayment {

    public static final String HELD = "HELD";
    public static final String REFUNDED = "REFUNDED";
    public static final String MOVED_TO_SAVINGS = "MOVED_TO_SAVINGS";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "loan_id")
    private Long loanId;

    @Column(name = "loan_number", length = 50)
    private String loanNumber;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 20)
    private String status = HELD;

    @Column(nullable = false, length = 30)
    private String source = "REPAYMENT";

    @Column(length = 500)
    private String note;

    @Column(name = "received_date", nullable = false)
    private LocalDate receivedDate;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "settled_by")
    private Long settledBy;

    @Column(name = "settled_at")
    private LocalDateTime settledAt;

    @Column(name = "settlement_note", length = 500)
    private String settlementNote;

    @Column(name = "savings_transaction_id")
    private Long savingsTransactionId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getMemberId() { return memberId; }
    public void setMemberId(Long memberId) { this.memberId = memberId; }
    public Long getLoanId() { return loanId; }
    public void setLoanId(Long loanId) { this.loanId = loanId; }
    public String getLoanNumber() { return loanNumber; }
    public void setLoanNumber(String loanNumber) { this.loanNumber = loanNumber; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
    public LocalDate getReceivedDate() { return receivedDate; }
    public void setReceivedDate(LocalDate receivedDate) { this.receivedDate = receivedDate; }
    public Long getCreatedBy() { return createdBy; }
    public void setCreatedBy(Long createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public Long getSettledBy() { return settledBy; }
    public void setSettledBy(Long settledBy) { this.settledBy = settledBy; }
    public LocalDateTime getSettledAt() { return settledAt; }
    public void setSettledAt(LocalDateTime settledAt) { this.settledAt = settledAt; }
    public String getSettlementNote() { return settlementNote; }
    public void setSettlementNote(String settlementNote) { this.settlementNote = settlementNote; }
    public Long getSavingsTransactionId() { return savingsTransactionId; }
    public void setSavingsTransactionId(Long savingsTransactionId) { this.savingsTransactionId = savingsTransactionId; }
}
