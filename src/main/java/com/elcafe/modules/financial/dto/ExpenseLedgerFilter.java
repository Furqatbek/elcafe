package com.elcafe.modules.financial.dto;

import com.elcafe.modules.financial.entity.Expense;

import java.time.LocalDate;

/**
 * What the expenses screen can narrow its list by. Everything but the restaurant is optional; a null
 * means "do not filter on this".
 *
 * <p>The screen lists two kinds of row — expenses, and salaries that have been paid — so each filter
 * has to say what it means for both. Paid payroll is always paid and always settled, has no vendor and
 * no purchase order, and its category is the one name that is not an {@link Expense.ExpenseCategory}.
 *
 * @param search    matched against description, vendor and number
 * @param category  an {@link Expense.ExpenseCategory} name, or {@link #PAYROLL}
 * @param approved  true for approved rows only, false for those still awaiting approval
 * @param startDate earliest date, inclusive — the expense date, or the day a salary was paid
 * @param endDate   latest date, inclusive
 */
public record ExpenseLedgerFilter(
        Long restaurantId,
        String search,
        String category,
        Expense.PaymentStatus status,
        Expense.PaymentMethod paymentMethod,
        Boolean approved,
        LocalDate startDate,
        LocalDate endDate) {

    /** The category paid salaries are listed under. Not an expense category: payroll has its own table. */
    public static final String PAYROLL = "PAYROLL";

    /** Whether any expense can satisfy this filter. Asking for payroll alone rules them all out. */
    public boolean admitsExpenses() {
        return !PAYROLL.equals(category);
    }

    /**
     * Whether any paid salary can satisfy this filter.
     *
     * <p>A salary only appears here once it has been paid, so it can never be unpaid or overdue, and it
     * is never waiting for the approval this screen offers — asking for either rules payroll out.
     */
    public boolean admitsPayroll() {
        return (category == null || PAYROLL.equals(category))
                && (status == null || status == Expense.PaymentStatus.PAID)
                && !Boolean.FALSE.equals(approved);
    }

    /** The expense category asked for, or null when the filter is not narrowing expenses by one. */
    public Expense.ExpenseCategory expenseCategory() {
        return category == null || PAYROLL.equals(category) ? null : Expense.ExpenseCategory.valueOf(category);
    }
}
