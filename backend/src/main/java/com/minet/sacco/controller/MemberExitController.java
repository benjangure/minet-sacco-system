package com.minet.sacco.controller;

import com.minet.sacco.dto.ApiResponse;
import com.minet.sacco.entity.Member;
import com.minet.sacco.entity.MemberExit;
import com.minet.sacco.entity.User;
import com.minet.sacco.repository.MemberExitRepository;
import com.minet.sacco.repository.MemberRepository;
import com.minet.sacco.repository.UserRepository;
import com.minet.sacco.service.MemberExitService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Maker-checker member exit workflow: Treasurer, Admin or Credit Committee starts an exit;
 * a different Treasurer or Admin approves it, which settles the money. Only the Treasurer changes fee percentages.
 */
@RestController
@RequestMapping("/api/members")
@CrossOrigin
public class MemberExitController {

    @Autowired private MemberExitService memberExitService;
    @Autowired private MemberExitRepository memberExitRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private UserRepository userRepository;

    private static final String VIEW = "hasAnyRole('ADMIN', 'CREDIT_COMMITTEE', 'TREASURER', 'AUDITOR')";

    private User currentUser(Authentication authentication) {
        return userRepository.findByUsername(authentication.getName())
                .orElseThrow(() -> new RuntimeException("User not found: " + authentication.getName()));
    }

    private static boolean isTreasurer(Authentication authentication) {
        return authentication.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_TREASURER"));
    }

    private static <T> ResponseEntity<ApiResponse<T>> run(String message, Supplier<T> action) {
        try {
            return ResponseEntity.ok(ApiResponse.success(message, action.get()));
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    private static BigDecimal number(Object value) {
        if (value == null || value.toString().isBlank()) return null;
        try {
            return new BigDecimal(value.toString().trim().replace(",", ""));
        } catch (NumberFormatException e) {
            throw new RuntimeException("'" + value + "' is not a number");
        }
    }

    private static String text(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? null : v.toString().trim();
    }

    @GetMapping("/exits/all")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<List<MemberExit>>> getAllExits() {
        return run("Exits retrieved", () -> memberExitService.getAllExits());
    }

    @GetMapping("/exits/pending")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<List<MemberExit>>> getPendingExits() {
        return run("Pending exits retrieved", () -> memberExitService.getPendingExits());
    }

    @GetMapping("/exits/approved")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<List<MemberExit>>> getApprovedExits() {
        return run("Approved exits retrieved", () -> memberExitService.getApprovedExits());
    }

    @GetMapping("/exits/fee-rates")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> getRates() {
        return run("Exit fee rates", () -> memberExitService.getRates());
    }

    @PutMapping("/exits/fee-rates")
    @PreAuthorize("hasRole('TREASURER')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> setRates(@RequestBody Map<String, Object> body, Authentication authentication) {
        return run("Exit fee rates saved", () -> memberExitService.setRates(
                number(body.get("staysAtMinet")), number(body.get("leavesMinet")), currentUser(authentication)));
    }

    /** Looks the member up by MEMBER NUMBER (what staff know), then calculates the settlement. */
    @GetMapping("/exits/summary")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> getExitSummary(
            @RequestParam String memberNumber, @RequestParam String exitType,
            @RequestParam(required = false) BigDecimal feeRate, Authentication authentication) {
        return run("Exit summary calculated", () -> {
            Member member = memberRepository.findByMemberNumber(memberNumber.trim())
                    .orElseThrow(() -> new RuntimeException("No member with number " + memberNumber));
            return memberExitService.calculateExitSummary(member.getId(), exitType, isTreasurer(authentication) ? feeRate : null);
        });
    }

    /** Fresh figures for an exit that is waiting for approval. */
    @GetMapping("/exit/{exitId}/summary")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> getPendingSummary(@PathVariable Long exitId) {
        return run("Exit summary calculated", () -> {
            MemberExit exit = memberExitRepository.findById(exitId)
                    .orElseThrow(() -> new RuntimeException("Exit not found"));
            if (exit.getExitType() == null || exit.getFeeRate() == null) {
                throw new RuntimeException("This exit has no exit type or fee yet. Edit it first.");
            }
            return memberExitService.calculateExitSummary(exit.getMember().getId(), exit.getExitType(), exit.getFeeRate());
        });
    }

    @PostMapping("/{memberId}/exit/initiate")
    @PreAuthorize("hasAnyRole('ADMIN', 'CREDIT_COMMITTEE', 'TREASURER')")
    public ResponseEntity<ApiResponse<MemberExit>> initiateExit(
            @PathVariable Long memberId, @RequestBody Map<String, Object> body, Authentication authentication) {
        return run("Member exit started", () -> {
            String reason = text(body, "exitReason");
            if (reason == null || reason.isEmpty()) throw new RuntimeException("Exit reason is required");
            BigDecimal custom = number(body.get("feeRate"));
            if (custom != null && !isTreasurer(authentication)) {
                throw new RuntimeException("Only the Treasurer can change the exit fee percentage");
            }
            return memberExitService.initiateMemberExit(memberId, reason, text(body, "exitType"), custom, currentUser(authentication));
        });
    }

    @PutMapping("/exit/{exitId}")
    @PreAuthorize("hasRole('TREASURER')")
    public ResponseEntity<ApiResponse<MemberExit>> updateExit(
            @PathVariable Long exitId, @RequestBody Map<String, Object> body, Authentication authentication) {
        return run("Exit updated", () -> memberExitService.updatePendingExit(
                exitId, text(body, "exitType"), number(body.get("feeRate")), currentUser(authentication)));
    }

    @DeleteMapping("/exit/{exitId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TREASURER')")
    public ResponseEntity<ApiResponse<String>> cancelExit(@PathVariable Long exitId, Authentication authentication) {
        return run("Exit cancelled", () -> {
            memberExitService.cancelPendingExit(exitId, currentUser(authentication));
            return "cancelled";
        });
    }

    /** Analyse (commit = false) or record (commit = true) members who left before the system was in use. */
    @PostMapping("/exits/past")
    @PreAuthorize("hasAnyRole('ADMIN', 'TREASURER')")
    @SuppressWarnings("unchecked")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> pastExits(
            @RequestBody Map<String, Object> body, Authentication authentication) {
        return run("Past exits checked", () -> memberExitService.recordPastExits(
                (List<Map<String, Object>>) body.get("entries"), Boolean.TRUE.equals(body.get("commit")), currentUser(authentication)));
    }

    @PostMapping("/exit/{exitId}/revert")
    @PreAuthorize("hasAnyRole('ADMIN', 'TREASURER')")
    public ResponseEntity<ApiResponse<MemberExit>> revertExit(
            @PathVariable Long exitId, @RequestBody Map<String, Object> body, Authentication authentication) {
        return run("Member exit reverted", () -> memberExitService.revertMemberExit(
                exitId, text(body, "reason"), currentUser(authentication)));
    }

    @PostMapping("/exit/{exitId}/approve")
    @PreAuthorize("hasAnyRole('ADMIN', 'TREASURER')")
    public ResponseEntity<ApiResponse<MemberExit>> approveExit(
            @PathVariable Long exitId, @RequestBody(required = false) Map<String, Object> body, Authentication authentication) {
        return run("Member exit approved and settled", () -> {
            User approver = currentUser(authentication);
            MemberExit existing = memberExitRepository.findById(exitId)
                    .orElseThrow(() -> new RuntimeException("Exit not found"));
            if (existing.getInitiatedBy() != null && existing.getInitiatedBy().getId().equals(approver.getId())) {
                throw new RuntimeException("You started this exit, so a different Treasurer or Admin must approve it");
            }
            return memberExitService.approveMemberExit(exitId, number(body == null ? null : body.get("depositReceived")),
                    text(body, "depositReference"), text(body, "approvalNotes"), approver);
        });
    }
}
