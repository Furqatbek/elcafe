package com.elcafe.modules.financial.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One line of the expenses screen: an expense, or a salary that has been paid.
 *
 * <p>Only what the list shows. The two kinds of row come from different tables, so their ids can
 * collide — {@link #rowKey} is the identity to use for a row, and {@link #id} is the expense id the
 * approve, pay and delete actions need, which a payroll row does not have.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExpenseLedgerRow {

    /** Unique across both kinds of row: {@code expense-12}, {@code payroll-7}. */
    private String rowKey;

    /** The expense id, or null for a payroll row — those are managed on the payroll screen. */
    private Long id;

    private boolean payroll;

    private String expenseNumber;
    private LocalDate expenseDate;

    /** An expense category name, or {@code PAYROLL}. */
    private String category;

    private String description;
    private String vendor;
    private BigDecimal totalAmount;
    private String paymentStatus;
    private String paymentMethod;

    /** The purchase order this expense was raised for, if any. */
    private Long purchaseOrderId;

    /**
     * That order's number — what a reader knows the order by, and can search for it with. Null when
     * there is no such order, or it is no longer there to be found.
     */
    private String purchaseOrderNumber;

    private String approvedBy;
}
