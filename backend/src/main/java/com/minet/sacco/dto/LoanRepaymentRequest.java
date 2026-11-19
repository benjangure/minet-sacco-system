package com.minet.sacco.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

public class LoanRepaymentRequest {

    @NotNull
    private Long loanId;

    @NotNull
    @DecimalMin(value = "0.01")
    private BigDecimal amount;

    private BigDecimal principalAmount;

    private BigDecimal interestAmount;

    private String paymentMethod; // MPESA, BANK_TRANSFER, CASH

    private String transactionReference;

    /** Optional: the day the repayment was really made. Blank means today. */
    private java.time.LocalDate paymentDate;

    /**
     * When the amount is more than the loan still owes: false (default) refuses it; true repays the loan in full
     * and holds the excess for the member as an overpayment (to be refunded, or moved to savings on request).
     */
    private Boolean allowOverpayment;

    public Boolean getAllowOverpayment() { return allowOverpayment; }
    public void setAllowOverpayment(Boolean allowOverpayment) { this.allowOverpayment = allowOverpayment; }

    public java.time.LocalDate getPaymentDate() { return paymentDate; }
    public void setPaymentDate(java.time.LocalDate paymentDate) { this.paymentDate = paymentDate; }

    // Getters and Setters
    public Long getLoanId() { return loanId; }
    public void setLoanId(Long loanId) { this.loanId = loanId; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public BigDecimal getPrincipalAmount() { return principalAmount; }
    public void setPrincipalAmount(BigDecimal principalAmount) { this.principalAmount = principalAmount; }

    public BigDecimal getInterestAmount() { return interestAmount; }
    public void setInterestAmount(BigDecimal interestAmount) { this.interestAmount = interestAmount; }

    public String getPaymentMethod() { return paymentMethod; }
    public void setPaymentMethod(String paymentMethod) { this.paymentMethod = paymentMethod; }

    public String getTransactionReference() { return transactionReference; }
    public void setTransactionReference(String transactionReference) { this.transactionReference = transactionReference; }
}
