package com.minet.sacco.controller;

import com.minet.sacco.dto.ApiResponse;
import com.minet.sacco.entity.LoanOverpayment;
import com.minet.sacco.entity.User;
import com.minet.sacco.service.LoanOverpaymentService;
import com.minet.sacco.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/**
 * Money received on loans beyond what was owed. Anyone who deals with repayments can SEE the list;
 * only the treasurer (or an administrator) settles or records an overpayment.
 */
@RestController
@RequestMapping("/api/loan-overpayments")
public class LoanOverpaymentController {

    @Autowired private LoanOverpaymentService service;
    @Autowired private UserService userService;

    private User caller(Authentication a) {
        return userService.getUserByUsername(a.getName()).orElseThrow(() -> new RuntimeException("User not found"));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ROLE_TREASURER','ROLE_ADMIN','ROLE_TELLER','ROLE_AUDITOR','ROLE_CREDIT_COMMITTEE')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(@RequestParam(required = false) String status) {
        return ResponseEntity.ok(ApiResponse.success("OK", service.list(status)));
    }

    @PostMapping("/{id}/refund")
    @PreAuthorize("hasAnyRole('ROLE_TREASURER','ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<String>> refund(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body, Authentication auth) {
        try {
            service.refund(id, caller(auth), body == null ? null : body.get("note"));
            return ResponseEntity.ok(ApiResponse.success("Refund recorded. Pay the member and keep the payment reference.", "REFUNDED"));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    @PostMapping("/{id}/move-to-savings")
    @PreAuthorize("hasAnyRole('ROLE_TREASURER','ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<String>> moveToSavings(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body, Authentication auth) {
        try {
            service.moveToSavings(id, caller(auth), body == null ? null : body.get("note"));
            return ResponseEntity.ok(ApiResponse.success("Moved to the member's savings.", "MOVED_TO_SAVINGS"));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    /** Record an overpayment that is not in the system yet (e.g. a loan that shows a minus balance in the ledger). */
    @PostMapping("/record")
    @PreAuthorize("hasAnyRole('ROLE_TREASURER','ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<LoanOverpayment>> record(@RequestBody Map<String, Object> body, Authentication auth) {
        try {
            String loanNumber = body.get("loanNumber") == null ? null : String.valueOf(body.get("loanNumber"));
            BigDecimal amount = body.get("amount") == null ? null : new BigDecimal(String.valueOf(body.get("amount")));
            if (amount == null) throw new RuntimeException("Enter the amount.");
            LocalDate date = body.get("date") == null || String.valueOf(body.get("date")).isBlank() ? null : LocalDate.parse(String.valueOf(body.get("date")).substring(0, 10));
            String note = body.get("note") == null ? null : String.valueOf(body.get("note"));
            boolean onLoan = Boolean.parseBoolean(String.valueOf(body.getOrDefault("alreadyOnLoanAccount", "false")));
            LoanOverpayment o = service.recordManual(loanNumber, amount, date, note, onLoan, caller(auth));
            return ResponseEntity.ok(ApiResponse.success("Overpayment recorded and held for the member.", o));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }
}
