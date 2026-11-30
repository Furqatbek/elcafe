package com.elcafe.modules.financial.service;

import com.elcafe.exception.ResourceNotFoundException;
import com.elcafe.modules.financial.dto.PurchaseOrderFilter;
import com.elcafe.modules.financial.dto.PurchaseOrderItemResponse;
import com.elcafe.modules.financial.dto.PurchaseOrderResponse;
import com.elcafe.modules.financial.entity.Expense;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import com.elcafe.modules.financial.repository.ExpenseRepository;
import com.elcafe.modules.financial.repository.PurchaseOrderRepository;
import com.elcafe.modules.financial.specification.PurchaseOrderSpecification;
import com.elcafe.modules.inventory.entity.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads purchase orders as the payloads clients receive.
 *
 * <p>The mapping lives here, inside a transaction, rather than in the controller. A purchase order
 * reaches its lines, their ingredients, its supplier and its restaurant through lazy associations,
 * and with open-in-view off there is no session left by the time a controller runs — so mapping there
 * threw {@code LazyInitializationException} on every purchase order that had a line, which is all of
 * them. The mutating endpoints were worse than the reads: the change committed in the service and the
 * response failed afterwards, so the caller was told an action that had worked did not.
 *
 * <p>Every controller response for a purchase order now comes from here, by id, after the write has
 * committed. That costs one read and removes the question of whether a particular service method
 * happened to touch the right associations before returning.
 */
@Service
@RequiredArgsConstructor
public class PurchaseOrderQueryService {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("orderDate"), Sort.Order.desc("id"));

    private final PurchaseOrderRepository purchaseOrderRepository;
    private final ExpenseRepository expenseRepository;

    @Transactional(readOnly = true)
    public PurchaseOrderResponse get(Long id) {
        PurchaseOrder po = purchaseOrderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Purchase order not found"));
        return toResponses(List.of(po)).get(0);
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrderResponse> listByRestaurant(Long restaurantId) {
        return toResponses(purchaseOrderRepository.findByRestaurant_Id(restaurantId));
    }

    /**
     * One page of a restaurant's purchase orders that satisfy a filter, newest first.
     *
     * <p>The id breaks ties between orders placed on the same day. Without a total order the
     * database is free to return same-day rows differently on each query, and a list paged that way
     * shows some orders twice and others not at all.
     */
    @Transactional(readOnly = true)
    public Page<PurchaseOrderResponse> search(PurchaseOrderFilter filter, int page, int size) {
        Pageable pageable = PageRequest.of(Paging.page(page), Paging.size(size), NEWEST_FIRST);
        Page<PurchaseOrder> found =
                purchaseOrderRepository.findAll(PurchaseOrderSpecification.matching(filter), pageable);
        return new PageImpl<>(toResponses(found.getContent()), pageable, found.getTotalElements());
    }

    /**
     * Maps a batch, looking the linked expenses up once for all of it. The controller used to ask
     * for each purchase order's expense separately, which is a query per row of whatever list was
     * being served.
     */
    List<PurchaseOrderResponse> toResponses(List<PurchaseOrder> purchaseOrders) {
        if (purchaseOrders.isEmpty()) {
            return List.of();
        }
        Map<Long, Expense> linkedExpenses = new HashMap<>();
        List<Long> ids = purchaseOrders.stream().map(PurchaseOrder::getId).toList();
        for (Expense expense : expenseRepository.findByPurchaseOrderIdIn(ids)) {
            // A purchase order has at most one live expense; if data ever disagrees, the first is as
            // good an answer as any and better than failing the whole list.
            linkedExpenses.putIfAbsent(expense.getPurchaseOrderId(), expense);
        }
        return purchaseOrders.stream()
                .map(po -> toResponse(po, linkedExpenses.get(po.getId())))
                .toList();
    }

    private PurchaseOrderResponse toResponse(PurchaseOrder po, Expense linkedExpense) {
        List<PurchaseOrderItemResponse> itemResponses = po.getItems().stream()
                .map(item -> PurchaseOrderItemResponse.builder()
                        .id(item.getId())
                        .purchaseOrderId(po.getId())
                        .ingredientId(item.getIngredient() != null ? item.getIngredient().getId() : null)
                        .ingredientName(item.getIngredient() != null ? item.getIngredient().getName() : null)
                        .itemName(item.getItemName())
                        .description(item.getDescription())
                        .sku(item.getSku())
                        .quantity(item.getQuantity())
                        .unit(item.getUnit())
                        .unitPrice(item.getUnitPrice())
                        .totalPrice(item.getTotalPrice())
                        .receivedQuantity(item.getReceivedQuantity())
                        .fullyReceived(item.isFullyReceived())
                        .notes(item.getNotes())
                        .build())
                .toList();

        Supplier supplierEntity = po.getSupplier();
        return PurchaseOrderResponse.builder()
                .id(po.getId())
                .restaurantId(po.getRestaurant().getId())
                .restaurantName(po.getRestaurant().getName())
                .poNumber(po.getPoNumber())
                .supplierId(supplierEntity != null ? supplierEntity.getId() : null)
                .supplierName(po.getSupplierName())
                .supplierContact(po.getSupplierContact())
                .supplierAddress(po.getSupplierAddress())
                .supplierPaymentTerms(supplierEntity != null ? supplierEntity.getPaymentTerms() : null)
                .orderDate(po.getOrderDate())
                .expectedDeliveryDate(po.getExpectedDeliveryDate())
                .actualDeliveryDate(po.getActualDeliveryDate())
                .status(po.getStatus())
                .subtotal(po.getSubtotal())
                .taxAmount(po.getTaxAmount())
                .shippingCost(po.getShippingCost())
                .totalAmount(po.getTotalAmount())
                .paidAmount(po.getPaidAmount())
                .paymentStatus(po.getPaymentStatus())
                .notes(po.getNotes())
                .createdBy(po.getCreatedBy())
                .approvedBy(po.getApprovedBy())
                .approvedAt(po.getApprovedAt())
                .receivedBy(po.getReceivedBy())
                .receivedAt(po.getReceivedAt())
                .items(itemResponses)
                .createdAt(po.getCreatedAt())
                .updatedAt(po.getUpdatedAt())
                .expenseId(linkedExpense != null ? linkedExpense.getId() : null)
                .expenseNumber(linkedExpense != null ? linkedExpense.getExpenseNumber() : null)
                .build();
    }
}
