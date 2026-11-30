package com.elcafe.modules.financial.service;

import com.elcafe.exception.ResourceNotFoundException;
import com.elcafe.modules.financial.dto.ExpenseLedgerFilter;
import com.elcafe.modules.financial.dto.ExpenseLedgerPage;
import com.elcafe.modules.financial.dto.ExpenseLedgerRow;
import com.elcafe.modules.financial.dto.ExpenseResponse;
import com.elcafe.modules.financial.entity.Expense;
import com.elcafe.modules.financial.entity.PayrollEntry;
import com.elcafe.modules.financial.repository.ExpenseRepository;
import com.elcafe.modules.financial.repository.PayrollEntryRepository;
import com.elcafe.modules.financial.repository.PurchaseOrderRepository;
import com.elcafe.modules.financial.specification.ExpenseSpecification;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reads expenses as the payloads clients receive.
 *
 * <p>Same reason as {@link PurchaseOrderQueryService}: an expense reaches its restaurant and its
 * account lazily, and a controller has no session to load them with once open-in-view is off. Mapping
 * there failed the list, the single read and the unpaid list outright — and failed approve after the
 * approval had already been saved.
 */
@Service
@RequiredArgsConstructor
public class ExpenseQueryService {

    /** Stand-ins for "no lower bound" and "no upper bound" where a query insists on both. */
    private static final LocalDate EARLIEST = LocalDate.of(1900, 1, 1);
    private static final LocalDate LATEST = LocalDate.of(9999, 12, 31);

    private final ExpenseRepository expenseRepository;
    private final PayrollEntryRepository payrollRepository;
    private final PurchaseOrderRepository purchaseOrderRepository;
    private final EntityManager entityManager;

    @Transactional(readOnly = true)
    public ExpenseResponse get(Long id) {
        return toResponse(expenseRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Expense not found")));
    }

    /** Every expense of a restaurant, or those dated within a range when both ends are given. */
    @Transactional(readOnly = true)
    public List<ExpenseResponse> list(Long restaurantId, LocalDate startDate, LocalDate endDate) {
        List<Expense> expenses = startDate != null && endDate != null
                ? expenseRepository.findByRestaurant_IdAndExpenseDateBetween(restaurantId, startDate, endDate)
                : expenseRepository.findByRestaurant_IdOrderByCreatedAtDesc(restaurantId);
        return expenses.stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public List<ExpenseResponse> listUnpaid(Long restaurantId) {
        return expenseRepository.findUnpaidExpenses(restaurantId).stream().map(this::toResponse).toList();
    }

    /**
     * One page of the expenses screen: expenses and paid salaries together, newest first, with the
     * totals for everything the filter matched.
     *
     * <p>The two kinds of row live in different tables, so the page cannot be a single query. What
     * makes it tractable is that payroll is small — a handful of rows per pay period — while
     * expenses are not. So payroll is read whole and expenses are read only as far as this page
     * needs: the first {@code offset + size} rows of the combined list can only contain expenses
     * from the first {@code offset + size} expenses, whatever payroll is interleaved among them.
     * Merging those with the payroll rows and cutting out the page is therefore exact, and the cost
     * grows with how deep the caller pages rather than with how much the restaurant has ever spent.
     *
     * <p>Salaries are placed by the day they were paid — the same day the dashboard and the profit
     * and loss report count them on, so a period reads the same on all three.
     */
    @Transactional(readOnly = true)
    public ExpenseLedgerPage ledger(ExpenseLedgerFilter filter, int page, int size) {
        int pageIndex = Paging.page(page);
        int pageSize = Paging.size(size);
        long offset = (long) pageIndex * pageSize;

        Specification<Expense> matching = ExpenseSpecification.matching(filter);
        ExpenseTotals expenses = filter.admitsExpenses() ? totals(matching) : ExpenseTotals.NONE;
        List<LedgerEntry> payroll = filter.admitsPayroll() ? paidPayroll(filter) : List.of();

        long totalElements = expenses.count() + payroll.size();

        List<ExpenseLedgerRow> content = List.of();
        if (offset < totalElements) {
            int needed = Math.toIntExact(expensesNeeded(offset, pageSize, expenses.count()));
            content = slice(newestExpenses(matching, needed), payroll, offset, pageSize).stream()
                    .map(LedgerEntry::row)
                    .toList();
            nameLinkedPurchaseOrders(filter.restaurantId(), content);
        }

        BigDecimal payrollTotal = payroll.stream()
                .map(entry -> entry.row().getTotalAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        return ExpenseLedgerPage.builder()
                .content(content)
                .number(pageIndex)
                .size(pageSize)
                .totalElements(totalElements)
                .totalPages((int) ((totalElements + pageSize - 1) / pageSize))
                .totalAmount(expenses.total().add(payrollTotal))
                .unpaidAmount(expenses.unpaid())
                .build();
    }

    // ------------------------------------------------------------------ ledger internals

    /** A ledger row together with what it is ordered by. Row ids alone cannot order two tables. */
    record LedgerEntry(LocalDate date, boolean payroll, long sourceId, ExpenseLedgerRow row) {
    }

    /**
     * How many of the newest expenses have to be read to build the page at {@code offset}: enough to
     * fill every position up to the end of that page, in case no salary falls among them.
     */
    static long expensesNeeded(long offset, int size, long expenseCount) {
        return Math.min(offset + size, expenseCount);
    }

    /**
     * The page at {@code offset} of expenses and payroll combined, given all of the payroll and the
     * newest {@link #expensesNeeded} expenses.
     */
    static List<LedgerEntry> slice(List<LedgerEntry> newestExpenses, List<LedgerEntry> payroll,
                                   long offset, int size) {
        List<LedgerEntry> merged = new ArrayList<>(newestExpenses);
        merged.addAll(payroll);
        merged.sort(NEWEST_FIRST);

        // The count and the rows are two queries; a row deleted between them must shorten the page,
        // not break it.
        int from = (int) Math.min(offset, merged.size());
        int to = (int) Math.min(offset + size, merged.size());
        return merged.subList(from, to);
    }

    /**
     * Newest first; on the same day expenses before salaries; then the later-created row first. A
     * total order, and for expenses exactly the order {@link #newestExpenses} asks the database for —
     * which is what lets a prefix of the expenses stand in for all of them.
     */
    static final Comparator<LedgerEntry> NEWEST_FIRST = Comparator
            .comparing(LedgerEntry::date, Comparator.reverseOrder())
            .thenComparing(LedgerEntry::payroll)
            .thenComparing(LedgerEntry::sourceId, Comparator.reverseOrder());

    private record ExpenseTotals(long count, BigDecimal total, BigDecimal unpaid) {
        static final ExpenseTotals NONE = new ExpenseTotals(0, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    /** How many expenses match, what they add up to, and how much of that is unpaid — in one query. */
    private ExpenseTotals totals(Specification<Expense> matching) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> query = cb.createQuery(Object[].class);
        Root<Expense> expense = query.from(Expense.class);

        Expression<BigDecimal> amount = expense.get("totalAmount");
        Expression<BigDecimal> unpaidAmount = cb.<BigDecimal>selectCase()
                .when(cb.equal(expense.get("paymentStatus"), Expense.PaymentStatus.UNPAID), amount)
                .otherwise(BigDecimal.ZERO);

        query.multiselect(cb.count(expense), cb.sum(amount), cb.sum(unpaidAmount))
                .where(matching.toPredicate(expense, query, cb));

        Object[] row = entityManager.createQuery(query).getSingleResult();
        return new ExpenseTotals(
                ((Number) row[0]).longValue(),
                row[1] != null ? (BigDecimal) row[1] : BigDecimal.ZERO,
                row[2] != null ? (BigDecimal) row[2] : BigDecimal.ZERO);
    }

    private List<LedgerEntry> newestExpenses(Specification<Expense> matching, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Expense> query = cb.createQuery(Expense.class);
        Root<Expense> expense = query.from(Expense.class);
        query.select(expense)
                .where(matching.toPredicate(expense, query, cb))
                .orderBy(cb.desc(expense.get("expenseDate")), cb.desc(expense.get("id")));

        return entityManager.createQuery(query).setMaxResults(limit).getResultList().stream()
                .map(ExpenseQueryService::toEntry)
                .toList();
    }

    /**
     * The salaries paid within the filter's dates that the rest of the filter lets through.
     *
     * <p>Filtered here rather than in SQL because a salary is being read as if it were an expense:
     * its description is put together from the employee and the pay period, and that is what the
     * search box has to match.
     */
    private List<LedgerEntry> paidPayroll(ExpenseLedgerFilter filter) {
        LocalDate from = filter.startDate() != null ? filter.startDate() : EARLIEST;
        LocalDate to = filter.endDate() != null ? filter.endDate() : LATEST;
        String needle = filter.search() == null ? "" : filter.search().trim().toLowerCase(Locale.ROOT);

        return payrollRepository.findByRestaurant_IdAndPaymentDateBetweenAndStatus(
                        filter.restaurantId(), from, to, PayrollEntry.PaymentStatus.PAID).stream()
                .map(ExpenseQueryService::toEntry)
                .filter(entry -> filter.paymentMethod() == null
                        || filter.paymentMethod().name().equals(entry.row().getPaymentMethod()))
                .filter(entry -> needle.isEmpty()
                        || contains(entry.row().getDescription(), needle)
                        || contains(entry.row().getExpenseNumber(), needle))
                .toList();
    }

    private static boolean contains(String text, String needle) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(needle);
    }

    /**
     * Gives each row raised for a purchase order that order's number. The id alone is no use to a
     * reader: the number is what the order is known by and what the purchase orders screen can find
     * it with.
     *
     * <p>Done for the page that is going out, in one query — not for every expense read on the way
     * to it, and not one query per row. Only this restaurant's orders are looked up: an expense
     * pointing at somebody else's order gets no number rather than theirs.
     */
    private void nameLinkedPurchaseOrders(Long restaurantId, List<ExpenseLedgerRow> page) {
        Set<Long> orderIds = page.stream()
                .map(ExpenseLedgerRow::getPurchaseOrderId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (orderIds.isEmpty()) {
            return;
        }

        Map<Long, String> numbers = new HashMap<>();
        for (Object[] pair : purchaseOrderRepository.findNumbersByRestaurantAndIdIn(restaurantId, orderIds)) {
            numbers.put((Long) pair[0], (String) pair[1]);
        }
        page.forEach(row -> row.setPurchaseOrderNumber(numbers.get(row.getPurchaseOrderId())));
    }

    private static LedgerEntry toEntry(Expense expense) {
        ExpenseLedgerRow row = ExpenseLedgerRow.builder()
                .rowKey("expense-" + expense.getId())
                .id(expense.getId())
                .payroll(false)
                .expenseNumber(expense.getExpenseNumber())
                .expenseDate(expense.getExpenseDate())
                .category(expense.getCategory().name())
                .description(expense.getDescription())
                .vendor(expense.getVendor())
                .totalAmount(expense.getTotalAmount())
                .paymentStatus(expense.getPaymentStatus().name())
                .paymentMethod(expense.getPaymentMethod() != null ? expense.getPaymentMethod().name() : null)
                .purchaseOrderId(expense.getPurchaseOrderId())
                .approvedBy(expense.getApprovedBy())
                .build();
        return new LedgerEntry(expense.getExpenseDate(), false, expense.getId(), row);
    }

    private static LedgerEntry toEntry(PayrollEntry payroll) {
        String paidTo = "";
        if (payroll.getEmployee() != null) {
            paidTo = (nullToEmpty(payroll.getEmployee().getFirstName()) + " "
                    + nullToEmpty(payroll.getEmployee().getLastName())).trim();
        } else if (payroll.getWaiter() != null) {
            paidTo = nullToEmpty(payroll.getWaiter().getName());
        }
        String period = "(" + payroll.getPayPeriodStart() + " — " + payroll.getPayPeriodEnd() + ")";

        ExpenseLedgerRow row = ExpenseLedgerRow.builder()
                .rowKey("payroll-" + payroll.getId())
                .payroll(true)
                .expenseNumber(payroll.getPayrollNumber())
                .expenseDate(payroll.getPaymentDate())
                .category(ExpenseLedgerFilter.PAYROLL)
                .description((paidTo + " " + period).trim())
                .totalAmount(payroll.getNetPay() != null ? payroll.getNetPay() : BigDecimal.ZERO)
                .paymentStatus(Expense.PaymentStatus.PAID.name())
                .paymentMethod(payroll.getPaymentMethod() != null ? payroll.getPaymentMethod().name() : null)
                .approvedBy(payroll.getApprovedBy())
                .build();
        return new LedgerEntry(payroll.getPaymentDate(), true, payroll.getId(), row);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    // ------------------------------------------------------------------ full expense payload

    private ExpenseResponse toResponse(Expense expense) {
        return ExpenseResponse.builder()
                .id(expense.getId())
                .restaurantId(expense.getRestaurant().getId())
                .restaurantName(expense.getRestaurant().getName())
                .accountId(expense.getAccount() != null ? expense.getAccount().getId() : null)
                .accountName(expense.getAccount() != null ? expense.getAccount().getName() : null)
                .expenseNumber(expense.getExpenseNumber())
                .expenseDate(expense.getExpenseDate())
                .category(expense.getCategory())
                .description(expense.getDescription())
                .vendor(expense.getVendor())
                .amount(expense.getAmount())
                .taxAmount(expense.getTaxAmount())
                .totalAmount(expense.getTotalAmount())
                .paymentMethod(expense.getPaymentMethod())
                .paymentStatus(expense.getPaymentStatus())
                .paymentDate(expense.getPaymentDate())
                .referenceNumber(expense.getReferenceNumber())
                .notes(expense.getNotes())
                .recurring(expense.getRecurring())
                .recurringPeriod(expense.getRecurringPeriod())
                .attachmentUrl(expense.getAttachmentUrl())
                .createdBy(expense.getCreatedBy())
                .approvedBy(expense.getApprovedBy())
                .approvedAt(expense.getApprovedAt())
                .createdAt(expense.getCreatedAt())
                .updatedAt(expense.getUpdatedAt())
                .employeeShiftId(expense.getEmployeeShift() != null ? expense.getEmployeeShift().getId() : null)
                .paidFromShiftDrawer(expense.getPaidFromShiftDrawer())
                .build();
    }
}
