package com.minet.sacco.controller;

import com.minet.sacco.dto.ApiResponse;
import com.minet.sacco.entity.User;
import com.minet.sacco.service.JournalService;
import com.minet.sacco.service.JournalService.JournalException;
import com.minet.sacco.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** Double-entry journal API. Approved entries cannot be edited or deleted: there is deliberately no PUT/DELETE here. */
@RestController
@RequestMapping("/api/gl/journal")
public class JournalController {

    private static final String VIEW = "hasAnyRole('ADMIN','TREASURER','AUDITOR','CREDIT_COMMITTEE')";
    private static final String POST = "hasAnyRole('ADMIN','TREASURER')";
    /** Who may approve is a setting (journal_settings.approver_roles); the service enforces it. */
    private static final String APPROVE = "hasAnyRole('ADMIN','TREASURER','AUDITOR','CREDIT_COMMITTEE')";
    private static final String ADMIN = "hasRole('ADMIN')";

    @Autowired private JournalService journal;
    @Autowired private com.minet.sacco.service.JournalPostingService posting;

    @GetMapping("/settings")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> settings() { return ok("Journal settings", journal.settings()); }

    @PutMapping("/settings")
    @PreAuthorize(ADMIN)
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateSettings(@RequestBody Map<String, Object> body) {
        try {
            @SuppressWarnings("unchecked") List<String> roles = (List<String>) body.get("approverRoles");
            Object locked = body.get("lockedThrough");
            return ok("Settings saved", journal.updateSettings(roles, locked == null ? null : locked.toString()));
        } catch (Exception e) { return fail(e); }
    }

    @GetMapping("/rules")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> rules() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rules", posting.rules());
        out.put("loanProducts", posting.loanProductAccounts());
        return ok("Posting rules", out);
    }

    @PutMapping("/rules/{key}")
    @PreAuthorize(ADMIN)
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateRule(@PathVariable String key, @RequestBody Map<String, Object> body) {
        try {
            posting.updateRule(key, String.valueOf(body.get("debitCode")), String.valueOf(body.get("creditCode")), !Boolean.FALSE.equals(body.get("enabled")));
            return rules();
        } catch (Exception e) { return fail(e); }
    }

    @PutMapping("/loan-products/{productId}")
    @PreAuthorize(ADMIN)
    public ResponseEntity<ApiResponse<Map<String, Object>>> setLoanProduct(@PathVariable Long productId, @RequestBody Map<String, Object> body) {
        try {
            Object code = body.get("glCode");
            posting.setLoanProductAccount(productId, code == null ? null : code.toString());
            return rules();
        } catch (Exception e) { return fail(e); }
    }

    @GetMapping("/unposted")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> unposted() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", posting.countUnposted().get("unposted"));
        out.put("rows", posting.unposted(500));
        return ok("Transactions not yet in the ledger", out);
    }

    /** Ledger vs the system's own records (member savings, shares, loan book), with the members that differ. */
    @GetMapping("/reconcile")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> reconcile() {
        try { return ok("Reconciliation", posting.reconcile()); } catch (Exception e) { return fail(e); }
    }

    /** Moves loan balances so each loan type (Normal, Emergency 1, Emergency 2) sits on its own ledger account. */
    @PostMapping("/loans/reallocate")
    @PreAuthorize(POST)
    public ResponseEntity<ApiResponse<Map<String, Object>>> reallocateLoans(Authentication auth) {
        try { return ok("Loan balances moved to their own accounts", posting.reallocateLoans(me(auth).getId())); } catch (Exception e) { return fail(e); }
    }

    @PostMapping("/unposted/post")
    @PreAuthorize(POST)
    public ResponseEntity<ApiResponse<Map<String, Object>>> postUnposted() {
        try { return ok("Posted", posting.postAllReady()); } catch (Exception e) { return fail(e); }
    }

    @GetMapping("/balance-sheet")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> balanceSheet(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asAt) {
        return ok("Balance sheet", journal.balanceSheet(asAt));
    }

    @GetMapping("/income-statement")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> incomeStatement(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ok("Income statement", journal.incomeStatement(from, to));
    }
    @Autowired private UserService userService;

    private User me(Authentication auth) {
        return userService.getUserByUsername(auth.getName()).orElseThrow(() -> new JournalException("User not found."));
    }

    private <T> ResponseEntity<ApiResponse<T>> fail(Exception e) {
        if (e instanceof JournalException je && je.getProblems().size() > 1) {
            // all problems at once, one per line, so the user can fix them in a single pass
            return ResponseEntity.badRequest().body(ApiResponse.error(String.join("\n", je.getProblems())));
        }
        return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage() == null ? "Request failed." : e.getMessage()));
    }

    private <T> ResponseEntity<ApiResponse<T>> ok(String msg, T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(msg, data));
    }

    @GetMapping("/accounts")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> accounts() {
        return ok("Accounts", journal.accounts());
    }

    /** Dry run used by the form to show exactly why an entry cannot be saved, without saving anything. */
    @PostMapping("/validate")
    @PreAuthorize(POST)
    public ResponseEntity<ApiResponse<Map<String, Object>>> validate(@RequestBody JournalService.EntryIn in) {
        List<String> problems = journal.validate(in);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("valid", problems.isEmpty());
        out.put("problems", problems);
        return ok(problems.isEmpty() ? "Entry is balanced and valid" : "Entry has problems", out);
    }

    @PostMapping
    @PreAuthorize(POST)
    public ResponseEntity<ApiResponse<Map<String, Object>>> create(@RequestBody JournalService.EntryIn in, Authentication auth) {
        try { return ok("Journal entry submitted for approval", journal.create(in, me(auth))); }
        catch (Exception e) { return fail(e); }
    }

    @GetMapping
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer accountId,
            @RequestParam(required = false) String memberNumber,
            @RequestParam(required = false) String q) {
        return ok("Journal entries", journal.list(status, from, to, accountId, memberNumber, q));
    }

    @GetMapping("/{id}")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> get(@PathVariable Long id) {
        try { return ok("Journal entry", journal.get(id)); } catch (Exception e) { return fail(new JournalException("Journal entry not found.")); }
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize(APPROVE)
    public ResponseEntity<ApiResponse<Map<String, Object>>> approve(@PathVariable Long id, Authentication auth) {
        try { return ok("Entry approved and posted", journal.approve(id, me(auth))); } catch (Exception e) { return fail(e); }
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize(APPROVE)
    public ResponseEntity<ApiResponse<Map<String, Object>>> reject(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body, Authentication auth) {
        try { return ok("Entry rejected", journal.reject(id, me(auth), body == null ? null : body.get("reason"))); } catch (Exception e) { return fail(e); }
    }

    @PostMapping("/{id}/reverse")
    @PreAuthorize(POST)
    public ResponseEntity<ApiResponse<Map<String, Object>>> reverse(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body, Authentication auth) {
        try { return ok("Reversal submitted for approval", journal.reverse(id, me(auth), body == null ? null : body.get("reason"))); } catch (Exception e) { return fail(e); }
    }

    @GetMapping("/ledger/{accountId}")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> ledger(@PathVariable Integer accountId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        try { return ok("Account ledger", journal.accountLedger(accountId, from, to)); } catch (Exception e) { return fail(e); }
    }

    @GetMapping("/member-ledger/{memberNumber}")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> memberLedger(@PathVariable String memberNumber,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        try { return ok("Member ledger", journal.memberLedger(memberNumber, from, to)); } catch (Exception e) { return fail(e); }
    }

    @GetMapping("/trial-balance")
    @PreAuthorize(VIEW)
    public ResponseEntity<ApiResponse<Map<String, Object>>> trialBalance(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asAt,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from) {
        try { return ok("Trial balance", journal.trialBalance(from, asAt)); } catch (Exception e) { return fail(e); }
    }

    /** type = register | ledger | member | trial-balance ; format = xlsx | csv */
    @GetMapping("/export")
    @PreAuthorize(VIEW)
    @SuppressWarnings("unchecked")
    public ResponseEntity<byte[]> export(@RequestParam String type,
            @RequestParam(defaultValue = "xlsx") String format,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asAt,
            @RequestParam(required = false) Integer accountId,
            @RequestParam(required = false) String memberNumber) throws Exception {

        String title; List<String> headers; List<List<Object>> rows = new ArrayList<>();
        switch (type) {
            case "register" -> {
                title = "Journal Register"; headers = JournalService.REGISTER_HEADERS;
                rows = journal.registerRows(journal.list(status, from, to, accountId, memberNumber, null));
            }
            case "ledger" -> {
                if (accountId == null) throw new JournalException("accountId is required for a ledger export.");
                Map<String, Object> l = journal.accountLedger(accountId, from, to);
                Map<String, Object> a = (Map<String, Object>) l.get("account");
                title = "Ledger " + a.get("code") + " " + a.get("name");
                headers = List.of("Date", "Entry No", "Description", "Reference", "Source", "Debit", "Credit", "Balance", "Narration", "Member No", "Member");
                rows.add(Arrays.asList("", "", "Opening balance", "", "", null, null, l.get("openingBalance"), "", "", ""));
                for (Map<String, Object> r : (List<Map<String, Object>>) l.get("rows"))
                    rows.add(Arrays.asList(String.valueOf(r.get("entry_date")), r.get("entry_number"), r.get("description"), r.get("reference"), r.get("source_type"),
                            r.get("debit"), r.get("credit"), r.get("balance"), r.get("narration"), r.get("member_number"), r.get("member_name")));
                rows.add(Arrays.asList("", "", "Closing balance", "", "", l.get("totalDebit"), l.get("totalCredit"), l.get("closingBalance"), "", "", ""));
            }
            case "member" -> {
                Map<String, Object> l = journal.memberLedger(memberNumber, from, to);
                Map<String, Object> m = (Map<String, Object>) l.get("member");
                title = "Member Ledger " + m.get("member_number") + " " + m.get("full_name");
                headers = List.of("Date", "Entry No", "Description", "Source", "Account Code", "Account", "Debit", "Credit", "Narration");
                for (Map<String, Object> r : (List<Map<String, Object>>) l.get("rows"))
                    rows.add(Arrays.asList(String.valueOf(r.get("entry_date")), r.get("entry_number"), r.get("description"), r.get("source_type"),
                            r.get("account_code"), r.get("account_name"), r.get("debit"), r.get("credit"), r.get("narration")));
            }
            case "trial-balance" -> {
                Map<String, Object> t = journal.trialBalance(from, asAt);
                if (from != null) {
                    title = "Trial Balance " + from + " to " + t.get("asAt");
                    headers = List.of("Code", "Account", "Type", "Opening Dr", "Opening Cr", "Period Dr", "Period Cr", "Closing Dr", "Closing Cr");
                    for (Map<String, Object> r : (List<Map<String, Object>>) t.get("rows"))
                        rows.add(Arrays.asList(r.get("code"), r.get("name"), r.get("account_type"), r.get("opening_debit"), r.get("opening_credit"),
                                r.get("period_debit"), r.get("period_credit"), r.get("debit_balance"), r.get("credit_balance")));
                    rows.add(Arrays.asList("", "TOTAL", "", t.get("openingDebit"), t.get("openingCredit"), t.get("periodDebit"), t.get("periodCredit"), t.get("totalDebit"), t.get("totalCredit")));
                    rows.add(Arrays.asList("", Boolean.TRUE.equals(t.get("balanced")) ? "BALANCED" : "OUT OF BALANCE by " + t.get("difference"), "", null, null, null, null, null, null));
                } else {
                    title = "Trial Balance as at " + t.get("asAt");
                    headers = List.of("Code", "Account", "Type", "Debit", "Credit");
                    for (Map<String, Object> r : (List<Map<String, Object>>) t.get("rows"))
                        rows.add(Arrays.asList(r.get("code"), r.get("name"), r.get("account_type"), r.get("debit_balance"), r.get("credit_balance")));
                    rows.add(Arrays.asList("", "TOTAL", "", t.get("totalDebit"), t.get("totalCredit")));
                    rows.add(Arrays.asList("", Boolean.TRUE.equals(t.get("balanced")) ? "BALANCED" : "OUT OF BALANCE by " + t.get("difference"), "", null, null));
                }
            }
            case "balance-sheet" -> {
                Map<String, Object> b = journal.balanceSheet(asAt);
                title = "Balance Sheet as at " + b.get("asAt");
                headers = List.of("Section", "Code", "Account", "Amount (KES)");
                for (String sec : new String[]{"assets", "liabilities", "equity"}) {
                    for (Map<String, Object> r : (List<Map<String, Object>>) b.get(sec))
                        rows.add(Arrays.asList(sec.toUpperCase(), r.get("code"), r.get("name"), r.get("amount")));
                    rows.add(Arrays.asList("", "", "TOTAL " + sec.toUpperCase(), b.get("total" + Character.toUpperCase(sec.charAt(0)) + sec.substring(1))));
                }
                rows.add(Arrays.asList("", "", "Surplus not yet closed to reserves", b.get("surplusNotClosed")));
                rows.add(Arrays.asList("", "", "TOTAL LIABILITIES AND EQUITY", b.get("totalLiabilitiesAndEquity")));
                rows.add(Arrays.asList("", "", Boolean.TRUE.equals(b.get("balanced")) ? "BALANCED" : "OUT OF BALANCE by " + b.get("difference"), null));
            }
            case "income-statement" -> {
                Map<String, Object> s = journal.incomeStatement(from, to);
                title = "Income Statement " + (from == null ? "to " : from + " to ") + s.get("to");
                headers = List.of("Section", "Code", "Account", "Amount (KES)");
                for (Map<String, Object> r : (List<Map<String, Object>>) s.get("revenue")) rows.add(Arrays.asList("REVENUE", r.get("code"), r.get("name"), r.get("amount")));
                rows.add(Arrays.asList("", "", "TOTAL REVENUE", s.get("totalRevenue")));
                for (Map<String, Object> r : (List<Map<String, Object>>) s.get("expenses")) rows.add(Arrays.asList("EXPENSES", r.get("code"), r.get("name"), r.get("amount")));
                rows.add(Arrays.asList("", "", "TOTAL EXPENSES", s.get("totalExpenses")));
                rows.add(Arrays.asList("", "", "SURPLUS / (DEFICIT)", s.get("surplus")));
            }
            default -> throw new JournalException("Unknown export type.");
        }
        String base = type + "-" + LocalDate.now();
        boolean csv = "csv".equalsIgnoreCase(format);
        byte[] bytes = csv ? journal.toCsv(headers, rows) : journal.toExcel(title, headers, rows);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"journal-" + base + (csv ? ".csv" : ".xlsx") + "\"")
                .contentType(csv ? MediaType.parseMediaType("text/csv; charset=UTF-8")
                        : MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(bytes);
    }
}
