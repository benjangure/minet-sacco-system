package com.minet.sacco.service;

import com.minet.sacco.entity.BulkTransactionItem;
import com.minet.sacco.entity.BulkMemberItem;
import com.minet.sacco.entity.BulkLoanItem;
import com.minet.sacco.entity.BulkDisbursementItem;
import com.minet.sacco.entity.FundConfiguration;
import com.minet.sacco.repository.FundConfigurationRepository;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Service
public class ExcelParserService {

    @Autowired
    private FundConfigurationRepository fundConfigurationRepository;

    public List<BulkTransactionItem> parseMonthlyContributions(MultipartFile file) throws IOException {
        List<BulkTransactionItem> items = new ArrayList<>();
        List<FundConfiguration> enabledFunds = fundConfigurationRepository.findByEnabledTrueOrderByDisplayOrderAsc();
        
        try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);
            
            // Optional "Date" column: found by its header name so it can sit anywhere in the sheet
            int dateCol = -1;
            Row headerRow = sheet.getRow(0);
            if (headerRow != null) {
                for (Cell h : headerRow) {
                    String name = getCellValueAsString(h);
                    if (name != null && (name.trim().equalsIgnoreCase("Date")
                            || name.trim().equalsIgnoreCase("Transaction Date")
                            || name.trim().equalsIgnoreCase("Payment Date"))) {
                        dateCol = h.getColumnIndex();
                        break;
                    }
                }
            }

            // Skip header row
            int rowNumber = 1;
            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue; // Skip header

                BulkTransactionItem item = new BulkTransactionItem();
                item.setRowNumber(rowNumber++);
                if (dateCol >= 0) {
                    java.time.LocalDate rowDate = parseDateCell(row.getCell(dateCol));
                    if (rowDate != null && rowDate.isAfter(java.time.LocalDate.now())) {
                        throw new RuntimeException("Row " + (row.getRowNum() + 1) + ": the date " + rowDate + " is in the future.");
                    }
                    item.setTransactionDate(rowDate);
                }
                
                int colIndex = 0;
                
                // Column 0: Employee ID (always present)
                Cell employeeIdCell = row.getCell(colIndex++);
                if (employeeIdCell != null) {
                    item.setMemberNumber(getCellValueAsString(employeeIdCell));  // Store as memberNumber for now, will be used to lookup by employeeId
                }
                
                // Column 1: Savings (always present)
                Cell savingsCell = row.getCell(colIndex++);
                if (savingsCell != null) {
                    item.setSavingsAmount(getCellValueAsBigDecimal(savingsCell));
                }
                
                // Column 2: Shares (always present)
                Cell sharesCell = row.getCell(colIndex++);
                if (sharesCell != null) {
                    item.setSharesAmount(getCellValueAsBigDecimal(sharesCell));
                }
                
                // Column 3: Loan Repayment (always present)
                Cell loanRepaymentCell = row.getCell(colIndex++);
                if (loanRepaymentCell != null) {
                    item.setLoanRepaymentAmount(getCellValueAsBigDecimal(loanRepaymentCell));
                }
                
                // Column 4: Loan Number (always present)
                Cell loanNumberCell = row.getCell(colIndex++);
                if (loanNumberCell != null) {
                    item.setLoanNumber(getCellValueAsString(loanNumberCell));
                }

                // Column 5: Loan Repayment Principal Amount (optional)
                if (colIndex < row.getLastCellNum()) {
                    Cell principalCell = row.getCell(colIndex++);
                    if (principalCell != null) {
                        item.setLoanRepaymentPrincipalAmount(getCellValueAsBigDecimal(principalCell));
                    }
                } else {
                    colIndex++; // Skip if column doesn't exist
                }

                // Column 6: Loan Repayment Interest Amount (optional)
                if (colIndex < row.getLastCellNum()) {
                    Cell interestCell = row.getCell(colIndex++);
                    if (interestCell != null) {
                        item.setLoanRepaymentInterestAmount(getCellValueAsBigDecimal(interestCell));
                    }
                } else {
                    colIndex++; // Skip if column doesn't exist
                }

                // Column 7: Loan Repayment Payment Method (optional, defaults to SALARY_DEDUCTION)
                if (colIndex < row.getLastCellNum()) {
                    Cell paymentMethodCell = row.getCell(colIndex++);
                    if (paymentMethodCell != null) {
                        String paymentMethod = getCellValueAsString(paymentMethodCell);
                        if (paymentMethod != null && !paymentMethod.trim().isEmpty()) {
                            item.setLoanRepaymentPaymentMethod(paymentMethod.trim().toUpperCase());
                        }
                    }
                } else {
                    colIndex++; // Skip if column doesn't exist
                }

                // Column 8: Loan Repayment Reference Number (optional)
                if (colIndex < row.getLastCellNum()) {
                    Cell referenceNumberCell = row.getCell(colIndex++);
                    if (referenceNumberCell != null) {
                        String referenceNumber = getCellValueAsString(referenceNumberCell);
                        if (referenceNumber != null && !referenceNumber.trim().isEmpty()) {
                            item.setLoanRepaymentReferenceNumber(referenceNumber.trim());
                        }
                    }
                } else {
                    colIndex++; // Skip if column doesn't exist
                }

                // If principal / interest were supplied but total repayment amount was omitted, set the total.
                if ((item.getLoanRepaymentAmount() == null || item.getLoanRepaymentAmount().compareTo(BigDecimal.ZERO) == 0)
                        && (item.getLoanRepaymentPrincipalAmount().compareTo(BigDecimal.ZERO) > 0
                        || item.getLoanRepaymentInterestAmount().compareTo(BigDecimal.ZERO) > 0)) {
                    item.setLoanRepaymentAmount(
                            item.getLoanRepaymentPrincipalAmount().add(item.getLoanRepaymentInterestAmount())
                    );
                }
                
                // Dynamic columns based on enabled funds
                for (FundConfiguration fund : enabledFunds) {
                    Cell fundCell = row.getCell(colIndex++);
                    BigDecimal amount = fundCell != null ? getCellValueAsBigDecimal(fundCell) : BigDecimal.ZERO;
                    
                    switch (fund.getFundType()) {
                        case "BENEVOLENT_FUND":
                            item.setBenevolentFundAmount(amount);
                            break;
                        case "DEVELOPMENT_FUND":
                            item.setDevelopmentFundAmount(amount);
                            break;
                        case "SCHOOL_FEES":
                            item.setSchoolFeesAmount(amount);
                            break;
                        case "HOLIDAY_FUND":
                            item.setHolidayFundAmount(amount);
                            break;
                        case "EMERGENCY_FUND":
                            item.setEmergencyFundAmount(amount);
                            break;
                    }
                }
                
                // Only add if member number is present
                if (item.getMemberNumber() != null && !item.getMemberNumber().trim().isEmpty()) {
                    items.add(item);
                }
            }
        }
        
        return items;
    }
    public List<BulkMemberItem> parseMemberRegistration(MultipartFile file) throws IOException {
        List<BulkMemberItem> items = new ArrayList<>();
        
        try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);
            
            int rowNumber = 1;
            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue;
                
                BulkMemberItem item = new BulkMemberItem();
                item.setRowNumber(rowNumber++);
                
                // Parse Full Name (col 0) - split into first name and generate full name
                String fullName = getCellValueAsString(row.getCell(0));
                if (fullName != null && !fullName.trim().isEmpty()) {
                    fullName = fullName.trim();
                    item.setFullName(fullName);
                    
                    // Extract first name (first word of full name)
                    String[] nameParts = fullName.split("\\s+", 2);
                    item.setFirstName(nameParts[0]);
                }
                
                item.setEmail(getCellValueAsString(row.getCell(1)));
                item.setPhone(getCellValueAsString(row.getCell(2)));
                item.setNationalId(getCellValueAsString(row.getCell(3)));
                
                // Parse date of birth - handle Excel date cells and multiple formats
                Cell dobCell = row.getCell(4);
                if (dobCell != null) {
                    java.time.LocalDate parsedDate = parseDateCell(dobCell);
                    if (parsedDate != null) {
                        item.setDateOfBirth(parsedDate);
                    }
                }
                
                item.setDepartment(getCellValueAsString(row.getCell(5)));
                item.setEmployeeId(getCellValueAsString(row.getCell(6)));
                item.setEmployer(getCellValueAsString(row.getCell(7)));
                item.setBank(getCellValueAsString(row.getCell(8)));
                item.setBankAccount(getCellValueAsString(row.getCell(9)));
                item.setBankBranch(getCellValueAsString(row.getCell(10)));
                item.setNextOfKin(getCellValueAsString(row.getCell(11)));
                item.setNokPhone(getCellValueAsString(row.getCell(12)));
                item.setNokRelationship(getCellValueAsString(row.getCell(13)));

                // Parse date joined (optional - defaults to today if blank)
                Cell dateJoinedCell = row.getCell(14);
                if (dateJoinedCell != null) {
                    java.time.LocalDate parsedDateJoined = parseDateCell(dateJoinedCell);
                    if (parsedDateJoined != null) {
                        item.setDateJoined(parsedDateJoined);
                    }
                }

                // Opening savings balance (col 15, optional - defaults to 0 if blank)
                item.setOpeningSavingsBalance(getCellValueAsBigDecimal(row.getCell(15)));

                // Opening shares balance (col 16, optional - defaults to 3000 if blank)
                item.setOpeningSharesBalance(getCellValueAsBigDecimal(row.getCell(16)));
                
                // Keep a row that has a name (new member) OR an Employee ID (existing member whose
                // details / opening balances are being loaded). Fully blank rows are skipped.
                boolean hasName = item.getFullName() != null && !item.getFullName().trim().isEmpty();
                boolean hasEmployeeId = item.getEmployeeId() != null && !item.getEmployeeId().trim().isEmpty();
                if (hasName || hasEmployeeId) {
                    items.add(item);
                }
            }
        }
        
        return items;
    }
    
    private java.time.LocalDate parseDateCell(Cell cell) {
        if (cell == null) return null;
        
        try {
            // First, try to get the date directly if it's a DATE cell type
            if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
                java.util.Date date = cell.getDateCellValue();
                if (date != null) {
                    return date.toInstant().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
                }
            }
            
            // DEFINITIVE APPROACH: Use DataFormatter to get the formatted date string
            // This is what Excel actually displays, which we can then parse
            org.apache.poi.ss.usermodel.DataFormatter formatter = new org.apache.poi.ss.usermodel.DataFormatter();
            String cellValue = formatter.formatCellValue(cell);
            
            if (cellValue == null || cellValue.trim().isEmpty()) {
                return null;
            }
            
            cellValue = cellValue.trim();
            
            // Try to parse the formatted value with multiple date formats
            java.time.format.DateTimeFormatter[] dateFormatters = {
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd"),
                java.time.format.DateTimeFormatter.ofPattern("M/d/yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("MM/dd/yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("d/M/yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd"),
                java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("d-M-yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("M-d-yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("MM-dd-yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("d.M.yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"),
                java.time.format.DateTimeFormatter.ofPattern("yyyy.MM.dd"),
            };
            
            for (java.time.format.DateTimeFormatter dtf : dateFormatters) {
                try {
                    return java.time.LocalDate.parse(cellValue, dtf);
                } catch (Exception e) {
                    // Try next format
                }
            }
            
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    public List<BulkLoanItem> parseLoanApplications(MultipartFile file) throws IOException {
        List<BulkLoanItem> items = new ArrayList<>();
        
        try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);
            
            int rowNumber = 1;
            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue;
                
                BulkLoanItem item = new BulkLoanItem();
                item.setRowNumber(rowNumber++);
                
                item.setMemberNumber(getCellValueAsString(row.getCell(0)));
                item.setLoanProductName(getCellValueAsString(row.getCell(1)));
                item.setAmount(getCellValueAsBigDecimal(row.getCell(2)));
                item.setTermMonths(getCellValueAsInteger(row.getCell(3)));
                item.setPurpose(getCellValueAsString(row.getCell(4)));
                item.setGuarantor1(getCellValueAsString(row.getCell(5)));
                item.setGuarantor2(getCellValueAsString(row.getCell(6)));
                item.setGuarantor3(getCellValueAsString(row.getCell(7)));
                
                if (item.getMemberNumber() != null && !item.getMemberNumber().trim().isEmpty()) {
                    items.add(item);
                }
            }
        }
        
        return items;
    }
    
    public List<BulkDisbursementItem> parseLoanDisbursements(MultipartFile file) throws IOException {
        List<BulkDisbursementItem> items = new ArrayList<>();
        
        try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);
            
            int rowNumber = 1;
            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue;
                
                BulkDisbursementItem item = new BulkDisbursementItem();
                item.setRowNumber(rowNumber++);
                
                item.setLoanNumber(getCellValueAsString(row.getCell(0)));
                item.setDisbursementAmount(getCellValueAsBigDecimal(row.getCell(1)));
                item.setDisbursementAccount(getCellValueAsString(row.getCell(2)));
                
                if (item.getLoanNumber() != null && !item.getLoanNumber().trim().isEmpty()) {
                    items.add(item);
                }
            }
        }
        
        return items;
    }
    
    public List<com.minet.sacco.entity.LoanMigrationItem> parseLoanMigration(MultipartFile file) throws IOException {
        List<com.minet.sacco.entity.LoanMigrationItem> items = new ArrayList<>();

        try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);

            int rowNumber = 1;
            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue; // skip header

                // Col 0: Loan Number (blank = CREATE, populated = UPDATE)
                String loanNumber = getCellValueAsString(row.getCell(0));
                
                // Col 1: Employee ID
                String employeeId = getCellValueAsString(row.getCell(1));
                
                // Skip row only if BOTH Loan Number and Employee ID are empty
                if ((loanNumber == null || loanNumber.trim().isEmpty()) && 
                    (employeeId == null || employeeId.trim().isEmpty())) continue;

                com.minet.sacco.entity.LoanMigrationItem item = new com.minet.sacco.entity.LoanMigrationItem();
                item.setRowNumber(rowNumber++);

                if (loanNumber != null && !loanNumber.trim().isEmpty()) {
                    item.setLoanNumber(loanNumber.trim());
                }
                item.setEmployeeId(employeeId != null ? employeeId.trim() : null);
                // Col 2: Loan Product Name
                item.setLoanProductName(getCellValueAsString(row.getCell(2)));
                // Col 3: Principal Amount
                item.setPrincipalAmount(getCellValueAsBigDecimal(row.getCell(3)));
                // Col 4: Term (Months)
                item.setTermMonths(getCellValueAsInteger(row.getCell(4)));
                // Col 5: Interest Rate (optional)
                BigDecimal rate = getCellValueAsBigDecimal(row.getCell(5));
                if (rate != null && rate.compareTo(BigDecimal.ZERO) > 0) {
                    item.setInterestRate(rate);
                }
                // Col 6: Disbursement Date
                item.setDisbursementDate(parseDateCell(row.getCell(6)));
                // Col 7: Loan Status
                String status = getCellValueAsString(row.getCell(7));
                item.setLoanStatus(status != null ? status.trim().toUpperCase() : null);
                // Col 8: Outstanding Balance
                item.setOutstandingBalance(getCellValueAsBigDecimal(row.getCell(8)));
                // Col 9: Interest Collected (optional - for historical loans that already collected interest)
                item.setInterestCollected(getCellValueAsBigDecimal(row.getCell(9)));
                // Col 10: Guarantorship Type
                String gType = getCellValueAsString(row.getCell(10));
                item.setGuarantorshipType(gType != null ? gType.trim().toUpperCase() : null);
                // Col 11-22: Guarantors (6 pairs of Employee ID + Pledge Amount)
                item.setGuarantor1EmployeeId(getCellValueAsString(row.getCell(11)));
                item.setGuarantor1PledgeAmount(getCellValueAsBigDecimal(row.getCell(12)));
                item.setGuarantor2EmployeeId(getCellValueAsString(row.getCell(13)));
                item.setGuarantor2PledgeAmount(getCellValueAsBigDecimal(row.getCell(14)));
                item.setGuarantor3EmployeeId(getCellValueAsString(row.getCell(15)));
                item.setGuarantor3PledgeAmount(getCellValueAsBigDecimal(row.getCell(16)));
                item.setGuarantor4EmployeeId(getCellValueAsString(row.getCell(17)));
                item.setGuarantor4PledgeAmount(getCellValueAsBigDecimal(row.getCell(18)));
                item.setGuarantor5EmployeeId(getCellValueAsString(row.getCell(19)));
                item.setGuarantor5PledgeAmount(getCellValueAsBigDecimal(row.getCell(20)));
                item.setGuarantor6EmployeeId(getCellValueAsString(row.getCell(21)));
                item.setGuarantor6PledgeAmount(getCellValueAsBigDecimal(row.getCell(22)));
                // Col 23: Purpose (optional)
                item.setPurpose(getCellValueAsString(row.getCell(23)));

                items.add(item);
            }
        }

        return items;
    }

    private String getCellValueAsString(Cell cell) {
        if (cell == null) return null;
        
        switch (cell.getCellType()) {
            case STRING:
                return cell.getStringCellValue().trim();
            case NUMERIC:
                // Check if it's a date
                if (org.apache.poi.ss.usermodel.DateUtil.isCellDateFormatted(cell)) {
                    java.util.Date date = cell.getDateCellValue();
                    java.time.LocalDate localDate = date.toInstant().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
                    return localDate.toString(); // Returns YYYY-MM-DD format
                }
                return String.valueOf((long) cell.getNumericCellValue());
            case BOOLEAN:
                return String.valueOf(cell.getBooleanCellValue());
            case FORMULA:
                return cell.getCellFormula();
            default:
                return null;
        }
    }
    
    private BigDecimal getCellValueAsBigDecimal(Cell cell) {
        if (cell == null) return BigDecimal.ZERO;
        
        try {
            switch (cell.getCellType()) {
                case NUMERIC:
                    // Round to 2 decimal places to avoid floating point precision issues
                    // e.g. Excel stores 11399.92 as double 11399.920000000001
                    return BigDecimal.valueOf(cell.getNumericCellValue())
                            .setScale(2, java.math.RoundingMode.HALF_UP);
                case STRING:
                    String value = cell.getStringCellValue().trim();
                    if (value.isEmpty()) return BigDecimal.ZERO;
                    // Strip currency prefixes (Ksh, KES, Kes, $, etc.) and thousands commas
                    // e.g. "Ksh 11,399.92" → "11399.92"
                    value = value.replaceAll("(?i)^(ksh|kes|ksh\\.?)\\s*", "")  // remove Ksh/KES prefix
                                 .replaceAll("[,\\s]", "")                        // remove commas and spaces
                                 .trim();
                    if (value.isEmpty()) return BigDecimal.ZERO;
                    return new BigDecimal(value).setScale(2, java.math.RoundingMode.HALF_UP);
                default:
                    return BigDecimal.ZERO;
            }
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }
    
    private Integer getCellValueAsInteger(Cell cell) {
        if (cell == null) return null;
        
        try {
            switch (cell.getCellType()) {
                case NUMERIC:
                    return (int) cell.getNumericCellValue();
                case STRING:
                    String value = cell.getStringCellValue().trim();
                    if (value.isEmpty()) return null;
                    return Integer.parseInt(value);
                default:
                    return null;
            }
        } catch (Exception e) {
            return null;
        }
    }
    
    /**
     * Parse Loan Data Update file (Phase A: Low-risk field editing)
     * Template columns:
     * 1. Employee ID (required)
     * 2. Loan Number (required)
     * 3. Loan Status (optional)
     * 4. Disbursement Date (optional, format: YYYY-MM-DD)
     * 5. Interest Rate (optional, %)
     * 6. Outstanding Balance (optional, KES)
     * 7. Purpose (optional)
     */
    public List<com.minet.sacco.entity.BulkLoanDataUpdateItem> parseLoanDataUpdates(MultipartFile file) throws IOException {
        List<com.minet.sacco.entity.BulkLoanDataUpdateItem> items = new ArrayList<>();

        try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);

            int rowNumber = 1;
            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue; // skip header

                // Employee ID and Loan Number are required
                String employeeId = getCellValueAsString(row.getCell(0));
                String loanNumber = getCellValueAsString(row.getCell(1));
                
                // Skip completely empty rows
                if ((employeeId == null || employeeId.trim().isEmpty()) &&
                    (loanNumber == null || loanNumber.trim().isEmpty())) {
                    continue;
                }

                com.minet.sacco.entity.BulkLoanDataUpdateItem item = 
                    new com.minet.sacco.entity.BulkLoanDataUpdateItem();
                
                item.setRowNumber(rowNumber++);
                item.setEmployeeId(employeeId);
                item.setLoanNumber(loanNumber);
                
                // Phase A fields (all optional)
                item.setLoanStatus(getCellValueAsString(row.getCell(2)));
                item.setDisbursementDate(parseDateCell(row.getCell(3)));
                item.setInterestRate(getCellValueAsBigDecimal(row.getCell(4)));
                item.setOutstandingBalance(getCellValueAsBigDecimal(row.getCell(5)));
                item.setPurpose(getCellValueAsString(row.getCell(6)));

                items.add(item);
            }
        }
        
        return items;
    }
}
