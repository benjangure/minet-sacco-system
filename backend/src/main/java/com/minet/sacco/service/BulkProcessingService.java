package com.minet.sacco.service;

import com.minet.sacco.dto.DepositRequest;
import com.minet.sacco.entity.*;
import com.minet.sacco.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.Optional;

@Service
public class BulkProcessingService {

    @Autowired
    private BulkBatchRepository bulkBatchRepository;

    @Autowired
    private BulkTransactionItemRepository bulkTransactionItemRepository;

    @Autowired
    private BulkMemberItemRepository bulkMemberItemRepository;

    @Autowired
    private BulkLoanItemRepository bulkLoanItemRepository;

    @Autowired
    private BulkDisbursementItemRepository bulkDisbursementItemRepository;

    @Autowired
    private ExcelParserService excelParserService;

    @Autowired
    private BulkValidationService bulkValidationService;

    @Autowired
    private AccountService accountService;

    @Autowired
    private AuditService auditService;

    @Autowired
    private LoanProductRepository loanProductRepository;

    @Autowired
    private GuarantorRepository guarantorRepository;

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private LoanRepository loanRepository;

    @Autowired
    private LoanRepaymentRepository loanRepaymentRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;
    
    @Autowired
    private EmailService emailService;
    
    @Autowired
    private MemberCredentialRepository memberCredentialRepository;

    @Autowired
    private MemberCredentialService memberCredentialService;

    @Autowired
    private BulkLoanDataUpdateItemRepository bulkLoanDataUpdateItemRepository;

    @Autowired
    private LoanService loanService;

    @Autowired
    private BatchRollbackService batchRollbackService;

    @Autowired
    private BulkBatchReversalService batchReversalService;

    @Autowired
    private LoanOverpaymentService loanOverpaymentService;

    public BulkBatch parseAndValidate(MultipartFile file, String batchType, User uploader) throws IOException {
        validateFile(file);
        String batchNumber = generateBatchNumber(batchType);

        BulkBatch batch = new BulkBatch();
        batch.setBatchNumber(batchNumber);
        batch.setBatchType(batchType);
        batch.setFileName(file.getOriginalFilename());
        batch.setUploadedBy(uploader);

        switch (batchType) {
            case "MONTHLY_CONTRIBUTIONS":
                return parseMonthlyContributions(file, batch);
            case "MEMBER_REGISTRATION":
                return parseMemberRegistration(file, batch);
            case "LOAN_APPLICATIONS":
                return parseLoanApplications(file, batch);
            case "LOAN_DISBURSEMENTS":
                return parseLoanDisbursements(file, batch);
            case "LOAN_DATA_UPDATE":
                return parseLoanDataUpdates(file, batch);
            default:
                throw new RuntimeException("Unknown batch type: " + batchType);
        }
    }

    private BulkBatch parseMonthlyContributions(MultipartFile file, BulkBatch batch) throws IOException {
        List<BulkTransactionItem> items = excelParserService.parseMonthlyContributions(file);
        if (items.isEmpty()) {
            throw new RuntimeException("No usable rows were found in the file. Use the Monthly Contributions template "
                    + "(Employee ID in the first column). To load opening balances for members, use Member Registration.");
        }
        List<String> allErrors = bulkValidationService.validateBatch(items);
        
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (int i = 0; i < items.size(); i++) {
            BulkTransactionItem item = items.get(i);
            item.setRowNumber(i + 2);
            totalAmount = totalAmount.add(item.getSavingsAmount() != null ? item.getSavingsAmount() : BigDecimal.ZERO)
                                   .add(item.getSharesAmount() != null ? item.getSharesAmount() : BigDecimal.ZERO)
                                   .add(item.getLoanRepaymentAmount() != null ? item.getLoanRepaymentAmount() : BigDecimal.ZERO)
                                   .add(item.getBenevolentFundAmount() != null ? item.getBenevolentFundAmount() : BigDecimal.ZERO)
                                   .add(item.getDevelopmentFundAmount() != null ? item.getDevelopmentFundAmount() : BigDecimal.ZERO)
                                   .add(item.getSchoolFeesAmount() != null ? item.getSchoolFeesAmount() : BigDecimal.ZERO)
                                   .add(item.getHolidayFundAmount() != null ? item.getHolidayFundAmount() : BigDecimal.ZERO)
                                   .add(item.getEmergencyFundAmount() != null ? item.getEmergencyFundAmount() : BigDecimal.ZERO);
        }

        final BigDecimal finalTotalAmount = totalAmount;
        final List<BulkTransactionItem> finalItems = items;

        // Save batch and items in their own transaction
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        BulkBatch savedBatch = txTemplate.execute(status -> {
            batch.setTotalRecords(finalItems.size());
            batch.setTotalAmount(finalTotalAmount);
            // Auto-approve monthly contributions - no manual approval needed
            batch.setStatus("APPROVED");
            batch.setApprovedBy(batch.getUploadedBy());
            batch.setApprovedAt(LocalDateTime.now());
            BulkBatch b = bulkBatchRepository.save(batch);
            for (BulkTransactionItem item : finalItems) {
                item.setBatch(b);
                bulkTransactionItemRepository.save(item);
            }
            return b;
        });

        // Process each item in its own independent transaction
        processMonthlyContributions(savedBatch);

        auditService.logAction(savedBatch.getUploadedBy(), "BULK_UPLOAD", "BulkBatch", savedBatch.getId(),
            "Uploaded bulk batch: " + savedBatch.getBatchNumber() + " with " + items.size() + " records", null, null);

        return savedBatch;
    }

    @Transactional
    private BulkBatch parseMemberRegistration(MultipartFile file, BulkBatch batch) throws IOException {
        List<BulkMemberItem> items = excelParserService.parseMemberRegistration(file);
        if (items.isEmpty()) {
            throw new RuntimeException("No usable rows were found in the file. Each row needs a Full Name (new member) "
                    + "or an Employee ID (existing member). Use the first sheet of the Member Registration template.");
        }
        List<String> allErrors = bulkValidationService.validateMemberBatch(items);

        // Fail fast if there are validation errors — prevents silent transaction rollback
        if (!allErrors.isEmpty()) {
            throw new RuntimeException(String.join("; ", allErrors));
        }

        // Calculate total amount = sum of all opening savings + opening shares balances
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (BulkMemberItem item : items) {
            if (item.getOpeningSavingsBalance() != null) {
                totalAmount = totalAmount.add(item.getOpeningSavingsBalance());
            }
            if (item.getOpeningSharesBalance() != null) {
                totalAmount = totalAmount.add(item.getOpeningSharesBalance());
            } else {
                // Default shares is 3000 if not provided
                totalAmount = totalAmount.add(new BigDecimal("3000.00"));
            }
        }

        batch.setTotalRecords(items.size());
        batch.setTotalAmount(totalAmount);
        
        // For member registration, auto-approve and process immediately (no approval needed)
        batch.setStatus("APPROVED");
        batch.setApprovedBy(batch.getUploadedBy());
        batch.setApprovedAt(LocalDateTime.now());
        batch = bulkBatchRepository.save(batch);

        for (int i = 0; i < items.size(); i++) {
            BulkMemberItem item = items.get(i);
            item.setRowNumber(i + 2);
            item.setBatch(batch);
            bulkMemberItemRepository.save(item);
        }

        auditService.logAction(batch.getUploadedBy(), "BULK_UPLOAD", "BulkBatch", batch.getId(),
            "Uploaded member registration batch: " + batch.getBatchNumber() + " with " + items.size() + " records. Total opening balances: KES " + totalAmount, null, null);

        // Auto-process member registration immediately
        processApprovedBatch(batch);

        return batch;
    }

    @Transactional
    private BulkBatch parseLoanApplications(MultipartFile file, BulkBatch batch) throws IOException {
        List<BulkLoanItem> items = excelParserService.parseLoanApplications(file);
        
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (BulkLoanItem item : items) {
            if (item.getAmount() != null) {
                totalAmount = totalAmount.add(item.getAmount());
            }
            
            // Calculate loan repayment details
            if (item.getAmount() != null && item.getTermMonths() != null) {
                // Get the loan product to get interest rate
                LoanProduct product = loanProductRepository.findByName(item.getLoanProductName()).orElse(null);
                if (product != null) {
                    BigDecimal principal = item.getAmount();
                    BigDecimal annualRate = product.getInterestRate();
                    Integer termMonths = item.getTermMonths();
                    
                    // Simple interest calculation: Interest = Principal * Rate * Time
                    BigDecimal rate = annualRate.divide(BigDecimal.valueOf(100), 4, java.math.RoundingMode.HALF_UP);
                    BigDecimal timeInYears = BigDecimal.valueOf(termMonths).divide(BigDecimal.valueOf(12), 4, java.math.RoundingMode.HALF_UP);
                    BigDecimal totalInterest = principal.multiply(rate).multiply(timeInYears).setScale(2, java.math.RoundingMode.HALF_UP);
                    BigDecimal totalRepayable = principal.add(totalInterest);
                    BigDecimal monthlyRepayment = totalRepayable.divide(BigDecimal.valueOf(termMonths), 2, java.math.RoundingMode.HALF_UP);
                    
                    item.setTotalInterest(totalInterest);
                    item.setTotalRepayable(totalRepayable);
                    item.setMonthlyRepayment(monthlyRepayment);
                }
            }
        }

        batch.setTotalRecords(items.size());
        batch.setTotalAmount(totalAmount);
        // Auto-approve loan applications - no manual approval needed
        batch.setStatus("APPROVED");
        batch.setApprovedBy(batch.getUploadedBy());
        batch.setApprovedAt(LocalDateTime.now());
        batch = bulkBatchRepository.save(batch);

        for (BulkLoanItem item : items) {
            item.setBatch(batch);
            bulkLoanItemRepository.save(item);
        }

        auditService.logAction(batch.getUploadedBy(), "BULK_UPLOAD", "BulkBatch", batch.getId(),
            "Uploaded loan applications batch: " + batch.getBatchNumber() + " with " + items.size() + " records", null, null);

        // Auto-process loan applications immediately
        processApprovedBatch(batch);

        return batch;
    }

    @Transactional
    private BulkBatch parseLoanDisbursements(MultipartFile file, BulkBatch batch) throws IOException {
        List<BulkDisbursementItem> items = excelParserService.parseLoanDisbursements(file);
        
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (BulkDisbursementItem item : items) {
            if (item.getDisbursementAmount() != null) {
                totalAmount = totalAmount.add(item.getDisbursementAmount());
            }
        }

        batch.setTotalRecords(items.size());
        batch.setTotalAmount(totalAmount);
        // Auto-approve loan disbursements - no manual approval needed
        batch.setStatus("APPROVED");
        batch.setApprovedBy(batch.getUploadedBy());
        batch.setApprovedAt(LocalDateTime.now());
        batch = bulkBatchRepository.save(batch);

        for (BulkDisbursementItem item : items) {
            item.setBatch(batch);
            bulkDisbursementItemRepository.save(item);
        }

        auditService.logAction(batch.getUploadedBy(), "BULK_UPLOAD", "BulkBatch", batch.getId(),
            "Uploaded loan disbursements batch: " + batch.getBatchNumber() + " with " + items.size() + " records", null, null);

        // Auto-process loan disbursements immediately
        processApprovedBatch(batch);

        return batch;
    }

    /**
     * Phase A: Low-risk field editing - Bulk Loan Data Update
     * Parse and validate loan data updates from file.
     * Template: Employee ID, Loan Number, and optional Phase A fields.
     */
    @Transactional
    private BulkBatch parseLoanDataUpdates(MultipartFile file, BulkBatch batch) throws IOException {
        List<com.minet.sacco.entity.BulkLoanDataUpdateItem> items = excelParserService.parseLoanDataUpdates(file);
        
        batch.setTotalRecords(items.size());
        batch.setTotalAmount(BigDecimal.ZERO); // No amount for field updates
        batch.setStatus("PROCESSING");
        batch = bulkBatchRepository.save(batch);

        for (com.minet.sacco.entity.BulkLoanDataUpdateItem item : items) {
            item.setBatch(batch);
            bulkLoanDataUpdateItemRepository.save(item);
        }

        auditService.logAction(batch.getUploadedBy(), "BULK_UPLOAD", "BulkBatch", batch.getId(),
            "Uploaded loan data update batch (Phase A): " + batch.getBatchNumber() + " with " + items.size() + " records", null, null);

        // Process immediately
        processLoanDataUpdates(batch);

        return batch;
    }

    private void validateFile(MultipartFile file) {
        if (file.isEmpty()) {
            throw new RuntimeException("File is empty");
        }

        String filename = file.getOriginalFilename();
        
        if (filename == null || (!filename.endsWith(".xlsx") && !filename.endsWith(".xls") && !filename.endsWith(".csv"))) {
            throw new RuntimeException("Only Excel (.xlsx, .xls) and CSV files are allowed");
        }

        if (file.getSize() > 5 * 1024 * 1024) {
            throw new RuntimeException("File size must not exceed 5MB");
        }
    }

    private String generateBatchNumber(String batchType) {
        String prefix = "BATCH-" + batchType.substring(0, 3).toUpperCase() + "-";
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        String randomPart = String.format("%04d", (int)(Math.random() * 10000));
        return prefix + timestamp + "-" + randomPart;
    }

    private String generateMemberNumber() {
        String year = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy"));
        String prefix = "M-" + year + "-";
        
        // Find all members created in current year
        List<Member> yearMembers = memberRepository.findAll().stream()
            .filter(m -> m.getMemberNumber() != null && m.getMemberNumber().startsWith(prefix))
            .toList();
        
        // Get the highest sequence number
        int maxSequence = yearMembers.stream()
            .map(m -> {
                String[] parts = m.getMemberNumber().split("-");
                try {
                    return Integer.parseInt(parts[2]);
                } catch (Exception e) {
                    return 0;
                }
            })
            .max(Integer::compare)
            .orElse(0);
        
        // Generate next member number
        int nextSequence = maxSequence + 1;
        return prefix + String.format("%03d", nextSequence);
    }

    public BulkBatch getBatchById(Long id) {
        return bulkBatchRepository.findById(id)
            .orElseThrow(() -> new RuntimeException("Batch not found"));
    }

    public List<BulkBatch> getAllBatches() {
        return bulkBatchRepository.findAll();
    }

    public List<BulkBatch> getBatchesByStatus(String status) {
        return bulkBatchRepository.findByStatus(status);
    }

    public List<BulkTransactionItem> getBatchItems(Long batchId) {
        return bulkTransactionItemRepository.findByBatch_Id(batchId);
    }

    public List<BulkMemberItem> getBatchMemberItems(Long batchId) {
        return bulkMemberItemRepository.findByBatch_Id(batchId);
    }

    public List<BulkLoanItem> getBatchLoanItems(Long batchId) {
        return bulkLoanItemRepository.findByBatch_Id(batchId);
    }

    public List<BulkDisbursementItem> getBatchDisbursementItems(Long batchId) {
        return bulkDisbursementItemRepository.findByBatch_Id(batchId);
    }

    /**
     * Get bulk loan data update items for a specific batch
     */
    public List<com.minet.sacco.entity.BulkLoanDataUpdateItem> getBatchLoanDataUpdateItems(Long batchId) {
        BulkBatch batch = bulkBatchRepository.findById(batchId).orElse(null);
        if (batch == null) return new ArrayList<>();
        return bulkLoanDataUpdateItemRepository.findByBatch(batch);
    }

    /**
     * Get all approved loan items ready for disbursement
     */
    public List<BulkLoanItem> getApprovedLoanItems() {
        return bulkLoanItemRepository.findByStatus("APPROVED");
    }

    /**
     * Get approved loan items for a specific batch
     */
    public List<BulkLoanItem> getApprovedLoanItemsByBatch(Long batchId) {
        List<BulkLoanItem> items = bulkLoanItemRepository.findByBatch_Id(batchId);
        return items.stream()
            .filter(item -> "APPROVED".equals(item.getStatus()))
            .collect(java.util.stream.Collectors.toList());
    }

    @Transactional
    public BulkBatch approveBatch(Long batchId, User approver) {
        BulkBatch batch = getBatchById(batchId);
        
        // Validation
        if (!batch.getStatus().equals("PENDING")) {
            throw new RuntimeException("Only PENDING batches can be approved");
        }
        
        // Maker-Checker rule: Allow self-approval for routine MONTHLY_CONTRIBUTIONS
        // For other batch types (loans, member registration), enforce maker-checker
        if (!batch.getBatchType().equals("MONTHLY_CONTRIBUTIONS") && 
            batch.getUploadedBy().getId().equals(approver.getId())) {
            throw new RuntimeException("Cannot approve your own batch (Maker-Checker rule)");
        }

        // Update batch
        batch.setStatus("APPROVED");
        batch.setApprovedBy(approver);
        batch.setApprovedAt(LocalDateTime.now());
        batch = bulkBatchRepository.save(batch);

        // Audit log
        auditService.logAction(approver, "BULK_APPROVE", "BulkBatch", batch.getId(),
            "Approved bulk batch: " + batch.getBatchNumber(), null, null);

        // Process asynchronously
        processApprovedBatch(batch);

        return batch;
    }

    @Async
    public void processApprovedBatch(BulkBatch batch) {
        batch.setStatus("PROCESSING");
        batch.setProcessedAt(LocalDateTime.now());
        bulkBatchRepository.save(batch);

        switch (batch.getBatchType()) {
            case "MONTHLY_CONTRIBUTIONS":
                processMonthlyContributions(batch);
                break;
            case "MEMBER_REGISTRATION":
                processMemberRegistration(batch);
                break;
            case "LOAN_APPLICATIONS":
                processLoanApplications(batch);
                break;
            case "LOAN_DISBURSEMENTS":
                processLoanDisbursements(batch);
                break;
        }
    }

    @Transactional
    private void processMonthlyContributions(BulkBatch batch) {
        List<BulkTransactionItem> items = bulkTransactionItemRepository.findByBatch_Id(batch.getId());
        int successCount = 0;
        int failedCount = 0;

        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        txTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        for (BulkTransactionItem item : items) {
            try {
                txTemplate.execute(status -> {
                    processTransactionItem(item);
                    // Save the item INSIDE the same transaction where foreign keys were created
                    item.setStatus("SUCCESS");
                    item.setProcessedAt(LocalDateTime.now());
                    bulkTransactionItemRepository.save(item);
                    return null;
                });
                successCount++;
            } catch (Exception e) {
                item.setStatus("FAILED");
                item.setErrorMessage(e.getMessage());
                item.setProcessedAt(LocalDateTime.now());
                failedCount++;
                // Save the failed status outside transaction (no foreign keys set on failure)
                try {
                    bulkTransactionItemRepository.save(item);
                } catch (Exception saveException) {
                    item.setErrorMessage("Failed to persist item status: " + saveException.getMessage());
                }
            }
        }

        batch.setSuccessfulRecords(successCount);
        batch.setFailedRecords(failedCount);
        if (successCount > 0 && failedCount > 0) {
            batch.setStatus("PARTIALLY_COMPLETED");
        } else if (failedCount > 0) {
            batch.setStatus("FAILED");
        } else {
            batch.setStatus("COMPLETED");
        }
        bulkBatchRepository.save(batch);
    }

    @Transactional
    private void processMemberRegistration(BulkBatch batch) {
        List<BulkMemberItem> items = bulkMemberItemRepository.findByBatch_Id(batch.getId());
        int successCount = 0;
        int failedCount = 0;

        for (BulkMemberItem item : items) {
            try {
                processMemberItem(item);
                item.setStatus("SUCCESS");
                item.setProcessedAt(LocalDateTime.now());
                successCount++;
            } catch (Exception e) {
                item.setStatus("FAILED");
                item.setErrorMessage(e.getMessage());
                item.setProcessedAt(LocalDateTime.now());
                failedCount++;
            }
            bulkMemberItemRepository.save(item);
        }

        batch.setSuccessfulRecords(successCount);
        batch.setFailedRecords(failedCount);
        batch.setStatus("COMPLETED");
        bulkBatchRepository.save(batch);
    }

    @Transactional
    private void processLoanApplications(BulkBatch batch) {
        List<BulkLoanItem> items = bulkLoanItemRepository.findByBatch_Id(batch.getId());
        int successCount = 0;
        int failedCount = 0;

        for (BulkLoanItem item : items) {
            try {
                processLoanItem(item);
                item.setStatus("SUCCESS");
                item.setProcessedAt(LocalDateTime.now());
                successCount++;
            } catch (Exception e) {
                item.setStatus("FAILED");
                item.setErrorMessage(e.getMessage());
                item.setProcessedAt(LocalDateTime.now());
                failedCount++;
            }
            bulkLoanItemRepository.save(item);
        }

        batch.setSuccessfulRecords(successCount);
        batch.setFailedRecords(failedCount);
        batch.setStatus("COMPLETED");
        bulkBatchRepository.save(batch);
    }

    /**
     * One contribution column of a bulk row. Positive = deposit into that account. Negative = a deduction from the
     * member's SAVINGS (which may take the balance below zero). Zero / blank = nothing.
     */
    private Transaction applyContribution(Member member, String accountType, String label, BigDecimal amount,
                                          BulkTransactionItem item, User by) {
        if (amount == null || amount.signum() == 0) return null;
        String batchNumber = item.getBatch().getBatchNumber();
        if (amount.signum() > 0) {
            DepositRequest depositRequest = new DepositRequest();
            depositRequest.setMemberId(member.getId());
            depositRequest.setAmount(amount);
            depositRequest.setAccountType(accountType);
            depositRequest.setDescription("Bulk contribution - " + batchNumber);
            depositRequest.setTransactionDate(item.getTransactionDate());
            return accountService.deposit(depositRequest, by);
        }
        return accountService.deductFromSavings(member.getId(), amount.abs(),
                "Bulk contribution adjustment (negative " + label + ") - " + batchNumber, item.getTransactionDate(), by);
    }

    private void processTransactionItem(BulkTransactionItem item) {
        // Look up member by Member Number (stored in memberNumber field from Excel parser)
        Member member = memberRepository.findByMemberNumber(item.getMemberNumber())
            .orElseThrow(() -> new RuntimeException("Member not found with Member Number: " + item.getMemberNumber()));

        System.out.println("[BULK_ITEM] Member=" + item.getMemberNumber() 
            + " | Savings=" + item.getSavingsAmount()
            + " | LoanRepayment=" + item.getLoanRepaymentAmount()
            + " | LoanNumber=" + item.getLoanNumber());

        User systemUser = item.getBatch().getApprovedBy() != null
            ? item.getBatch().getApprovedBy()
            : item.getBatch().getUploadedBy();
        if (systemUser == null) {
            throw new RuntimeException("No system user available to process bulk item");
        }

        // Increment consecutive months counter for this member
        Integer currentMonths = member.getConsecutiveMonthsCounter() != null ? member.getConsecutiveMonthsCounter() : 0;
        member.setConsecutiveMonthsCounter(currentMonths + 1);
        memberRepository.save(member);

        // Each contribution column: a positive amount is a deposit; a NEGATIVE one is a deduction from the member's savings
        item.setSavingsTransaction(applyContribution(member, "SAVINGS", "savings", item.getSavingsAmount(), item, systemUser));
        item.setSharesTransaction(applyContribution(member, "SHARES", "shares", item.getSharesAmount(), item, systemUser));
        item.setBenevolentFundTransaction(applyContribution(member, "BENEVOLENT_FUND", "benevolent fund", item.getBenevolentFundAmount(), item, systemUser));
        item.setDevelopmentFundTransaction(applyContribution(member, "DEVELOPMENT_FUND", "development fund", item.getDevelopmentFundAmount(), item, systemUser));
        item.setSchoolFeesTransaction(applyContribution(member, "SCHOOL_FEES", "school fees", item.getSchoolFeesAmount(), item, systemUser));
        item.setHolidayFundTransaction(applyContribution(member, "HOLIDAY_FUND", "holiday fund", item.getHolidayFundAmount(), item, systemUser));
        item.setEmergencyFundTransaction(applyContribution(member, "EMERGENCY_FUND", "emergency fund", item.getEmergencyFundAmount(), item, systemUser));

        if (item.getLoanRepaymentAmount() != null && item.getLoanRepaymentAmount().compareTo(BigDecimal.ZERO) > 0) {
            Loan loan = null;
            
            // Try to find loan by loan number if provided
            if (item.getLoanNumber() != null && !item.getLoanNumber().isEmpty()) {
                loan = loanRepository.findByLoanNumber(item.getLoanNumber())
                    .orElseThrow(() -> new RuntimeException("Loan not found: " + item.getLoanNumber()));
            } else {
                // Auto-match: Find member's single disbursed loan
                List<Loan> disbursedLoans = loanRepository.findByMemberIdAndStatus(
                    member.getId(), 
                    Loan.Status.DISBURSED
                );
                
                if (disbursedLoans.isEmpty()) {
                    throw new RuntimeException("No disbursed loan found for member - loan number required");
                } else if (disbursedLoans.size() > 1) {
                    throw new RuntimeException("Member has multiple disbursed loans - loan number required to identify which loan to repay");
                } else {
                    // Exactly 1 disbursed loan - auto-match it
                    loan = disbursedLoans.get(0);
                    System.out.println("[AUTO_MATCH] Member " + member.getMemberNumber() 
                        + " has single disbursed loan " + loan.getLoanNumber() 
                        + " - auto-matching repayment");
                }
            }
            
            // Validate loan belongs to this member
            if (!loan.getMember().getId().equals(member.getId())) {
                throw new RuntimeException("Loan does not belong to this member");
            }
            
            // A deduction that arrives AFTER the loan is already repaid is money the sacco holds for the member:
            // it is recorded as an overpayment (refunded by default, or moved to savings on request), not rejected.
            if (loan.getStatus() == Loan.Status.REPAID
                    || (loan.getOutstandingBalance() != null && loan.getOutstandingBalance().compareTo(BigDecimal.ZERO) <= 0
                        && loan.getStatus() == Loan.Status.DISBURSED)) {
                BigDecimal whole = item.getLoanRepaymentAmount().setScale(2, java.math.RoundingMode.HALF_UP);
                LoanOverpayment held = loanOverpaymentService.hold(member, loan, whole, item.getTransactionDate(), "BULK_UPLOAD",
                        "Deduction received after the loan was already repaid (" + item.getBatch().getBatchNumber() + ")", systemUser, false);
                Map<String, Object> onlyOverpayment = new LinkedHashMap<>();
                onlyOverpayment.put("overpaymentId", held.getId());
                item.setReversalSnapshot(toJson(onlyOverpayment));
                item.setErrorMessage("Loan " + loan.getLoanNumber() + " was already repaid: KES " + whole + " is held as an overpayment for the member.");
                return; // the repayment is the last step of a row
            }

            // Validate loan is in disbursed status
            if (loan.getStatus() != Loan.Status.DISBURSED) {
                throw new RuntimeException("Loan is not in disbursed status");
            }

            // More than the loan still owes is no longer an error: the loan is repaid in full and the extra is held
            // for the member as an overpayment (see LoanService.makeRepayment).
            BigDecimal repaymentRounded = item.getLoanRepaymentAmount().setScale(2, java.math.RoundingMode.HALF_UP);

            // Use the rounded repayment amount to avoid precision issues downstream
            item.setLoanRepaymentAmount(repaymentRounded);
            
            // Use LoanService.makeRepayment to ensure proper guarantee tracking and notifications
            com.minet.sacco.dto.LoanRepaymentRequest repaymentRequest = new com.minet.sacco.dto.LoanRepaymentRequest();
            repaymentRequest.setLoanId(loan.getId());
            repaymentRequest.setAmount(item.getLoanRepaymentAmount());
            repaymentRequest.setPrincipalAmount(item.getLoanRepaymentPrincipalAmount());
            repaymentRequest.setInterestAmount(item.getLoanRepaymentInterestAmount());
            repaymentRequest.setPaymentDate(item.getTransactionDate());
            repaymentRequest.setAllowOverpayment(true);

            // Set payment method from bulk item (defaults to SALARY_DEDUCTION)
            repaymentRequest.setPaymentMethod(item.getLoanRepaymentPaymentMethod());
            
            // Set reference number — prefer explicit reference column if provided,
            // otherwise fall back to the loan number itself since it's the most
            // meaningful identifier available for this repayment
            if (item.getLoanRepaymentReferenceNumber() != null && !item.getLoanRepaymentReferenceNumber().trim().isEmpty()) {
                repaymentRequest.setTransactionReference(item.getLoanRepaymentReferenceNumber());
            } else if (item.getLoanNumber() != null && !item.getLoanNumber().trim().isEmpty()) {
                repaymentRequest.setTransactionReference(item.getLoanNumber());
            }
            
            System.out.println("[BULK_REPAYMENT_REQUEST] Payment Method: " + repaymentRequest.getPaymentMethod() 
                + " | Reference: " + repaymentRequest.getTransactionReference());
            
            // Get outstanding balance BEFORE repayment for accurate notification
            BigDecimal outstandingBefore = loan.getOutstandingBalance();
            
            // Record the loan and its guarantees exactly as they are now, so the repayment can be undone to the cent
            Map<String, Object> repaymentSnapshot = new LinkedHashMap<>();
            repaymentSnapshot.put("loanId", loan.getId());
            repaymentSnapshot.put("loanBefore", loanState(loan));
            repaymentSnapshot.put("guaranteesBefore", guaranteeState(loan));
            Long savingsAccountId = accountRepository
                    .findByMemberIdAndAccountType(member.getId(), Account.AccountType.SAVINGS)
                    .map(Account::getId).orElse(null);
            long lastTxBefore = savingsAccountId == null ? 0L
                    : transactionRepository.findTopByAccountIdOrderByIdDesc(savingsAccountId).map(Transaction::getId).orElse(0L);

            LoanRepayment repayment = loanService.makeRepayment(repaymentRequest, systemUser);
            item.setLoanRepayment(repayment);

            // The ledger rows the repayment created (repayment + interest) - removed again on reversal
            List<Long> repaymentTxIds = new ArrayList<>();
            if (savingsAccountId != null) {
                for (Transaction t : transactionRepository.findByAccountIdAndIdGreaterThan(savingsAccountId, lastTxBefore)) {
                    if (t.getTransactionType() == Transaction.TransactionType.LOAN_REPAYMENT
                            || t.getTransactionType() == Transaction.TransactionType.INTEREST) {
                        repaymentTxIds.add(t.getId());
                    }
                }
            }
            repaymentSnapshot.put("transactionIds", repaymentTxIds);

            // Refresh loan to get updated status and balance
            Loan updatedLoan = loanRepository.findById(loan.getId()).orElse(loan);
            repaymentSnapshot.put("loanAfter", loanState(updatedLoan));
            if (repayment.getOverpaymentId() != null) {
                // the deduction was more than the loan owed: the extra is held for the member (undone with the upload)
                repaymentSnapshot.put("overpaymentId", repayment.getOverpaymentId());
                item.setErrorMessage("KES " + repayment.getOverpaymentHeld() + " more than the loan owed is held as an overpayment for the member.");
            }
            item.setReversalSnapshot(toJson(repaymentSnapshot));
            
            // Use the actual outstanding balance from the loan (already updated by makeRepayment)
            // Do NOT recalculate from original amount - that would throw away pre-migration history
            BigDecimal outstandingAfter = updatedLoan.getOutstandingBalance() != null ? 
                updatedLoan.getOutstandingBalance() : BigDecimal.ZERO;
            
            boolean isFullyRepaid = updatedLoan.getStatus() == Loan.Status.REPAID && 
                                   outstandingAfter.compareTo(BigDecimal.ZERO) <= 0;
            
            System.out.println("[BULK_REPAYMENT] Loan " + loan.getLoanNumber() 
                + " | Amount: " + item.getLoanRepaymentAmount()
                + " | Outstanding before: " + outstandingBefore
                + " | Outstanding after: " + outstandingAfter
                + " | Fully repaid: " + isFullyRepaid);
            
            // Send notification to member about repayment
            Optional<User> memberUserOpt = userService.getUserByMemberId(member.getId());
            if (memberUserOpt.isPresent()) {
                String message;
                if (isFullyRepaid) {
                    message = String.format(
                        "Congratulations %s! You have successfully repaid your loan in full. Your guarantee has been released and your savings are now unfrozen.",
                        member.getFirstName()
                    );
                } else {
                    message = String.format(
                        "Hi %s, your loan repayment of KES %,.2f has been processed. Outstanding balance: KES %,.2f",
                        member.getFirstName(),
                        item.getLoanRepaymentAmount(),
                        outstandingAfter
                    );
                }
                notificationService.notifyUser(
                    memberUserOpt.get().getId(),
                    message,
                    isFullyRepaid ? "LOAN_FULLY_REPAID" : "LOAN_REPAYMENT_PROCESSED",
                    loan.getId(),
                    member.getId(),
                    "LOAN_REPAYMENT"
                );
            }
            
            // Send notification to processor (treasurer) about successful processing
            String processorMessage = String.format(
                "Successfully processed loan repayment of KES %,.2f for member %s (Loan: %s)",
                item.getLoanRepaymentAmount(),
                member.getMemberNumber(),
                loan.getLoanNumber()
            );
            notificationService.notifyUser(
                systemUser.getId(),
                processorMessage,
                "BULK_REPAYMENT_PROCESSED",
                loan.getId(),
                member.getId(),
                "BULK_PROCESSING"
            );
        }
    }

    @Transactional
    private void processMemberItem(BulkMemberItem item) {
        // Check if member already exists by employee ID (for update scenario)
        Member member = null;
        boolean isUpdate = false;
        // Everything this row creates or changes is written here so the whole upload can be reversed exactly.
        Map<String, Object> reversal = new LinkedHashMap<>();

        if (item.getEmployeeId() != null && !item.getEmployeeId().isBlank()) {
            Optional<Member> existingMember = memberRepository.findByEmployeeId(item.getEmployeeId());
            if (existingMember.isPresent()) {
                // Member exists - UPDATE scenario
                member = existingMember.get();
                isUpdate = true;
                reversal.put("created", false);
                reversal.put("previous", memberProfile(member));
            }
        }
        
        // If not found by employee ID, check by national ID (only if national ID is provided)
        if (member == null && item.getNationalId() != null && !item.getNationalId().trim().isEmpty()) {
            Optional<Member> existingByNationalId = memberRepository.findByNationalId(item.getNationalId());
            if (existingByNationalId.isPresent()) {
                throw new RuntimeException("Member with national ID already exists: " + item.getNationalId());
            }
        }
        
        if (isUpdate) {
            // ===== UPDATE SCENARIO =====
            // Only update fields that are provided in the upload
            
            // Update first name if provided
            if (item.getFirstName() != null && !item.getFirstName().trim().isEmpty()) {
                member.setFirstName(item.getFirstName());
            }
            
            // Update last name if provided
            if (item.getLastName() != null && !item.getLastName().trim().isEmpty()) {
                member.setLastName(item.getLastName());
            }
            if (item.getFullName() != null && !item.getFullName().trim().isEmpty()) {
                member.setFullName(item.getFullName());
            }
            
            // Update email if provided
            if (item.getEmail() != null && !item.getEmail().trim().isEmpty()) {
                member.setEmail(item.getEmail());
            }
            
            // Update phone if provided
            if (item.getPhone() != null && !item.getPhone().trim().isEmpty()) {
                member.setPhone(item.getPhone());
            }
            
            // Update national ID if provided
            if (item.getNationalId() != null && !item.getNationalId().trim().isEmpty()) {
                member.setNationalId(item.getNationalId());
            }
            
            // Update date of birth if provided
            if (item.getDateOfBirth() != null) {
                member.setDateOfBirth(item.getDateOfBirth());
            }
            
            // Update department if provided
            if (item.getDepartment() != null && !item.getDepartment().trim().isEmpty()) {
                member.setDepartment(item.getDepartment());
            }
            
            // Update employer if provided
            if (item.getEmployer() != null && !item.getEmployer().trim().isEmpty()) {
                member.setEmployer(item.getEmployer());
            }
            
            // Update bank details if provided
            if (item.getBank() != null && !item.getBank().trim().isEmpty()) {
                member.setBankName(item.getBank());
            }
            if (item.getBankAccount() != null && !item.getBankAccount().trim().isEmpty()) {
                member.setBankAccountNumber(item.getBankAccount());
            }
            if (item.getBankBranch() != null && !item.getBankBranch().trim().isEmpty()) {
                member.setBankBranch(item.getBankBranch());
            }
            
            // Update next of kin details if provided
            if (item.getNextOfKin() != null && !item.getNextOfKin().trim().isEmpty()) {
                member.setNextOfKinName(item.getNextOfKin());
            }
            if (item.getNokPhone() != null && !item.getNokPhone().trim().isEmpty()) {
                member.setNextOfKinPhone(item.getNokPhone());
            }
            if (item.getNokRelationship() != null && !item.getNokRelationship().trim().isEmpty()) {
                member.setNextOfKinRelationship(item.getNokRelationship());
            }
            
            // Save updated member (DO NOT recreate accounts for update)
            member = memberRepository.save(member);

            // Opening balances for an EXISTING member (e.g. the closing balances of last year).
            // Applied only to an account that is still at zero, so uploading the sheet twice can never
            // count the money twice. They post to the ledger against "Opening balance suspense".
            reversal.putAll(applyOpeningBalancesToExisting(member, item));

        } else {
            reversal.put("created", true);
            // ===== CREATE SCENARIO =====
            // Create new member with provided values
            member = new Member();
            member.setFirstName(item.getFirstName());
            member.setLastName(item.getLastName());
            // The upload carries the full name in one column - keep all of it (not just the first word)
            if (item.getFullName() != null && !item.getFullName().trim().isEmpty()) {
                member.setFullName(item.getFullName());
            }
            
            // Set email if provided, otherwise use generated email
            if (item.getEmail() != null && !item.getEmail().trim().isEmpty()) {
                member.setEmail(item.getEmail());
            } else {
                // Generate a placeholder email if not provided
                String identifier = item.getEmployeeId() != null && !item.getEmployeeId().isBlank()
                    ? item.getEmployeeId()
                    : generateMemberNumber();
                member.setEmail(identifier + "@minet.sacco");
            }
            
            member.setPhone(item.getPhone());
            
            // Set national ID if provided (now optional)
            if (item.getNationalId() != null && !item.getNationalId().trim().isEmpty()) {
                member.setNationalId(item.getNationalId());
            }
            
            member.setDateOfBirth(item.getDateOfBirth());
            member.setDepartment(item.getDepartment());
            member.setEmployeeId(item.getEmployeeId());
            member.setEmploymentStatus("PERMANENT");
            
            // Set employer if provided (now optional)
            if (item.getEmployer() != null && !item.getEmployer().trim().isEmpty()) {
                member.setEmployer(item.getEmployer());
            }
            
            // Set bank details if provided (now optional)
            if (item.getBank() != null && !item.getBank().trim().isEmpty()) {
                member.setBankName(item.getBank());
            }
            if (item.getBankAccount() != null && !item.getBankAccount().trim().isEmpty()) {
                member.setBankAccountNumber(item.getBankAccount());
            }
            if (item.getBankBranch() != null && !item.getBankBranch().trim().isEmpty()) {
                member.setBankBranch(item.getBankBranch());
            }
            
            // Set next of kin details if provided (now optional)
            if (item.getNextOfKin() != null && !item.getNextOfKin().trim().isEmpty()) {
                member.setNextOfKinName(item.getNextOfKin());
            }
            if (item.getNokPhone() != null && !item.getNokPhone().trim().isEmpty()) {
                member.setNextOfKinPhone(item.getNokPhone());
            }
            if (item.getNokRelationship() != null && !item.getNokRelationship().trim().isEmpty()) {
                member.setNextOfKinRelationship(item.getNokRelationship());
            }

            // Use employeeId as memberNumber
            String identifier = item.getEmployeeId() != null && !item.getEmployeeId().isBlank()
                ? item.getEmployeeId()
                : generateMemberNumber();
            member.setMemberNumber(identifier);

            // Members are ACTIVE immediately upon bulk upload
            member.setStatus(Member.Status.ACTIVE);
            member.setApprovedAt(LocalDateTime.now());

            // Use date joined from template if provided, otherwise default to now
            if (item.getDateJoined() != null) {
                member.setCreatedAt(item.getDateJoined().atStartOfDay());
            } else {
                member.setCreatedAt(LocalDateTime.now());
            }

            member = memberRepository.save(member);

            // Determine opening balances - defaults: savings=0, shares=3000
            BigDecimal openingSavings = item.getOpeningSavingsBalance() != null
                ? item.getOpeningSavingsBalance()
                : BigDecimal.ZERO;
            BigDecimal openingShares = item.getOpeningSharesBalance() != null
                ? item.getOpeningSharesBalance()
                : new BigDecimal("3000.00");

            // Create accounts with opening balances and transaction records (ONLY for new members)
            User systemUser = item.getBatch().getUploadedBy();
            createDefaultAccountsWithOpeningBalances(member, openingSavings, openingShares, systemUser);

            // Create mobile app login credentials (ONLY for new members)
            reversal.putAll(createMemberLoginCredentials(member));
        }

        item.setMember(member);
        item.setReversalSnapshot(toJson(reversal));
    }

    // ---------------------------------------------------------------- reversal bookkeeping

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /** A row is only allowed to succeed if the details needed to reverse it were recorded. */
    private String toJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            throw new RuntimeException("Could not record the details needed to reverse this row: " + e.getMessage());
        }
    }

    private Map<String, Object> memberProfile(Member m) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("fullName", m.getFullName());
        p.put("firstName", m.getFirstName());
        p.put("email", m.getEmail());
        p.put("phone", m.getPhone());
        p.put("nationalId", m.getNationalId());
        p.put("dateOfBirth", m.getDateOfBirth() != null ? m.getDateOfBirth().toString() : null);
        p.put("department", m.getDepartment());
        p.put("employer", m.getEmployer());
        p.put("bankName", m.getBankName());
        p.put("bankAccountNumber", m.getBankAccountNumber());
        p.put("bankBranch", m.getBankBranch());
        p.put("nextOfKinName", m.getNextOfKinName());
        p.put("nextOfKinPhone", m.getNextOfKinPhone());
        p.put("nextOfKinRelationship", m.getNextOfKinRelationship());
        return p;
    }

    private Map<String, Object> loanState(Loan l) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("outstandingBalance", l.getOutstandingBalance() != null ? l.getOutstandingBalance().toPlainString() : null);
        s.put("interestCollected", l.getInterestCollected() != null ? l.getInterestCollected().toPlainString() : null);
        s.put("status", l.getStatus() != null ? l.getStatus().name() : null);
        return s;
    }

    /** Guarantor pledges and frozen savings of a loan, so a repayment can be undone to the cent. */
    private Map<String, Object> guaranteeState(Loan loan) {
        List<Map<String, Object>> guarantors = new ArrayList<>();
        List<Map<String, Object>> accounts = new ArrayList<>();
        Set<Long> seenAccounts = new HashSet<>();
        for (Guarantor g : guarantorRepository.findByLoanId(loan.getId())) {
            Map<String, Object> gs = new LinkedHashMap<>();
            gs.put("id", g.getId());
            gs.put("pledgeAmount", g.getPledgeAmount() != null ? g.getPledgeAmount().toPlainString() : null);
            gs.put("status", g.getStatus() != null ? g.getStatus().name() : null);
            guarantors.add(gs);
            if (g.getMember() != null) {
                accountRepository.findByMemberIdAndAccountType(g.getMember().getId(), Account.AccountType.SAVINGS).ifPresent(a -> {
                    if (seenAccounts.add(a.getId())) {
                        Map<String, Object> as = new LinkedHashMap<>();
                        as.put("id", a.getId());
                        as.put("frozenSavings", a.getFrozenSavings() != null ? a.getFrozenSavings().toPlainString() : null);
                        accounts.add(as);
                    }
                });
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("guarantors", guarantors);
        out.put("accounts", accounts);
        return out;
    }

    /**
     * Phase A: Process loan data updates in bulk
     * Each item is processed independently; failures don't stop other items.
     * Per-row error messages are captured and stored.
     */
    @Async
    public void processLoanDataUpdates(BulkBatch batch) {
        List<com.minet.sacco.entity.BulkLoanDataUpdateItem> items = 
            bulkLoanDataUpdateItemRepository.findByBatch(batch);
        
        for (com.minet.sacco.entity.BulkLoanDataUpdateItem item : items) {
            TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
            txTemplate.execute(status -> {
                processLoanDataUpdateItem(item, batch);
                return null;
            });
        }
        
        // Update batch status
        long processedCount = bulkLoanDataUpdateItemRepository.findByBatchAndStatus(batch, "PROCESSED").size();
        long failedCount = bulkLoanDataUpdateItemRepository.findByBatchAndStatus(batch, "FAILED").size();
        
        batch.setStatus(failedCount == 0 ? "COMPLETED" : "COMPLETED_WITH_ERRORS");
        bulkBatchRepository.save(batch);
        
        auditService.logAction(batch.getUploadedBy(), "BULK_PROCESS", "BulkBatch", batch.getId(),
            "Processed loan data update batch: " + batch.getBatchNumber() + " | Success: " + processedCount + " | Failed: " + failedCount, 
            null, null);
    }

    /**
     * Process a single loan data update item
     * Validates and updates the loan with Phase A fields
     * Per-row error messages capture specific validation failures
     */
    @Transactional
    private void processLoanDataUpdateItem(com.minet.sacco.entity.BulkLoanDataUpdateItem item, BulkBatch batch) {
        try {
            // Validate required fields
            if (item.getEmployeeId() == null || item.getEmployeeId().trim().isEmpty()) {
                item.setStatus("FAILED");
                item.setErrorMessage("Employee ID is required");
                bulkLoanDataUpdateItemRepository.save(item);
                return;
            }
            
            if (item.getLoanNumber() == null || item.getLoanNumber().trim().isEmpty()) {
                item.setStatus("FAILED");
                item.setErrorMessage("Loan Number is required");
                bulkLoanDataUpdateItemRepository.save(item);
                return;
            }
            
            // Find member by employee ID
            Optional<Member> memberOpt = memberRepository.findByEmployeeId(item.getEmployeeId());
            if (!memberOpt.isPresent()) {
                item.setStatus("FAILED");
                item.setErrorMessage("Member not found with Employee ID: " + item.getEmployeeId());
                bulkLoanDataUpdateItemRepository.save(item);
                return;
            }
            Member member = memberOpt.get();
            item.setMember(member);
            
            // Find loan by loan number
            Optional<Loan> loanOpt = loanRepository.findByLoanNumber(item.getLoanNumber());
            if (!loanOpt.isPresent()) {
                item.setStatus("FAILED");
                item.setErrorMessage("Loan not found with Loan Number: " + item.getLoanNumber());
                bulkLoanDataUpdateItemRepository.save(item);
                return;
            }
            Loan loan = loanOpt.get();
            item.setLoan(loan);
            
            // Verify loan belongs to member
            if (!loan.getMember().getId().equals(member.getId())) {
                item.setStatus("FAILED");
                item.setErrorMessage("Loan does not belong to this member");
                bulkLoanDataUpdateItemRepository.save(item);
                return;
            }
            
            // Check if there's any data to update
            if (!item.hasDataToUpdate()) {
                item.setStatus("FAILED");
                item.setErrorMessage("No Phase A fields to update (at least one field is required)");
                bulkLoanDataUpdateItemRepository.save(item);
                return;
            }
            
            // Prepare update DTO - only include non-null fields
            com.minet.sacco.dto.LoanFieldUpdateDTO updateDTO = new com.minet.sacco.dto.LoanFieldUpdateDTO();
            updateDTO.setLoanStatus(item.getLoanStatus());
            updateDTO.setDisbursementDate(item.getDisbursementDate());
            updateDTO.setInterestRate(item.getInterestRate());
            updateDTO.setOutstandingBalance(item.getOutstandingBalance());
            updateDTO.setPurpose(item.getPurpose());
            
            // Get treasurer user for audit logging
            User treasurer = batch.getUploadedBy();
            
            // Call the service method to update loan fields
            Loan updatedLoan = loanService.updateLoanFieldsOnly(loan.getId(), updateDTO, treasurer);
            
            item.setStatus("PROCESSED");
            item.setProcessedAt(LocalDateTime.now());
            item.setErrorMessage(null);
            
        } catch (Exception e) {
            item.setStatus("FAILED");
            item.setErrorMessage(e.getMessage() != null ? e.getMessage() : "Unknown error");
            e.printStackTrace();
        }
        
        bulkLoanDataUpdateItemRepository.save(item);
    }

    /** Returns what was applied ("savings" / "shares" entries) so the upload can be reversed exactly. */
    private Map<String, Object> applyOpeningBalancesToExisting(Member member, BulkMemberItem item) {
        User by = item.getBatch() != null ? item.getBatch().getUploadedBy() : null;
        LocalDateTime when = item.getDateJoined() != null ? item.getDateJoined().atStartOfDay() : LocalDateTime.now();
        Map<String, Object> applied = new LinkedHashMap<>();
        Map<String, Object> savings = applyOpeningToAccount(member, Account.AccountType.SAVINGS, item.getOpeningSavingsBalance(),
                "Migration Opening Balance", when, by);
        Map<String, Object> shares = applyOpeningToAccount(member, Account.AccountType.SHARES, item.getOpeningSharesBalance(),
                "Migration Opening Balance - Shares", when, by);
        if (savings != null) applied.put("savings", savings);
        if (shares != null) applied.put("shares", shares);
        return applied;
    }

    private Map<String, Object> applyOpeningToAccount(Member member, Account.AccountType type, BigDecimal amount,
                                       String description, LocalDateTime when, User by) {
        if (amount == null || amount.signum() == 0) return null;
        // a negative opening balance is only meaningful for savings (shares can never be negative)
        if (amount.signum() < 0 && type == Account.AccountType.SHARES) return null;
        Account account = accountRepository.findByMemberIdAndAccountType(member.getId(), type).orElse(null);
        final boolean accountCreated = account == null;
        if (account == null) {
            account = new Account();
            account.setMember(member);
            account.setAccountType(type);
            account.setBalance(BigDecimal.ZERO);
            account.setCreatedAt(LocalDateTime.now());
        }
        if (account.getBalance() != null && account.getBalance().compareTo(BigDecimal.ZERO) != 0) {
            return null; // already holds money: never add an opening balance on top
        }
        account.setBalance(amount);
        account = accountRepository.save(account);

        Transaction tx = new Transaction();
        tx.setAccount(account);
        tx.setTransactionType(amount.signum() > 0 ? Transaction.TransactionType.DEPOSIT : Transaction.TransactionType.WITHDRAWAL);
        tx.setAmount(amount.abs());
        tx.setDescription(description);
        tx.setTransactionDate(when);
        tx.setCreatedBy(by);
        tx = transactionRepository.save(tx);

        Map<String, Object> applied = new LinkedHashMap<>();
        applied.put("accountId", account.getId());
        applied.put("accountCreated", accountCreated);
        applied.put("transactionId", tx.getId());
        applied.put("amount", amount.toPlainString());
        return applied;
    }

    /** Returns {"createdUserId": n} when a login was created, or {"linkedUserId": n} when an existing one was linked. */
    private Map<String, Object> createMemberLoginCredentials(Member member) {
        Map<String, Object> made = new LinkedHashMap<>();
        String username = member.getMemberNumber();
        if (username == null) {
            return made; // Skip if no identifier
        }
        
        // Check if user already exists
        Optional<User> existingUser = userRepository.findByUsername(username);
        User user;
        boolean hasNationalId = member.getNationalId() != null && !member.getNationalId().trim().isEmpty();
        String password;
        
        if (existingUser.isPresent()) {
            // Update existing user with member_id if not already set
            user = existingUser.get();
            if (user.getMemberId() == null) {
                user.setMemberId(member.getId());
                user.setUpdatedAt(LocalDateTime.now());
                userRepository.save(user);
                made.put("linkedUserId", user.getId());
            }
            // Still create the credential tracking record so the member is visible in Member Credentials
            memberCredentialService.ensureCredentialRecord(member, null, user.getId());
            return made;
        } else {
            // Create new user account
            user = new User();
            user.setUsername(username);
            user.setEmail(member.getEmail() != null && !member.getEmail().isBlank()
                ? member.getEmail()
                : username + "@minet.sacco");
            
            // Password logic: Use National ID if available, otherwise generate temporary password
            if (hasNationalId) {
                // Use National ID as password (existing behavior)
                password = member.getNationalId().trim();
            } else {
                // Generate random temporary password when no National ID
                password = com.minet.sacco.util.PasswordGenerator.generateTemporaryPassword();
            }
            
            user.setPassword(passwordEncoder.encode(password));
            user.setRole(User.Role.MEMBER);
            user.setMemberId(member.getId());
            user.setEnabled(true);
            user.setFirstLogin(true);
            user.setCreatedAt(LocalDateTime.now());
            userRepository.save(user);
            made.put("createdUserId", user.getId());

            // Create credential tracking record for admin visibility
            MemberCredential credential = new MemberCredential(
                member.getId(),
                username,
                member.getFullName(),
                member.getEmail(),
                hasNationalId,
                user.getId() // created by system user
            );
            
            // Store password for retrieval by admins
            credential.setPassword(password);
            credential.setPasswordChanged(false);
            credential.setCreatedAt(LocalDateTime.now());
            
            // If email service is configured and email is available, try to send
            if (emailService != null && emailService.isEmailConfigured() && 
                member.getEmail() != null && !member.getEmail().isBlank()) {
                boolean emailSent = false;
                try {
                    emailSent = emailService.sendWelcomeEmail(
                        member.getEmail(), 
                        member.getFullName(),
                        username, 
                        password, 
                        hasNationalId
                    );
                } catch (Exception emailEx) {
                    // Email problems must never block member/credential creation
                    System.err.println("Welcome email failed for " + username + ": " + emailEx.getMessage());
                }
                
                if (emailSent) {
                    credential.setEmailSent(true);
                    credential.setEmailSentAt(LocalDateTime.now());
                }
            }
            
            memberCredentialRepository.save(credential);
            
            // Console logging for admin reference (until email is set up)
            if (!credential.isEmailSent()) {
                if (hasNationalId) {
                    System.out.println("MEMBER CREDENTIALS - " + member.getFirstName() + " " + member.getLastName() + 
                        " (Username: " + username + ") - Use National ID as password");
                } else {
                    System.out.println("Temporary password generated for " + username + " (see Member Credentials)");
                }
            }
        }
        return made;
    }

    private void createDefaultAccounts(Member member) {
        createDefaultAccountsWithOpeningBalances(member, BigDecimal.ZERO, new BigDecimal("3000.00"), null);
    }

    private void createDefaultAccountsWithOpeningBalances(Member member, BigDecimal openingSavings, BigDecimal openingShares, User createdBy) {
        // Create Savings Account
        Account savingsAccount = new Account();
        savingsAccount.setMember(member);
        savingsAccount.setAccountType(Account.AccountType.SAVINGS);
        savingsAccount.setBalance(openingSavings != null ? openingSavings : BigDecimal.ZERO);
        savingsAccount.setCreatedAt(LocalDateTime.now());
        savingsAccount = accountRepository.save(savingsAccount);

        // Opening balance entry for savings. Positive = a deposit. NEGATIVE = the member starts below zero: recorded as
        // a withdrawal-type opening entry (amount stored positive), so the balance is negative and deposits pay it down.
        if (openingSavings != null && openingSavings.signum() != 0) {
            Transaction savingsTx = new Transaction();
            savingsTx.setAccount(savingsAccount);
            savingsTx.setTransactionType(openingSavings.signum() > 0 ? Transaction.TransactionType.DEPOSIT : Transaction.TransactionType.WITHDRAWAL);
            savingsTx.setAmount(openingSavings.abs());
            savingsTx.setDescription("Migration Opening Balance");
            savingsTx.setTransactionDate(member.getCreatedAt() != null ? member.getCreatedAt() : LocalDateTime.now());
            savingsTx.setCreatedBy(createdBy);
            transactionRepository.save(savingsTx);
        }

        // Create Shares Account
        Account sharesAccount = new Account();
        sharesAccount.setMember(member);
        sharesAccount.setAccountType(Account.AccountType.SHARES);
        sharesAccount.setBalance(openingShares != null ? openingShares : new BigDecimal("3000.00"));
        sharesAccount.setCreatedAt(LocalDateTime.now());
        sharesAccount = accountRepository.save(sharesAccount);

        // Create opening balance transaction for shares if > 0
        BigDecimal sharesBalance = openingShares != null ? openingShares : new BigDecimal("3000.00");
        if (sharesBalance.compareTo(BigDecimal.ZERO) > 0) {
            Transaction sharesTx = new Transaction();
            sharesTx.setAccount(sharesAccount);
            sharesTx.setTransactionType(Transaction.TransactionType.DEPOSIT);
            sharesTx.setAmount(sharesBalance);
            sharesTx.setDescription("Migration Opening Balance - Shares");
            sharesTx.setTransactionDate(member.getCreatedAt() != null ? member.getCreatedAt() : LocalDateTime.now());
            sharesTx.setCreatedBy(createdBy);
            transactionRepository.save(sharesTx);
        }
    }

    @Transactional
    private void processLoanItem(BulkLoanItem item) {
        Member member = memberRepository.findByMemberNumber(item.getMemberNumber())
            .orElseThrow(() -> new RuntimeException("Member not found: " + item.getMemberNumber()));

        LoanProduct loanProduct = loanProductRepository.findByName(item.getLoanProductName())
            .orElseThrow(() -> new RuntimeException("Loan product not found: " + item.getLoanProductName()));

        if (item.getAmount().compareTo(loanProduct.getMinAmount()) < 0) {
            throw new RuntimeException("Loan amount below minimum: " + loanProduct.getMinAmount());
        }
        if (item.getAmount().compareTo(loanProduct.getMaxAmount()) > 0) {
            throw new RuntimeException("Loan amount exceeds maximum: " + loanProduct.getMaxAmount());
        }

        BigDecimal principal = item.getAmount();
        BigDecimal annualRate = loanProduct.getInterestRate();
        Integer termMonths = item.getTermMonths() != null ? item.getTermMonths() : (loanProduct.getMinTermMonths() != null ? loanProduct.getMinTermMonths() : 12);
        
        BigDecimal rate = annualRate.divide(BigDecimal.valueOf(100), 4, java.math.RoundingMode.HALF_UP);
        BigDecimal timeInYears = BigDecimal.valueOf(termMonths).divide(BigDecimal.valueOf(12), 4, java.math.RoundingMode.HALF_UP);
        BigDecimal totalInterest = principal.multiply(rate).multiply(timeInYears).setScale(2, java.math.RoundingMode.HALF_UP);
        BigDecimal totalRepayable = principal.add(totalInterest);
        BigDecimal monthlyRepayment = totalRepayable.divide(BigDecimal.valueOf(termMonths), 2, java.math.RoundingMode.HALF_UP);

        // Create Loan entity at processing time with PENDING status
        Loan loan = new Loan();
        loan.setMember(member);
        loan.setLoanProduct(loanProduct);
        loan.setAmount(principal);
        loan.setInterestRate(annualRate);
        loan.setTermMonths(termMonths);
        loan.setMonthlyRepayment(monthlyRepayment);
        loan.setTotalInterest(totalInterest);
        loan.setTotalRepayable(totalRepayable);
        loan.setOutstandingBalance(totalRepayable);
        loan.setPurpose(item.getPurpose());
        loan.setStatus(Loan.Status.PENDING);
        loan.setApplicationDate(LocalDateTime.now());
        loan.setCreatedBy(item.getBatch().getUploadedBy());
        loan.setLoanNumber(null); // Will be assigned on disbursement

        loan = loanRepository.save(loan);
        
        // Store loan reference in BulkLoanItem
        item.setLoan(loan);

        // Store calculations in BulkLoanItem for display
        item.setTotalInterest(totalInterest);
        item.setTotalRepayable(totalRepayable);
        item.setMonthlyRepayment(monthlyRepayment);

        // Add guarantors with PENDING status
        if (item.getGuarantor1() != null && !item.getGuarantor1().isEmpty()) {
            Member guarantor1 = memberRepository.findByMemberNumber(item.getGuarantor1())
                .orElseThrow(() -> new RuntimeException("Guarantor not found: " + item.getGuarantor1()));
            
            Guarantor g1 = new Guarantor();
            g1.setLoan(loan);
            g1.setMember(guarantor1);
            g1.setStatus(Guarantor.Status.PENDING);
            guarantorRepository.save(g1);
        }

        if (item.getGuarantor2() != null && !item.getGuarantor2().isEmpty()) {
            Member guarantor2 = memberRepository.findByMemberNumber(item.getGuarantor2())
                .orElseThrow(() -> new RuntimeException("Guarantor not found: " + item.getGuarantor2()));
            
            Guarantor g2 = new Guarantor();
            g2.setLoan(loan);
            g2.setMember(guarantor2);
            g2.setStatus(Guarantor.Status.PENDING);
            guarantorRepository.save(g2);
        }

        if (item.getGuarantor3() != null && !item.getGuarantor3().isEmpty()) {
            Member guarantor3 = memberRepository.findByMemberNumber(item.getGuarantor3())
                .orElseThrow(() -> new RuntimeException("Guarantor not found: " + item.getGuarantor3()));
            
            Guarantor g3 = new Guarantor();
            g3.setLoan(loan);
            g3.setMember(guarantor3);
            g3.setStatus(Guarantor.Status.PENDING);
            guarantorRepository.save(g3);
        }

        // Guarantors are optional on upload: leave a visible note so nobody is surprised at disbursement
        if (guarantorRepository.findByLoanId(loan.getId()).isEmpty()) {
            item.setErrorMessage("No guarantor yet - add one under Loans > Edit before this loan is disbursed.");
        }
    }

    @Transactional
    public BulkBatch rejectBatch(Long batchId, User rejector, String reason) {
        BulkBatch batch = getBatchById(batchId);
        
        if (!batch.getStatus().equals("PENDING")) {
            throw new RuntimeException("Only PENDING batches can be rejected");
        }

        batch.setStatus("REJECTED");
        batch.setApprovedBy(rejector);
        batch.setApprovedAt(LocalDateTime.now());
        batch = bulkBatchRepository.save(batch);

        // Audit log
        auditService.logAction(rejector, "BULK_REJECT", "BulkBatch", batch.getId(),
            "Rejected bulk batch: " + batch.getBatchNumber() + " - Reason: " + reason, null, null);

        return batch;
    }

    @Transactional
    private void processLoanDisbursements(BulkBatch batch) {
        List<BulkDisbursementItem> items = bulkDisbursementItemRepository.findByBatch_Id(batch.getId());
        int successCount = 0;
        int failedCount = 0;

        for (BulkDisbursementItem item : items) {
            try {
                processDisbursementItem(item);
                item.setStatus("SUCCESS");
                item.setProcessedAt(LocalDateTime.now());
                successCount++;
            } catch (Exception e) {
                item.setStatus("FAILED");
                item.setErrorMessage(e.getMessage());
                item.setProcessedAt(LocalDateTime.now());
                failedCount++;
            }
            bulkDisbursementItemRepository.save(item);
        }

        batch.setSuccessfulRecords(successCount);
        batch.setFailedRecords(failedCount);
        batch.setStatus(failedCount == 0 ? "COMPLETED" : "PARTIALLY_COMPLETED");
        bulkBatchRepository.save(batch);
    }

    @Transactional
    private void processDisbursementItem(BulkDisbursementItem item) {
        Loan loan = loanRepository.findByLoanNumber(item.getLoanNumber())
            .orElseThrow(() -> new RuntimeException("Loan not found: " + item.getLoanNumber()));

        if (loan.getStatus() != Loan.Status.APPROVED) {
            throw new RuntimeException("Loan must be APPROVED before disbursement");
        }

        // Update loan status to DISBURSED
        loan.setStatus(Loan.Status.DISBURSED);
        loan.setDisbursementDate(LocalDateTime.now());
        Loan updatedLoan = loanRepository.save(loan);

        // NOTE: Loan amount goes to member's bank account (not savings)
        // This mocks real SACCO operations where loans are transferred to external bank accounts
        // Savings account is NOT credited - it remains unchanged
        // Bank details are stored in Member entity and used during disbursement
        
        // Get or create savings account for transaction record only
        Account savingsAccount = accountRepository.findByMemberIdAndAccountType(
                updatedLoan.getMember().getId(), Account.AccountType.SAVINGS)
            .orElseGet(() -> {
                Account newAccount = new Account();
                newAccount.setMember(updatedLoan.getMember());
                newAccount.setAccountType(Account.AccountType.SAVINGS);
                newAccount.setBalance(BigDecimal.ZERO);
                newAccount.setCreatedAt(LocalDateTime.now());
                return accountRepository.save(newAccount);
            });

        // Create transaction record for audit trail (but don't credit the account)
        Transaction transaction = new Transaction();
        transaction.setAccount(savingsAccount);
        transaction.setTransactionType(Transaction.TransactionType.LOAN_DISBURSEMENT);
        transaction.setAmount(item.getDisbursementAmount());
        transaction.setDescription("Loan disbursement to bank account - Loan: " + item.getLoanNumber() + 
                                  " | Bank: " + updatedLoan.getMember().getBankName() + 
                                  " | Account: " + updatedLoan.getMember().getBankAccountNumber());
        transaction.setCreatedBy(item.getBatch().getApprovedBy());
        transactionRepository.save(transaction);
    }

    @Autowired
    private GuarantorValidationService guarantorValidationService;

    @Autowired
    private LoanEligibilityValidator loanEligibilityValidator;

    @Autowired
    private LoanDisbursementService loanDisbursementService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private UserService userService;

    public Map<String, Object> validateBulkLoanItemGuarantors(Long itemId) {
        BulkLoanItem item = bulkLoanItemRepository.findById(itemId)
            .orElseThrow(() -> new RuntimeException("Loan item not found"));

        System.out.println("DEBUG: Validating loan item " + itemId + " for member " + item.getMemberNumber());
        System.out.println("DEBUG: Loan amount from item: " + item.getAmount());

        Map<String, Object> result = new HashMap<>();
        result.put("itemId", itemId);
        result.put("memberNumber", item.getMemberNumber());
        result.put("loanAmount", item.getAmount());
        result.put("loanProductName", item.getLoanProductName());
        result.put("purpose", item.getPurpose());

        // Step 1: Validate loan product is enabled
        LoanProduct loanProduct = loanProductRepository.findByName(item.getLoanProductName())
            .orElseThrow(() -> new RuntimeException("Loan product not found: " + item.getLoanProductName()));
        
        if (loanProduct.getIsActive() == null || !loanProduct.getIsActive()) {
            result.put("productEnabled", false);
            result.put("productError", "Loan product '" + item.getLoanProductName() + "' is not enabled by admin");
            return result;
        }
        
        result.put("productEnabled", true);

        // Get member information
        Member member = memberRepository.findByMemberNumber(item.getMemberNumber())
            .orElseThrow(() -> new RuntimeException("Member not found: " + item.getMemberNumber()));

        Map<String, Object> memberInfo = new HashMap<>();
        memberInfo.put("memberId", member.getId());
        memberInfo.put("memberName", member.getFirstName() + " " + member.getLastName());
        memberInfo.put("status", member.getStatus());
        memberInfo.put("email", member.getEmail());
        memberInfo.put("phone", member.getPhone());

        // Get member's accounts
        Optional<Account> savingsAccount = accountRepository.findByMemberIdAndAccountType(
                member.getId(), Account.AccountType.SAVINGS);
        Optional<Account> sharesAccount = accountRepository.findByMemberIdAndAccountType(
                member.getId(), Account.AccountType.SHARES);

        BigDecimal savingsBalance = savingsAccount.map(Account::getBalance).orElse(BigDecimal.ZERO);
        BigDecimal sharesBalance = sharesAccount.map(Account::getBalance).orElse(BigDecimal.ZERO);
        // For member eligibility, only SAVINGS count (not shares)
        // Shares are capital contributions and don't count toward loan capacity
        BigDecimal totalBalance = savingsBalance;

        System.out.println("DEBUG: Member " + member.getFirstName() + " - Savings: " + savingsBalance + ", Shares: " + sharesBalance + ", Total: " + totalBalance);

        memberInfo.put("savingsBalance", savingsBalance);
        memberInfo.put("sharesBalance", sharesBalance);
        memberInfo.put("totalBalance", totalBalance);

        // Get member's loan history
        List<Loan> memberLoans = loanRepository.findByMemberId(member.getId());
        BigDecimal totalOutstanding = memberLoans.stream()
                .filter(loan -> loan.getStatus() == Loan.Status.DISBURSED || loan.getStatus() == Loan.Status.APPROVED)
                .map(Loan::getOutstandingBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        long defaultedLoans = memberLoans.stream()
                .filter(loan -> loan.getStatus() == Loan.Status.DEFAULTED)
                .count();

        long activeLoans = memberLoans.stream()
                .filter(loan -> loan.getStatus() == Loan.Status.DISBURSED || loan.getStatus() == Loan.Status.APPROVED)
                .count();

        memberInfo.put("totalOutstandingBalance", totalOutstanding);
        memberInfo.put("defaultedLoans", defaultedLoans);
        memberInfo.put("activeLoans", activeLoans);
        memberInfo.put("totalLoans", memberLoans.size());

        // Check member eligibility using the same method as approveLoanItem
        Map<String, Object> memberEligibilityCheck = validateMemberEligibility(member, item.getAmount());
        boolean memberEligible = (boolean) memberEligibilityCheck.get("isEligible");
        List<String> memberErrors = (List<String>) memberEligibilityCheck.get("errors");
        List<String> memberWarnings = (List<String>) memberEligibilityCheck.get("warnings");

        memberInfo.put("isEligible", memberEligible);
        memberInfo.put("errors", memberErrors);
        memberInfo.put("warnings", memberWarnings);

        result.put("memberInfo", memberInfo);

        // Collect guarantor IDs
        List<Long> guarantorIds = new ArrayList<>();
        List<String> guarantorNames = new ArrayList<>();

        if (item.getGuarantor1() != null && !item.getGuarantor1().isEmpty()) {
            Member g1 = memberRepository.findByMemberNumber(item.getGuarantor1())
                .orElseThrow(() -> new RuntimeException("Guarantor 1 not found: " + item.getGuarantor1()));
            guarantorIds.add(g1.getId());
            guarantorNames.add(g1.getFirstName() + " " + g1.getLastName());
        }

        if (item.getGuarantor2() != null && !item.getGuarantor2().isEmpty()) {
            Member g2 = memberRepository.findByMemberNumber(item.getGuarantor2())
                .orElseThrow(() -> new RuntimeException("Guarantor 2 not found: " + item.getGuarantor2()));
            guarantorIds.add(g2.getId());
            guarantorNames.add(g2.getFirstName() + " " + g2.getLastName());
        }

        result.put("guarantorCount", guarantorIds.size());
        result.put("guarantorNames", guarantorNames);

        // Validate all guarantors
        List<GuarantorValidationService.GuarantorValidationResult> validationResults = 
            guarantorValidationService.validateAllGuarantors(guarantorIds, item.getAmount());

        System.out.println("DEBUG: Guarantor validation results:");
        for (GuarantorValidationService.GuarantorValidationResult vr : validationResults) {
            System.out.println("  - " + vr.getGuarantorName() + ": Eligible=" + vr.isEligible() + ", Total Balance=" + vr.getTotalBalance());
        }

        result.put("validationResults", validationResults);
        // Don't set allGuarantorsEligible here - let frontend calculate from individual results
        result.put("validationSummary", guarantorValidationService.getValidationSummary(validationResults));

        return result;
    }

    @Transactional
    public Map<String, Object> approveLoanItem(Long itemId, User approver) {
        BulkLoanItem item = bulkLoanItemRepository.findById(itemId)
            .orElseThrow(() -> new RuntimeException("Loan item not found"));

        Map<String, Object> result = new HashMap<>();
        result.put("itemId", itemId);

        // Get or create the Loan entity
        Loan loan = item.getLoan();
        if (loan == null) {
            // Create a new Loan entity from the bulk item
            Member member = memberRepository.findByMemberNumber(item.getMemberNumber())
                .orElseThrow(() -> new RuntimeException("Member not found: " + item.getMemberNumber()));
            
            LoanProduct product = loanProductRepository.findByName(item.getLoanProductName())
                .orElseThrow(() -> new RuntimeException("Loan product not found: " + item.getLoanProductName()));
            
            loan = new Loan();
            loan.setMember(member);
            loan.setLoanProduct(product);
            loan.setAmount(item.getAmount());
            loan.setInterestRate(product.getInterestRate());
            loan.setTermMonths(item.getTermMonths());
            loan.setPurpose(item.getPurpose());
            loan.setStatus(Loan.Status.PENDING);
            loan.setApplicationDate(LocalDateTime.now());
            loan.setCreatedBy(approver);
            
            // Calculate repayment details
            loan.calculateRepaymentDetails();
            
            loan = loanRepository.save(loan);
            item.setLoan(loan);
            bulkLoanItemRepository.save(item);
        }

        // Step 1: Validate member eligibility
        Member member = memberRepository.findByMemberNumber(item.getMemberNumber())
            .orElseThrow(() -> new RuntimeException("Member not found: " + item.getMemberNumber()));

        Map<String, Object> memberEligibilityCheck = validateMemberEligibility(member, item.getAmount());
        boolean memberEligible = (boolean) memberEligibilityCheck.get("isEligible");
        List<String> memberErrors = (List<String>) memberEligibilityCheck.get("errors");

        // Store member eligibility in Loan entity
        loan.setMemberEligibilityStatus(memberEligible ? "ELIGIBLE" : "INELIGIBLE");
        if (!memberErrors.isEmpty()) {
            loan.setMemberEligibilityErrors(String.join("; ", memberErrors));
        }

        result.put("memberEligibility", memberEligibilityCheck);

        // Step 1.5: Validate loan product is enabled
        LoanProduct loanProduct = loanProductRepository.findByName(item.getLoanProductName())
            .orElseThrow(() -> new RuntimeException("Loan product not found: " + item.getLoanProductName()));
        
        if (loanProduct.getIsActive() == null || !loanProduct.getIsActive()) {
            item.setStatus("REJECTED");
            item.setErrorMessage("Loan product is not enabled: " + item.getLoanProductName());
            bulkLoanItemRepository.save(item);
            
            result.put("status", "REJECTED");
            result.put("reason", "Loan product not enabled");
            result.put("details", java.util.Arrays.asList("The loan product '" + item.getLoanProductName() + "' is not currently enabled by the admin"));
            result.put("rejectedBy", approver.getUsername());
            result.put("rejectedAt", LocalDateTime.now());
            
            return result;
        }

        // If member is not eligible, reject the loan
        if (!memberEligible) {
            item.setStatus("REJECTED");
            item.setErrorMessage("Member not eligible: " + String.join("; ", memberErrors));
            bulkLoanItemRepository.save(item);

            result.put("status", "REJECTED");
            result.put("reason", "Member eligibility check failed");
            result.put("details", memberErrors);
            result.put("rejectedBy", approver.getUsername());
            result.put("rejectedAt", LocalDateTime.now());

            return result;
        }

        // Step 2: Validate guarantor eligibility
        List<Long> guarantorIds = new ArrayList<>();
        List<Guarantor> guarantors = guarantorRepository.findByLoanId(loan.getId());
        
        for (Guarantor g : guarantors) {
            guarantorIds.add(g.getMember().getId());
        }

        List<GuarantorValidationService.GuarantorValidationResult> guarantorResults = 
            guarantorValidationService.validateAllGuarantors(guarantorIds, item.getAmount());

        // Store guarantor eligibility in Guarantor entity
        for (int i = 0; i < guarantorResults.size() && i < 3; i++) {
            GuarantorValidationService.GuarantorValidationResult gResult = guarantorResults.get(i);
            
            if (i < guarantors.size()) {
                guarantors.get(i).setStatus(gResult.isEligible() ? Guarantor.Status.ACCEPTED : Guarantor.Status.REJECTED);
                guarantorRepository.save(guarantors.get(i));
            }
        }

        result.put("guarantorValidation", guarantorResults);

        // Check guarantor eligibility
        long eligibleGuarantors = guarantorResults.stream().filter(GuarantorValidationService.GuarantorValidationResult::isEligible).count();
        long totalGuarantors = guarantorResults.size();

        // Step 3: Determine approval decision
        String approvalDecision;
        if (eligibleGuarantors == totalGuarantors) {
            // All guarantors eligible - APPROVE
            approvalDecision = "APPROVED";
            item.setStatus("APPROVED");
            loan.setStatus(Loan.Status.APPROVED);
            loan.setApprovalDate(LocalDateTime.now());
            loan.setApprovedBy(approver);
        } else if (eligibleGuarantors > 0) {
            // Some guarantors eligible - CONDITIONAL
            approvalDecision = "CONDITIONAL_APPROVAL";
            item.setStatus("CONDITIONAL_APPROVAL");
            loan.setStatus(Loan.Status.APPROVED);
            loan.setApprovalDate(LocalDateTime.now());
            loan.setApprovedBy(approver);
        } else {
            // No guarantors eligible - REJECT
            approvalDecision = "REJECTED";
            item.setStatus("REJECTED");
            List<String> guarantorErrors = new ArrayList<>();
            for (GuarantorValidationService.GuarantorValidationResult gr : guarantorResults) {
                if (!gr.isEligible()) {
                    guarantorErrors.addAll(gr.getErrors());
                }
            }
            item.setErrorMessage("All guarantors ineligible: " + String.join("; ", guarantorErrors));
        }

        bulkLoanItemRepository.save(item);
        loanRepository.save(loan);

        result.put("status", approvalDecision);
        result.put("eligibleGuarantors", eligibleGuarantors);
        result.put("totalGuarantors", totalGuarantors);
        if (totalGuarantors == 0 && "APPROVED".equals(approvalDecision)) {
            // allowed (guarantors are optional on upload) but it cannot be disbursed until one is attached
            result.put("guarantorPending", true);
            item.setErrorMessage("Approved without a guarantor - add one under Loans > Edit before disbursement.");
            bulkLoanItemRepository.save(item);
        }
        result.put("approvedBy", approver.getUsername());
        result.put("approvedAt", LocalDateTime.now());

        // Send notification to Treasurer
        String notificationMessage = "Loan application for member " + member.getMemberNumber() + 
            " (" + member.getFirstName() + " " + member.getLastName() + ") has been " + 
            approvalDecision.toLowerCase() + " by " + approver.getUsername();
        notificationService.notifyUsersByRole("TREASURER", notificationMessage, "LOAN_APPROVAL");

        return result;
    }

    /**
     * Validate member eligibility for loan application
     */
    private Map<String, Object> validateMemberEligibility(Member member, BigDecimal loanAmount) {
        LoanEligibilityValidator.EligibilityResult result = 
                loanEligibilityValidator.validateMemberEligibility(member, loanAmount);
        
        Map<String, Object> resultMap = new HashMap<>();
        resultMap.put("isEligible", result.isEligible());
        resultMap.put("errors", result.getErrors());
        resultMap.put("warnings", result.getWarnings());
        resultMap.put("memberName", member.getFirstName() + " " + member.getLastName());
        resultMap.put("savingsBalance", result.getSavingsBalance());
        resultMap.put("sharesBalance", result.getSharesBalance());
        resultMap.put("totalBalance", result.getTotalBalance());
        resultMap.put("activeLoans", result.getActiveLoans());
        resultMap.put("defaultedLoans", result.getDefaultedLoans());

        return resultMap;
    }

    @Transactional
    public Map<String, Object> rejectLoanItem(Long itemId, User rejector, String reason) {
        BulkLoanItem item = bulkLoanItemRepository.findById(itemId)
            .orElseThrow(() -> new RuntimeException("Loan item not found"));

        item.setStatus("REJECTED");
        item.setErrorMessage(reason);
        bulkLoanItemRepository.save(item);

        Map<String, Object> result = new HashMap<>();
        result.put("itemId", itemId);
        result.put("status", "REJECTED");
        result.put("reason", reason);
        result.put("rejectedBy", rejector.getUsername());
        result.put("rejectedAt", LocalDateTime.now());

        return result;
    }


    /**
     * Bulk disburse approved loans using existing Loan entities
     */
    @Transactional
    public Map<String, Object> bulkDisburseLoanItems(List<Long> itemIds, User treasurer) {
        Map<String, Object> result = new HashMap<>();
        List<Map<String, Object>> successfulDisbursements = new ArrayList<>();
        List<Map<String, Object>> failedDisbursements = new ArrayList<>();
        
        for (Long itemId : itemIds) {
            try {
                BulkLoanItem item = bulkLoanItemRepository.findById(itemId)
                    .orElseThrow(() -> new RuntimeException("Loan item not found: " + itemId));
                
                if (!"APPROVED".equals(item.getStatus()) && !"CONDITIONAL_APPROVAL".equals(item.getStatus())) {
                    throw new RuntimeException("Loan item is not APPROVED. Current status: " + item.getStatus());
                }
                
                // Get existing Loan entity
                Loan loan = item.getLoan();
                if (loan == null) {
                    throw new RuntimeException("Loan entity not found for this item");
                }
                
                // Use consolidated disbursement service
                Loan disbursedLoan = loanDisbursementService.disburseLoan(loan, treasurer);
                disbursedLoan.setDisbursedBy(treasurer);
                loanRepository.save(disbursedLoan);
                
                // Update bulk item status
                item.setStatus("DISBURSED");
                item.setProcessedAt(LocalDateTime.now());
                bulkLoanItemRepository.save(item);
                
                Map<String, Object> success = new HashMap<>();
                success.put("itemId", itemId);
                success.put("memberNumber", item.getMemberNumber());
                success.put("loanAmount", item.getAmount());
                success.put("loanId", disbursedLoan.getId());
                success.put("loanNumber", disbursedLoan.getLoanNumber());
                success.put("status", "DISBURSED");
                successfulDisbursements.add(success);
                
            } catch (Exception e) {
                Map<String, Object> failed = new HashMap<>();
                failed.put("itemId", itemId);
                failed.put("status", "FAILED");
                failed.put("error", e.getMessage());
                failedDisbursements.add(failed);
            }
        }
        
        result.put("successfulCount", successfulDisbursements.size());
        result.put("failedCount", failedDisbursements.size());
        result.put("successfulDisbursements", successfulDisbursements);
        result.put("failedDisbursements", failedDisbursements);
        result.put("totalProcessed", itemIds.size());
        
        return result;
    }

    @Transactional
    public Map<String, Object> bulkApproveLoanItems(List<Long> itemIds, User approver) {
        Map<String, Object> result = new HashMap<>();
        List<Map<String, Object>> approvedItems = new ArrayList<>();
        List<Map<String, Object>> flaggedItems = new ArrayList<>();
        
        for (Long itemId : itemIds) {
            try {
                BulkLoanItem item = bulkLoanItemRepository.findById(itemId)
                    .orElseThrow(() -> new RuntimeException("Loan item not found: " + itemId));
                
                // Step 1: Validate loan product is enabled
                LoanProduct loanProduct = loanProductRepository.findByName(item.getLoanProductName())
                    .orElseThrow(() -> new RuntimeException("Loan product not found: " + item.getLoanProductName()));
                
                if (loanProduct.getIsActive() == null || !loanProduct.getIsActive()) {
                    // Product not enabled - flag this item
                    Map<String, Object> flagged = new HashMap<>();
                    flagged.put("itemId", itemId);
                    flagged.put("memberNumber", item.getMemberNumber());
                    flagged.put("loanAmount", item.getAmount());
                    flagged.put("status", "FLAGGED");
                    flagged.put("reason", "Loan product not enabled");
                    flagged.put("details", java.util.Arrays.asList("The loan product '" + item.getLoanProductName() + "' is not currently enabled by the admin"));
                    item.setStatus("FLAGGED");
                    bulkLoanItemRepository.save(item);
                    flaggedItems.add(flagged);
                    continue;
                }
                
                // Step 2: Validate member eligibility
                Member member = memberRepository.findByMemberNumber(item.getMemberNumber())
                    .orElseThrow(() -> new RuntimeException("Member not found: " + item.getMemberNumber()));
                
                Map<String, Object> memberEligibilityCheck = validateMemberEligibility(member, item.getAmount());
                boolean memberEligible = (boolean) memberEligibilityCheck.get("isEligible");
                
                if (!memberEligible) {
                    // Member not eligible - flag this item
                    Map<String, Object> flagged = new HashMap<>();
                    flagged.put("itemId", itemId);
                    flagged.put("memberNumber", item.getMemberNumber());
                    flagged.put("loanAmount", item.getAmount());
                    flagged.put("status", "FLAGGED");
                    flagged.put("reason", "Member eligibility check failed");
                    flagged.put("details", memberEligibilityCheck.get("errors"));
                    item.setStatus("FLAGGED");
                    bulkLoanItemRepository.save(item);
                    flaggedItems.add(flagged);
                    continue;
                }
                
                // Step 3: Validate guarantor eligibility
                List<Long> guarantorIds = new ArrayList<>();
                if (item.getGuarantor1() != null && !item.getGuarantor1().isEmpty()) {
                    Member g1 = memberRepository.findByMemberNumber(item.getGuarantor1())
                        .orElseThrow(() -> new RuntimeException("Guarantor 1 not found: " + item.getGuarantor1()));
                    guarantorIds.add(g1.getId());
                }
                if (item.getGuarantor2() != null && !item.getGuarantor2().isEmpty()) {
                    Member g2 = memberRepository.findByMemberNumber(item.getGuarantor2())
                        .orElseThrow(() -> new RuntimeException("Guarantor 2 not found: " + item.getGuarantor2()));
                    guarantorIds.add(g2.getId());
                }
                
                List<GuarantorValidationService.GuarantorValidationResult> guarantorResults = 
                    guarantorValidationService.validateAllGuarantors(guarantorIds, item.getAmount());
                
                long eligibleGuarantors = guarantorResults.stream()
                    .filter(GuarantorValidationService.GuarantorValidationResult::isEligible)
                    .count();
                long totalGuarantors = guarantorResults.size();
                
                if (eligibleGuarantors == totalGuarantors) {
                    // All guarantors eligible - APPROVE
                    item.setStatus("APPROVED");
                    bulkLoanItemRepository.save(item);
                    
                    Map<String, Object> approved = new HashMap<>();
                    approved.put("itemId", itemId);
                    approved.put("memberNumber", item.getMemberNumber());
                    approved.put("loanAmount", item.getAmount());
                    approved.put("status", "APPROVED");
                    approved.put("approvedBy", approver.getUsername());
                    approved.put("approvedAt", LocalDateTime.now());
                    approvedItems.add(approved);
                } else if (eligibleGuarantors > 0) {
                    // Some guarantors eligible - FLAG for review
                    item.setStatus("FLAGGED");
                    bulkLoanItemRepository.save(item);
                    
                    Map<String, Object> flagged = new HashMap<>();
                    flagged.put("itemId", itemId);
                    flagged.put("memberNumber", item.getMemberNumber());
                    flagged.put("loanAmount", item.getAmount());
                    flagged.put("status", "FLAGGED");
                    flagged.put("reason", "Partial guarantor eligibility");
                    flagged.put("eligibleGuarantors", eligibleGuarantors);
                    flagged.put("totalGuarantors", totalGuarantors);
                    flaggedItems.add(flagged);
                } else {
                    // No guarantors eligible - FLAG
                    item.setStatus("FLAGGED");
                    bulkLoanItemRepository.save(item);
                    
                    Map<String, Object> flagged = new HashMap<>();
                    flagged.put("itemId", itemId);
                    flagged.put("memberNumber", item.getMemberNumber());
                    flagged.put("loanAmount", item.getAmount());
                    flagged.put("status", "FLAGGED");
                    flagged.put("reason", "No eligible guarantors");
                    flaggedItems.add(flagged);
                }
            } catch (Exception e) {
                Map<String, Object> error = new HashMap<>();
                error.put("itemId", itemId);
                error.put("status", "ERROR");
                error.put("error", e.getMessage());
                flaggedItems.add(error);
            }
        }
        
        result.put("approvedCount", approvedItems.size());
        result.put("flaggedCount", flaggedItems.size());
        result.put("approvedItems", approvedItems);
        result.put("flaggedItems", flaggedItems);
        result.put("totalProcessed", itemIds.size());
        
        return result;
    }

    /**
     * Rollback a completed batch using the BatchRollbackService.
     * Delegates to the batch rollback service which handles all the complexity.
     */
    public Map<String, Object> rollbackBatch(Long batchId, User deletedBy, String reason) {
        BulkBatch batch = getBatchById(batchId);
        if (BulkBatchReversalService.supports(batch.getBatchType())) {
            return batchReversalService.reverse(batchId, deletedBy, reason);
        }
        return batchRollbackService.rollbackBatch(batchId, deletedBy, reason);
    }

    /** What reversing this upload would do, and anything that stops it - changes nothing. */
    public Map<String, Object> previewReversal(Long batchId) {
        BulkBatch batch = getBatchById(batchId);
        if (!BulkBatchReversalService.supports(batch.getBatchType())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("batchNumber", batch.getBatchNumber());
            m.put("batchType", batch.getBatchType());
            if ("LOAN_MIGRATION".equals(batch.getBatchType())) {
                return batchRollbackService.preview(batchId);
            }
            m.put("canReverse", false);
            m.put("blockers", new ArrayList<String>(List.of("Reversal is not available for this upload type.")));
            m.put("summary", new LinkedHashMap<String, Object>());
            return m;
        }
        return batchReversalService.preview(batchId);
    }
}
