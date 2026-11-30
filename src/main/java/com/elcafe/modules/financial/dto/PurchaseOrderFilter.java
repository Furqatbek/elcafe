package com.elcafe.modules.financial.dto;

import com.elcafe.modules.financial.entity.PurchaseOrder;

import java.time.LocalDate;

/**
 * What the purchase-orders screen can narrow its list by. Everything but the restaurant is optional;
 * a null means "do not filter on this".
 *
 * @param search    matched against the PO number and the supplier name
 * @param startDate earliest order date, inclusive
 * @param endDate   latest order date, inclusive
 */
public record PurchaseOrderFilter(
        Long restaurantId,
        String search,
        PurchaseOrder.Status status,
        PurchaseOrder.PaymentStatus paymentStatus,
        Long supplierId,
        LocalDate startDate,
        LocalDate endDate) {
}
