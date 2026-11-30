package com.elcafe.modules.financial.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * One page of the expenses screen, with the totals for everything the filter matched.
 *
 * <p>The totals are the reason this is not a plain page. The screen's summary cards describe the
 * whole filtered period, and a page only holds a slice of it — summing the visible rows would make
 * "total expenses" change every time somebody pressed Next.
 *
 * <p>The paging fields carry the names Spring's own {@code Page} serialises with, so a client reads
 * this and the purchase-orders page the same way.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExpenseLedgerPage {

    private List<ExpenseLedgerRow> content;

    /** Zero-based index of this page. */
    private int number;
    private int size;
    private long totalElements;
    private int totalPages;

    /** Sum of every row the filter matched, across all pages. */
    private BigDecimal totalAmount;

    /** The part of {@link #totalAmount} that is still unpaid. */
    private BigDecimal unpaidAmount;
}
