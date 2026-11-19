package com.minet.sacco.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.persistence.*;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "bulk_member_items")
public class BulkMemberItem {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne
    @JoinColumn(name = "batch_id", nullable = false)
    @JsonIgnoreProperties({"items", "memberItems", "loanItems", "disbursementItems", "uploadedBy", "approvedBy"})
    private BulkBatch batch;

    @Column(name = "row_number", nullable = false)
    private Integer rowNumber;

    @Column(name = "full_name", length = 150)
    private String fullName;

    private String firstName;
    private String lastName;
    private String email;
    private String phone;
    private String nationalId;
    private LocalDate dateOfBirth;
    private String department;
    private String employeeId;
    private String employer;
    private String bank;
    private String bankAccount;
    private String nextOfKin;
    private String nokPhone;
    private String nokRelationship;
    private String bankBranch;

    @Column(name = "date_joined")
    private LocalDate dateJoined;

    @Column(name = "opening_shares_balance")
    private java.math.BigDecimal openingSharesBalance;

    @Column(name = "opening_savings_balance")
    private java.math.BigDecimal openingSavingsBalance;

    @ManyToOne
    @JoinColumn(name = "member_id")
    @JsonIgnoreProperties({"loans", "accounts", "guarantors"})
    private Member member;

    @Column(nullable = false, length = 20)
    private String status = "PENDING";

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    @Column(name = "processed_at")
    private LocalDateTime processedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public BulkBatch getBatch() { return batch; }
    public void setBatch(BulkBatch batch) { this.batch = batch; }
    public Integer getRowNumber() { return rowNumber; }
    public void setRowNumber(Integer rowNumber) { this.rowNumber = rowNumber; }
    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }
    public String getFirstName() { return firstName; }
    public void setFirstName(String firstName) { this.firstName = firstName; }
    public String getLastName() { return lastName; }
    public void setLastName(String lastName) { this.lastName = lastName; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getNationalId() { return nationalId; }
    public void setNationalId(String nationalId) { this.nationalId = nationalId; }
    public LocalDate getDateOfBirth() { return dateOfBirth; }
    public void setDateOfBirth(LocalDate dateOfBirth) { this.dateOfBirth = dateOfBirth; }
    public String getDepartment() { return department; }
    public void setDepartment(String department) { this.department = department; }
    public String getEmployeeId() { return employeeId; }
    public void setEmployeeId(String employeeId) { this.employeeId = employeeId; }
    public String getEmployer() { return employer; }
    public void setEmployer(String employer) { this.employer = employer; }
    public String getBank() { return bank; }
    public void setBank(String bank) { this.bank = bank; }
    public String getBankAccount() { return bankAccount; }
    public void setBankAccount(String bankAccount) { this.bankAccount = bankAccount; }
    public String getNextOfKin() { return nextOfKin; }
    public void setNextOfKin(String nextOfKin) { this.nextOfKin = nextOfKin; }
    public String getNokPhone() { return nokPhone; }
    public void setNokPhone(String nokPhone) { this.nokPhone = nokPhone; }
    public String getNokRelationship() { return nokRelationship; }
    public void setNokRelationship(String nokRelationship) { this.nokRelationship = nokRelationship; }
    public String getBankBranch() { return bankBranch; }
    public void setBankBranch(String bankBranch) { this.bankBranch = bankBranch; }
    public LocalDate getDateJoined() { return dateJoined; }
    public void setDateJoined(LocalDate dateJoined) { this.dateJoined = dateJoined; }
    public java.math.BigDecimal getOpeningSharesBalance() { return openingSharesBalance; }
    public void setOpeningSharesBalance(java.math.BigDecimal openingSharesBalance) { this.openingSharesBalance = openingSharesBalance; }
    public java.math.BigDecimal getOpeningSavingsBalance() { return openingSavingsBalance; }
    public void setOpeningSavingsBalance(java.math.BigDecimal openingSavingsBalance) { this.openingSavingsBalance = openingSavingsBalance; }
    public Member getMember() { return member; }
    public void setMember(Member member) { this.member = member; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    /** JSON written when the row is processed: what it created or changed, so a reversal is exact. */
    @Column(name = "reversal_snapshot", columnDefinition = "TEXT")
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String reversalSnapshot;

    public String getReversalSnapshot() { return reversalSnapshot; }
    public void setReversalSnapshot(String reversalSnapshot) { this.reversalSnapshot = reversalSnapshot; }

    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getProcessedAt() { return processedAt; }
    public void setProcessedAt(LocalDateTime processedAt) { this.processedAt = processedAt; }
}
