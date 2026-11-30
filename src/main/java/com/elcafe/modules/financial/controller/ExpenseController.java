package com.elcafe.modules.financial.controller;

import com.elcafe.exception.ResourceNotFoundException;

import com.elcafe.exception.BadRequestException;
import com.elcafe.common.security.service.RestaurantAuthorizationService;
import com.elcafe.modules.financial.dto.ExpenseLedgerFilter;
import com.elcafe.modules.financial.dto.ExpenseLedgerPage;
import com.elcafe.modules.financial.dto.ExpenseRequest;
import com.elcafe.modules.financial.dto.ExpenseResponse;
import com.elcafe.modules.financial.entity.Account;
import com.elcafe.modules.financial.entity.Expense;
import com.elcafe.modules.financial.repository.AccountRepository;
import com.elcafe.modules.financial.service.ExpenseQueryService;
import com.elcafe.modules.financial.service.ExpenseService;
import com.elcafe.modules.order.service.IdempotencyService;
import com.elcafe.modules.restaurant.entity.Restaurant;
import com.elcafe.modules.restaurant.repository.RestaurantRepository;
import com.elcafe.utils.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/v1/financial/expenses")
@RequiredArgsConstructor
public class ExpenseController {

    private final RestaurantAuthorizationService restaurantAuthorizationService;
    private final ExpenseService expenseService;
    private final ExpenseQueryService expenseQueryService;
    private final RestaurantRepository restaurantRepository;
    private final AccountRepository accountRepository;
    private final com.elcafe.modules.pos.shift.service.ShiftEnforcementService shiftEnforcementService;
    private final com.elcafe.modules.pos.shift.repository.EmployeeShiftRepository employeeShiftRepository;
    private final IdempotencyService idempotencyService;

    /** Window for the server-derived fingerprint key when the client sends no header. */
    private static final long FINGERPRINT_WINDOW_SECONDS = 60L;

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<ExpenseResponse>> createExpense(
            @Valid @RequestBody ExpenseRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        // Enforce active shift for operators/waiters
        shiftEnforcementService.requireActiveShift();

        log.info("Creating expense for restaurant: {}", request.getRestaurantId());
        restaurantAuthorizationService.checkAccess(request.getRestaurantId());

        // The mobile app retries on flaky restaurant Wi-Fi, which produced
        // duplicate expense rows. Route every create through the existing
        // IdempotencyService:
        //   * if the client sent an Idempotency-Key header, use it;
        //   * otherwise derive a per-user 60s fingerprint of the payload so
        //     naive retries still collide and return the original result.
        String key = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? idempotencyKey
                : buildFingerprintKey(request);

        IdempotencyService.IdempotentResult<ExpenseResponse> idemResult =
                idempotencyService.executeIdempotently(
                        key,
                        "EXPENSE_CREATE",
                        request,
                        () -> performCreate(request),
                        ExpenseResponse.class);

        ExpenseResponse body = idemResult.result();
        String message = idemResult.fromCache()
                ? "Expense already created (duplicate request ignored)"
                : "Expense created successfully";

        // We keep the 201 status on cache hits too — the resource exists either
        // way, and changing the status code would break clients that branch on it.
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(message, body));
    }

    private ExpenseResponse performCreate(ExpenseRequest request) {
        Restaurant restaurant = restaurantRepository.findById(request.getRestaurantId())
                .orElseThrow(() -> new ResourceNotFoundException("Restaurant not found"));

        Account account = null;
        if (request.getAccountId() != null) {
            account = accountRepository.findById(request.getAccountId()).orElse(null);
        }

        // Resolve which shift the expense is tied to. Priority:
        //   1. The caller is on shift themselves (typical operator/waiter
        //      flow). Reject mid-air if they're on shift at a different
        //      restaurant — that would mis-attribute the drawer.
        //   2. The restaurant has exactly one shift currently open
        //      (typical single-cashier case for admins recording a
        //      drawer expense on behalf of the cashier).
        //   3. The request body explicitly names an employeeShiftId
        //      (multi-cashier disambiguation).
        // If none of these apply and the caller asked to debit the
        // drawer, refuse with a message that tells them which option
        // would unblock them — not just "no active shift".
        com.elcafe.modules.pos.shift.entity.EmployeeShift activeShift =
                shiftEnforcementService.getActiveShiftForCurrentUser();
        if (activeShift != null && !activeShift.getRestaurant().getId().equals(restaurant.getId())) {
            activeShift = null;
        }

        boolean paidFromDrawer = Boolean.TRUE.equals(request.getPaidFromShiftDrawer());
        if (paidFromDrawer && activeShift == null) {
            if (request.getEmployeeShiftId() != null) {
                activeShift = employeeShiftRepository.findById(request.getEmployeeShiftId())
                        .filter(s -> s.getRestaurant() != null
                                && s.getRestaurant().getId().equals(restaurant.getId()))
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "employeeShiftId not found or belongs to another restaurant"));
            } else {
                java.util.List<com.elcafe.modules.pos.shift.entity.EmployeeShift> openShifts =
                        employeeShiftRepository.findActiveShiftsByRestaurant(restaurant.getId());
                if (openShifts.size() == 1) {
                    activeShift = openShifts.get(0);
                } else if (openShifts.isEmpty()) {
                    throw new BadRequestException(
                            "Cannot mark expense as paid from shift drawer: no shift is currently open at this restaurant.");
                } else {
                    throw new BadRequestException(
                            "Cannot mark expense as paid from shift drawer: multiple shifts are open ("
                                    + openShifts.size() + ") — pass employeeShiftId to disambiguate.");
                }
            }
        }

        Expense expense = Expense.builder()
                .restaurant(restaurant)
                .employeeShift(activeShift)
                .paidFromShiftDrawer(paidFromDrawer)
                .account(account)
                .expenseDate(request.getExpenseDate())
                .category(request.getCategory())
                .description(request.getDescription())
                .vendor(request.getVendor())
                .amount(request.getAmount())
                .taxAmount(request.getTaxAmount())
                .paymentMethod(request.getPaymentMethod())
                .referenceNumber(request.getReferenceNumber())
                .notes(request.getNotes())
                .recurring(request.getRecurring() != null ? request.getRecurring() : false)
                .recurringPeriod(request.getRecurringPeriod())
                .attachmentUrl(request.getAttachmentUrl())
                .build();

        return expenseQueryService.get(expenseService.createExpense(expense).getId());
    }

    /**
     * Build a deterministic idempotency key from the payload + caller +
     * a 60-second time bucket, used when the client sent no header. A
     * waiter double-submitting the same expense within the bucket collides;
     * legitimate re-entry minutes later does not.
     */
    private String buildFingerprintKey(ExpenseRequest request) {
        String user = "anon";
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getName() != null) {
            user = auth.getName();
        }
        long bucket = System.currentTimeMillis() / 1000L / FINGERPRINT_WINDOW_SECONDS;

        String raw = String.join("|",
                "EXPENSE_CREATE",
                String.valueOf(request.getRestaurantId()),
                user,
                String.valueOf(request.getExpenseDate()),
                String.valueOf(request.getCategory()),
                String.valueOf(request.getAmount()),
                String.valueOf(request.getDescription()),
                String.valueOf(request.getVendor()),
                String.valueOf(bucket));
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            // Hex-encoded SHA-256 is 64 chars — fits inside the column's
            // VARCHAR(255). Prefix it so it's distinguishable from any
            // header-supplied key.
            return "exp-fp-" + HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            // SHA-256 should never be missing — fall back to a coarse key.
            return "exp-fp-" + raw.hashCode();
        }
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<List<ExpenseResponse>>> getExpenses(
            @RequestParam Long restaurantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        log.info("Getting expenses for restaurant: {}", restaurantId);
        restaurantAuthorizationService.checkAccess(restaurantId);

        return ResponseEntity.ok(ApiResponse.success("Expenses retrieved successfully",
                expenseQueryService.list(restaurantId, startDate, endDate)));
    }

    /**
     * One page of what the expenses screen lists — expenses and paid salaries together, newest
     * first — narrowed by whichever filters are given, with totals for everything they match.
     *
     * <p>The unpaged list above is left exactly as it was for the clients that already depend on
     * its shape.
     */
    @GetMapping("/search")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<ExpenseLedgerPage>> searchExpenses(
            @RequestParam Long restaurantId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Expense.PaymentStatus status,
            @RequestParam(required = false) Expense.PaymentMethod paymentMethod,
            @RequestParam(required = false) Boolean approved,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        restaurantAuthorizationService.checkAccess(restaurantId);

        ExpenseLedgerFilter filter = new ExpenseLedgerFilter(
                restaurantId, search, ledgerCategory(category), status, paymentMethod, approved,
                startDate, endDate);

        return ResponseEntity.ok(ApiResponse.success("Expenses retrieved successfully",
                expenseQueryService.ledger(filter, page, size)));
    }

    /**
     * The category to filter by, checked. Payroll is listed on this screen but is not an expense
     * category, so the parameter cannot simply be bound to the enum — and a name that is neither
     * is refused rather than quietly matching nothing.
     */
    private static String ledgerCategory(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        String name = category.trim().toUpperCase(java.util.Locale.ROOT);
        if (ExpenseLedgerFilter.PAYROLL.equals(name)) {
            return name;
        }
        try {
            return Expense.ExpenseCategory.valueOf(name).name();
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown expense category: " + category);
        }
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<ExpenseResponse>> getExpenseById(@PathVariable Long id) {
        log.info("Getting expense: {}", id);

        return ResponseEntity.ok(ApiResponse.success("Expense retrieved successfully", expenseQueryService.get(id)));
    }

    @GetMapping("/unpaid")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<List<ExpenseResponse>>> getUnpaidExpenses(
            @RequestParam Long restaurantId) {
        log.info("Getting unpaid expenses for restaurant: {}", restaurantId);
        restaurantAuthorizationService.checkAccess(restaurantId);

        return ResponseEntity.ok(ApiResponse.success("Unpaid expenses retrieved successfully",
                expenseQueryService.listUnpaid(restaurantId)));
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR')")
    public ResponseEntity<ApiResponse<ExpenseResponse>> approveExpense(
            @PathVariable Long id,
            @RequestParam String approvedBy) {
        log.info("Approving expense: {}", id);

        expenseService.approveExpense(id, approvedBy);
        return ResponseEntity.ok(ApiResponse.success("Expense approved successfully", expenseQueryService.get(id)));
    }

    @PostMapping("/{id}/pay")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR')")
    public ResponseEntity<ApiResponse<ExpenseResponse>> recordPayment(
            @PathVariable Long id,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate paymentDate,
            @RequestParam String recordedBy) {
        log.info("Recording payment for expense: {}", id);

        expenseService.recordPayment(id, paymentDate, recordedBy);
        return ResponseEntity.ok(ApiResponse.success("Payment recorded successfully", expenseQueryService.get(id)));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR')")
    public ResponseEntity<ApiResponse<Void>> deleteExpense(@PathVariable Long id) {
        log.info("Soft deleting expense: {}", id);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String deletedBy = auth != null ? auth.getName() : "SYSTEM";
        expenseService.deleteExpense(id, deletedBy);
        return ResponseEntity.ok(ApiResponse.success("Expense soft deleted successfully", null));
    }
}
