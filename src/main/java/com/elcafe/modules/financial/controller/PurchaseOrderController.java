package com.elcafe.modules.financial.controller;

import com.elcafe.exception.ResourceNotFoundException;

import com.elcafe.common.security.service.RestaurantAuthorizationService;
import com.elcafe.modules.financial.dto.*;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import com.elcafe.modules.financial.entity.PurchaseOrderItem;
import com.elcafe.modules.financial.service.PurchaseOrderQueryService;
import com.elcafe.modules.financial.service.PurchaseOrderService;
import com.elcafe.modules.inventory.entity.Ingredient;
import com.elcafe.modules.inventory.entity.Supplier;
import com.elcafe.modules.inventory.repository.InventoryIngredientRepository;
import com.elcafe.modules.inventory.repository.SupplierRepository;
import com.elcafe.modules.restaurant.entity.Restaurant;
import com.elcafe.modules.restaurant.repository.RestaurantRepository;
import com.elcafe.utils.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api/v1/financial/purchase-orders")
@RequiredArgsConstructor
public class PurchaseOrderController {

    private final RestaurantAuthorizationService restaurantAuthorizationService;
    private final PurchaseOrderService purchaseOrderService;
    private final PurchaseOrderQueryService purchaseOrderQueryService;
    private final RestaurantRepository restaurantRepository;
    private final InventoryIngredientRepository ingredientRepository;
    private final SupplierRepository supplierRepository;
    private final com.elcafe.modules.pos.shift.service.ShiftEnforcementService shiftEnforcementService;

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<PurchaseOrderResponse>> createPurchaseOrder(
            @Valid @RequestBody PurchaseOrderRequest request) {
        // Enforce active shift for operators/waiters
        shiftEnforcementService.requireActiveShift();

        log.info("Creating purchase order for restaurant: {}", request.getRestaurantId());
        restaurantAuthorizationService.checkAccess(request.getRestaurantId());

        Restaurant restaurant = restaurantRepository.findById(request.getRestaurantId())
                .orElseThrow(() -> new ResourceNotFoundException("Restaurant not found"));

        Supplier supplier = null;
        String supplierName = request.getSupplierName();
        String supplierContact = request.getSupplierContact();
        String supplierAddress = request.getSupplierAddress();

        // Default supplier name if not provided
        if (supplierName == null || supplierName.isBlank()) {
            supplierName = "Unknown Supplier";
        }

        if (request.getSupplierId() != null) {
            supplier = supplierRepository.findById(request.getSupplierId())
                    .orElseThrow(() -> new ResourceNotFoundException("Supplier not found with id: " + request.getSupplierId()));
            // Auto-populate from supplier entity if not provided
            if (supplierName == null || supplierName.isBlank()) {
                supplierName = supplier.getName();
            }
            if (supplierContact == null || supplierContact.isBlank()) {
                supplierContact = supplier.getContactPerson() != null ?
                        supplier.getContactPerson() + (supplier.getPhone() != null ? " - " + supplier.getPhone() : "") :
                        supplier.getPhone();
            }
            if (supplierAddress == null || supplierAddress.isBlank()) {
                supplierAddress = supplier.getAddress();
            }
        }

        PurchaseOrder po = PurchaseOrder.builder()
                .restaurant(restaurant)
                .supplier(supplier)
                .supplierName(supplierName)
                .supplierContact(supplierContact)
                .supplierAddress(supplierAddress)
                .orderDate(request.getOrderDate())
                .expectedDeliveryDate(request.getExpectedDeliveryDate())
                .taxAmount(request.getTaxAmount() != null ? request.getTaxAmount() : BigDecimal.ZERO)
                .shippingCost(request.getShippingCost() != null ? request.getShippingCost() : BigDecimal.ZERO)
                .notes(request.getNotes())
                .build();

        List<PurchaseOrderItem> items = request.getItems().stream()
                .map(itemReq -> {
                    BigDecimal quantity = itemReq.getQuantity() != null ? itemReq.getQuantity() : BigDecimal.ZERO;
                    BigDecimal unitPrice = itemReq.getUnitPrice() != null ? itemReq.getUnitPrice() : BigDecimal.ZERO;
                    BigDecimal totalPrice = quantity.multiply(unitPrice);

                    PurchaseOrderItem item = PurchaseOrderItem.builder()
                            .itemName(itemReq.getItemName())
                            .description(itemReq.getDescription())
                            .sku(itemReq.getSku())
                            .quantity(quantity)
                            .unit(itemReq.getUnit() != null ? itemReq.getUnit() : "")
                            .unitPrice(unitPrice)
                            .totalPrice(totalPrice)
                            .receivedQuantity(BigDecimal.ZERO)
                            .notes(itemReq.getNotes())
                            .build();

                    if (itemReq.getIngredientId() != null) {
                        Ingredient ingredient = ingredientRepository.findById(itemReq.getIngredientId())
                                .orElse(null);
                        item.setIngredient(ingredient);
                    }

                    return item;
                })
                .collect(Collectors.toList());

        PurchaseOrder createdPo;
        if (Boolean.TRUE.equals(request.getAutoFinalize())) {
            // One-shot path: caller wants the PO marked as RECEIVED and
            // fully PAID immediately. Used for typical "just-bought-this
            // at the market" purchases where there's no review step.
            String performedBy = "OPERATOR";
            createdPo = purchaseOrderService.createAndFinalize(
                    po, items,
                    request.getPaymentMethod(),
                    request.getPaymentDate(),
                    performedBy);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(ApiResponse.success("Purchase order created, received and paid",
                            purchaseOrderQueryService.get(createdPo.getId())));
        }

        createdPo = purchaseOrderService.createPurchaseOrder(po, items);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Purchase order created successfully",
                        purchaseOrderQueryService.get(createdPo.getId())));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<List<PurchaseOrderResponse>>> getPurchaseOrders(
            @RequestParam Long restaurantId) {
        log.info("Getting purchase orders for restaurant: {}", restaurantId);
        restaurantAuthorizationService.checkAccess(restaurantId);

        return ResponseEntity.ok(ApiResponse.success("Purchase orders retrieved successfully",
                purchaseOrderQueryService.listByRestaurant(restaurantId)));
    }

    /**
     * One page of a restaurant's purchase orders, newest first, narrowed by whichever filters are
     * given. This is what the purchase-orders screen reads.
     *
     * <p>The unpaged list above is left exactly as it was for the clients that already depend on
     * its shape; it returns every purchase order the restaurant has ever placed, with all their
     * lines, in one response.
     */
    @GetMapping("/search")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<Page<PurchaseOrderResponse>>> searchPurchaseOrders(
            @RequestParam Long restaurantId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) PurchaseOrder.Status status,
            @RequestParam(required = false) PurchaseOrder.PaymentStatus paymentStatus,
            @RequestParam(required = false) Long supplierId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        restaurantAuthorizationService.checkAccess(restaurantId);

        PurchaseOrderFilter filter = new PurchaseOrderFilter(
                restaurantId, search, status, paymentStatus, supplierId, startDate, endDate);

        return ResponseEntity.ok(ApiResponse.success("Purchase orders retrieved successfully",
                purchaseOrderQueryService.search(filter, page, size)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR', 'WAITER')")
    public ResponseEntity<ApiResponse<PurchaseOrderResponse>> getPurchaseOrderById(@PathVariable Long id) {
        log.info("Getting purchase order: {}", id);

        return ResponseEntity.ok(ApiResponse.success("Purchase order retrieved successfully",
                purchaseOrderQueryService.get(id)));
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR')")
    public ResponseEntity<ApiResponse<PurchaseOrderResponse>> approvePurchaseOrder(
            @PathVariable Long id,
            @RequestParam String approvedBy) {
        log.info("Approving purchase order: {}", id);

        purchaseOrderService.approvePurchaseOrder(id, approvedBy);
        return ResponseEntity.ok(ApiResponse.success("Purchase order approved successfully",
                purchaseOrderQueryService.get(id)));
    }

    @PostMapping("/{id}/receive")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR')")
    public ResponseEntity<ApiResponse<PurchaseOrderResponse>> receivePurchaseOrder(
            @PathVariable Long id,
            @Valid @RequestBody ReceivePurchaseOrderRequest request) {
        log.info("Receiving purchase order: {}", id);

        List<PurchaseOrderService.ReceivedItem> receivedItems = request.getItems().stream()
                .map(item -> {
                    PurchaseOrderService.ReceivedItem ri = new PurchaseOrderService.ReceivedItem();
                    ri.itemId = item.getItemId();
                    ri.receivedQuantity = item.getReceivedQuantity();
                    ri.notes = item.getNotes();
                    return ri;
                })
                .collect(Collectors.toList());

        purchaseOrderService.receivePurchaseOrder(
                id, request.getActualDeliveryDate(), request.getReceivedBy(), receivedItems);

        return ResponseEntity.ok(ApiResponse.success("Purchase order received successfully",
                purchaseOrderQueryService.get(id)));
    }

    @PostMapping("/{id}/payment")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR')")
    public ResponseEntity<ApiResponse<PurchaseOrderResponse>> recordPayment(
            @PathVariable Long id,
            @Valid @RequestBody RecordPaymentRequest request) {
        log.info("Recording payment for purchase order: {}", id);

        purchaseOrderService.recordPayment(
                id, request.getPaymentDate(), request.getAmount(),
                request.getPaymentMethod(), request.getRecordedBy());

        return ResponseEntity.ok(ApiResponse.success("Payment recorded successfully",
                purchaseOrderQueryService.get(id)));
    }
}
