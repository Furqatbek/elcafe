package com.elcafe.modules.financial.dto;

import com.elcafe.modules.financial.entity.PurchaseOrder;

import java.time.LocalDate;

/**
 * Optional criteria for listing purchase orders. Every field may be null, and a
 * null field means "do not filter on this".
 *
 * @param status        lifecycle status
 * @param paymentStatus payment status
 * @param supplierId    linked supplier; orders typed in with a free-text
 *                      supplier name have none and never match
 * @param from          earliest order date, inclusive
 * @param to            latest order date, inclusive
 * @param search        case-insensitive fragment of the PO number or supplier name
 */
public record PurchaseOrderFilter(
        PurchaseOrder.Status status,
        PurchaseOrder.PaymentStatus paymentStatus,
        Long supplierId,
        LocalDate from,
        LocalDate to,
        String search) {

    public boolean isEmpty() {
        return status == null && paymentStatus == null && supplierId == null
                && from == null && to == null && (search == null || search.isBlank());
    }
}
