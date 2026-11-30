package com.elcafe.modules.financial.service;

import com.elcafe.modules.financial.entity.Account;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import com.elcafe.modules.financial.entity.PurchaseOrderItem;
import com.elcafe.modules.financial.repository.AccountRepository;
import com.elcafe.modules.financial.repository.PurchaseOrderItemRepository;
import com.elcafe.modules.financial.repository.PurchaseOrderRepository;
import com.elcafe.modules.inventory.entity.Ingredient;
import com.elcafe.modules.inventory.entity.InventoryBatch;
import com.elcafe.modules.inventory.enums.CostChangeReason;
import com.elcafe.modules.inventory.repository.InventoryIngredientRepository;
import com.elcafe.modules.inventory.service.CostHistoryService;
import com.elcafe.modules.inventory.service.InventoryBatchService;
import com.elcafe.modules.inventory.service.InventoryService;
import com.elcafe.modules.inventory.service.InventoryValuationService;
import com.elcafe.modules.inventory.dto.BatchRequest;
import com.elcafe.modules.restaurant.entity.Restaurant;
import com.elcafe.modules.restaurant.repository.RestaurantRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseOrderService {

    private final PurchaseOrderRepository purchaseOrderRepository;
    private final PurchaseOrderItemRepository purchaseOrderItemRepository;
    private final RestaurantRepository restaurantRepository;
    private final InventoryIngredientRepository ingredientRepository;
    private final AccountRepository accountRepository;
    private final JournalService journalService;
    private final InventoryService inventoryService;
    private final ExpenseService expenseService;
    private final com.elcafe.modules.financial.repository.ExpenseRepository expenseRepository;
    private final InventoryBatchService batchService;
    private final CostHistoryService costHistoryService;
    private final InventoryValuationService valuationService;

    @Transactional
    public PurchaseOrder createPurchaseOrder(PurchaseOrder purchaseOrder, List<PurchaseOrderItem> items) {
        log.info("Creating purchase order for restaurant: {}", purchaseOrder.getRestaurant().getId());

        // Generate PO number
        String poNumber = generatePoNumber(purchaseOrder.getRestaurant().getId());
        purchaseOrder.setPoNumber(poNumber);
        purchaseOrder.setStatus(PurchaseOrder.Status.APPROVED);  // Created as approved
        purchaseOrder.setPaymentStatus(PurchaseOrder.PaymentStatus.UNPAID);

        PurchaseOrder savedPo = purchaseOrderRepository.save(purchaseOrder);

        // Add items
        for (PurchaseOrderItem item : items) {
            item.setPurchaseOrder(savedPo);
            savedPo.addItem(item);
        }

        purchaseOrderRepository.save(savedPo);

        log.info("Purchase order created: {}", poNumber);
        return savedPo;
    }

    @Transactional
    public PurchaseOrder approvePurchaseOrder(Long poId, String approvedBy) {
        log.info("Approving purchase order: {}", poId);

        PurchaseOrder po = purchaseOrderRepository.findById(poId)
                .orElseThrow(() -> new RuntimeException("Purchase order not found"));

        if (po.getStatus() != PurchaseOrder.Status.DRAFT &&
            po.getStatus() != PurchaseOrder.Status.PENDING_APPROVAL) {
            throw new RuntimeException("Only draft or pending orders can be approved");
        }

        po.setStatus(PurchaseOrder.Status.APPROVED);
        po.setApprovedBy(approvedBy);
        po.setApprovedAt(LocalDateTime.now());

        return purchaseOrderRepository.save(po);
    }

    @Transactional
    public PurchaseOrder receivePurchaseOrder(Long poId, LocalDate actualDeliveryDate,
                                             String receivedBy, List<ReceivedItem> receivedItems) {
        log.info("Receiving purchase order: {}", poId);

        PurchaseOrder po = purchaseOrderRepository.findById(poId)
                .orElseThrow(() -> new RuntimeException("Purchase order not found"));

        if (po.getStatus() != PurchaseOrder.Status.APPROVED &&
            po.getStatus() != PurchaseOrder.Status.ORDERED) {
            throw new RuntimeException("Only approved/ordered POs can be received");
        }

        po.setActualDeliveryDate(actualDeliveryDate);
        po.setReceivedBy(receivedBy);
        po.setReceivedAt(LocalDateTime.now());

        boolean fullyReceived = true;

        // Update received quantities and add to inventory
        for (ReceivedItem receivedItem : receivedItems) {
            PurchaseOrderItem item = purchaseOrderItemRepository.findById(receivedItem.getItemId())
                    .orElseThrow(() -> new RuntimeException("Purchase order item not found"));

            item.setReceivedQuantity(
                    (item.getReceivedQuantity() != null ? item.getReceivedQuantity() : BigDecimal.ZERO)
                            .add(receivedItem.getReceivedQuantity())
            );

            purchaseOrderItemRepository.save(item);

            // Add to inventory if linked to an ingredient
            if (item.getIngredient() != null) {
                Ingredient ingredient = item.getIngredient();
                BigDecimal quantity = receivedItem.getReceivedQuantity();
                BigDecimal unitPrice = item.getUnitPrice();

                // Create a batch with cost tracking
                try {
                    BatchRequest batchRequest = new BatchRequest();
                    batchRequest.setIngredientId(ingredient.getId());
                    batchRequest.setQuantity(quantity);
                    batchRequest.setReceivedDate(actualDeliveryDate);
                    batchRequest.setCostPerUnit(unitPrice);
                    batchRequest.setPoReference(po.getPoNumber());
                    batchRequest.setNotes("Auto-created from PO: " + po.getPoNumber());

                    InventoryBatch batch = batchService.createBatch(batchRequest);

                    // Update weighted average cost
                    ingredient.updateWeightedAverageCost(quantity, unitPrice);
                    ingredientRepository.save(ingredient);

                    // Record cost history if cost changed significantly
                    if (unitPrice != null && ingredient.getCostPerUnit() != null &&
                        unitPrice.compareTo(ingredient.getCostPerUnit()) != 0) {
                        costHistoryService.recordCostChangeFromPurchase(
                                ingredient.getId(), unitPrice, batch, po.getId(), receivedBy);
                    }

                    // Recalculate WAC from all active batches
                    valuationService.recalculateWAC(ingredient.getId());

                    log.info("Created batch {} with cost {} for ingredient {}",
                            batch.getBatchNumber(), unitPrice, ingredient.getName());

                } catch (Exception e) {
                    log.warn("Failed to create batch for PO item, falling back to simple stock add: {}",
                            e.getMessage());
                    // Fallback to simple stock add
                    inventoryService.addStock(
                            ingredient.getId(),
                            quantity,
                            "PO Receipt: " + po.getPoNumber(),
                            receivedBy
                    );
                }
            }

            // Check if fully received
            if (item.getReceivedQuantity().compareTo(item.getQuantity()) < 0) {
                fullyReceived = false;
            }
        }

        po.setStatus(fullyReceived ? PurchaseOrder.Status.RECEIVED : PurchaseOrder.Status.PARTIALLY_RECEIVED);

        PurchaseOrder savedPo = purchaseOrderRepository.save(po);

        // Create journal entry for inventory and accounts payable
        if (fullyReceived) {
            createPurchaseJournalEntry(savedPo, receivedBy);

            // Record the purchase as an expense, so money spent on stock shows up
            // in the expense total and reduces profit.
            //
            // This was removed when net profit charged COGS instead: expensing at
            // receipt AND charging COGS at sale counted the same goods twice. The
            // profit line is cash basis again (see DashboardService), COGS is no
            // longer a period cost, and without this row a purchase order's cost
            // reached the books nowhere at all — the journal entry below is a
            // balance-sheet move, not an expense.
            //
            // Enter each purchase once. With this in place a PO records its own
            // expense, so the same purchase must NOT also be typed in on the
            // Expenses screen.
            if (expenseRepository.findByPurchaseOrderId(savedPo.getId()).isEmpty()) {
                try {
                    BigDecimal subtotal = savedPo.getSubtotal() != null
                            ? savedPo.getSubtotal()
                            : (savedPo.getTotalAmount() != null ? savedPo.getTotalAmount() : BigDecimal.ZERO);
                    BigDecimal taxAmount = savedPo.getTaxAmount() != null
                            ? savedPo.getTaxAmount()
                            : BigDecimal.ZERO;
                    expenseService.createExpenseFromPurchaseOrder(
                            savedPo.getRestaurant(), savedPo.getId(), savedPo.getPoNumber(),
                            savedPo.getSupplierName(), subtotal, taxAmount,
                            savedPo.getActualDeliveryDate() != null
                                    ? savedPo.getActualDeliveryDate() : LocalDate.now(),
                            receivedBy);
                } catch (Exception e) {
                    // An expense row must never fail the receipt — the stock is
                    // already in inventory by this point.
                    log.error("Failed to create expense for received PO {}: {}",
                            savedPo.getPoNumber(), e.getMessage());
                }
            } else {
                log.debug("PO {} already has an expense row; not creating another",
                        savedPo.getPoNumber());
            }
        }

        log.info("Purchase order received: {}", po.getPoNumber());
        return savedPo;
    }

    @Transactional
    public PurchaseOrder recordPayment(Long poId, LocalDate paymentDate, BigDecimal amount,
                                      String paymentMethod, String recordedBy) {
        log.info("Recording payment for purchase order: {}", poId);

        PurchaseOrder po = purchaseOrderRepository.findById(poId)
                .orElseThrow(() -> new RuntimeException("Purchase order not found"));

        BigDecimal currentPaid = po.getPaidAmount() != null ? po.getPaidAmount() : BigDecimal.ZERO;
        BigDecimal newPaidAmount = currentPaid.add(amount);

        if (newPaidAmount.compareTo(po.getTotalAmount()) > 0) {
            throw new RuntimeException("Payment amount exceeds total amount due");
        }

        po.setPaidAmount(newPaidAmount);
        po.updatePaymentStatus();

        PurchaseOrder savedPo = purchaseOrderRepository.save(po);

        // Create journal entry for payment
        createPaymentJournalEntry(savedPo, amount, paymentMethod, paymentDate, recordedBy);

        // Update linked expense payment status when PO is fully paid
        if (savedPo.getPaymentStatus() == PurchaseOrder.PaymentStatus.PAID) {
            try {
                expenseService.updateExpensePaymentByPurchaseOrderId(savedPo.getId(), paymentDate, recordedBy);
            } catch (Exception e) {
                log.warn("Failed to update expense payment for PO {}: {}", savedPo.getPoNumber(), e.getMessage());
            }
        }

        log.info("Payment recorded for PO: {}, amount: {}", po.getPoNumber(), amount);
        return savedPo;
    }

    public List<PurchaseOrder> getPurchaseOrdersByRestaurant(Long restaurantId) {
        return purchaseOrderRepository.findByRestaurant_Id(restaurantId);
    }

    /** Newest order first; id breaks ties so paging is stable within a day. */
    private static final org.springframework.data.domain.Sort NEWEST_FIRST =
            org.springframework.data.domain.Sort.by(
                    org.springframework.data.domain.Sort.Order.desc("orderDate"),
                    org.springframework.data.domain.Sort.Order.desc("id"));

    /** One page of the purchase orders matching the filter, newest first. */
    public org.springframework.data.domain.Page<PurchaseOrder> searchPurchaseOrders(
            Long restaurantId,
            com.elcafe.modules.financial.dto.PurchaseOrderFilter filter,
            int page, int size) {
        return purchaseOrderRepository.findAll(
                com.elcafe.modules.financial.repository.PurchaseOrderSpecifications.matching(restaurantId, filter),
                org.springframework.data.domain.PageRequest.of(page, size, NEWEST_FIRST));
    }

    /** Every purchase order matching the filter, newest first. */
    public List<PurchaseOrder> searchPurchaseOrders(
            Long restaurantId, com.elcafe.modules.financial.dto.PurchaseOrderFilter filter) {
        return purchaseOrderRepository.findAll(
                com.elcafe.modules.financial.repository.PurchaseOrderSpecifications.matching(restaurantId, filter),
                NEWEST_FIRST);
    }

    public PurchaseOrder getPurchaseOrderById(Long id) {
        return purchaseOrderRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Purchase order not found"));
    }

    public List<PurchaseOrder> getUnpaidOrders(Long restaurantId) {
        return purchaseOrderRepository.findUnpaidOrders(restaurantId);
    }

    private void createPurchaseJournalEntry(PurchaseOrder po, String recordedBy) {
        try {
            // Debit: Inventory, Credit: Accounts Payable
            Account inventoryAccount = accountRepository.findByRestaurant_IdAndCategory(
                    po.getRestaurant().getId(), Account.AccountCategory.INVENTORY
            ).stream().findFirst().orElse(null);

            Account apAccount = accountRepository.findByRestaurant_IdAndCategory(
                    po.getRestaurant().getId(), Account.AccountCategory.ACCOUNTS_PAYABLE
            ).stream().findFirst().orElse(null);

            if (inventoryAccount != null && apAccount != null) {
                journalService.createJournalEntry(
                        po.getRestaurant().getId(),
                        po.getActualDeliveryDate(),
                        "Purchase Order: " + po.getPoNumber(),
                        "PURCHASE_ORDER",
                        po.getId(),
                        inventoryAccount.getId(),
                        apAccount.getId(),
                        po.getTotalAmount(),
                        recordedBy
                );
            }
        } catch (Exception e) {
            log.warn("Failed to create purchase journal entry: {}", e.getMessage());
        }
    }

    private void createPaymentJournalEntry(PurchaseOrder po, BigDecimal amount,
                                          String paymentMethod, LocalDate paymentDate,
                                          String recordedBy) {
        try {
            // Debit: Accounts Payable, Credit: Cash/Bank
            Account apAccount = accountRepository.findByRestaurant_IdAndCategory(
                    po.getRestaurant().getId(), Account.AccountCategory.ACCOUNTS_PAYABLE
            ).stream().findFirst().orElse(null);

            Account.AccountCategory paymentCategory = paymentMethod.equals("CASH")
                    ? Account.AccountCategory.CASH
                    : Account.AccountCategory.BANK;

            Account paymentAccount = accountRepository.findByRestaurant_IdAndCategory(
                    po.getRestaurant().getId(), paymentCategory
            ).stream().findFirst().orElse(null);

            if (apAccount != null && paymentAccount != null) {
                journalService.createJournalEntry(
                        po.getRestaurant().getId(),
                        paymentDate,
                        "Payment for PO: " + po.getPoNumber(),
                        "PO_PAYMENT",
                        po.getId(),
                        apAccount.getId(),
                        paymentAccount.getId(),
                        amount,
                        recordedBy
                );
            }
        } catch (Exception e) {
            log.warn("Failed to create payment journal entry: {}", e.getMessage());
        }
    }

    private String generatePoNumber(Long restaurantId) {
        String datePrefix = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMM"));
        long count = purchaseOrderRepository.findByRestaurant_Id(restaurantId).stream()
                .filter(po -> po.getPoNumber().startsWith("PO-" + datePrefix))
                .count();
        return String.format("PO-%s-%04d", datePrefix, count + 1);
    }

    @lombok.Data
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    public static class ReceivedItem {
        public Long itemId;
        public BigDecimal receivedQuantity;
        public String notes;
    }

    /**
     * One-shot create + receive (full quantities) + payment (full amount).
     * Mirrors the manual click-flow (Approve → Receive → Record Payment)
     * but executes in a single transaction so a failure mid-way rolls
     * everything back, leaving no half-finished PO behind. Used by the
     * "Quick Add" UI for trivial market purchases where the buyer
     * already has the goods and paid cash.
     */
    @Transactional
    public PurchaseOrder createAndFinalize(PurchaseOrder purchaseOrder, List<PurchaseOrderItem> items,
                                            String paymentMethod, LocalDate paymentDate,
                                            String performedBy) {
        PurchaseOrder created = createPurchaseOrder(purchaseOrder, items);

        // Mark every line as received at its ordered quantity. The
        // service requires PO-attached item ids, which only exist after
        // the create save above persisted the children.
        LocalDate deliveryDate = paymentDate != null ? paymentDate : LocalDate.now();
        List<ReceivedItem> receivedItems = created.getItems().stream()
                .map(it -> {
                    ReceivedItem ri = new ReceivedItem();
                    ri.itemId = it.getId();
                    ri.receivedQuantity = it.getQuantity();
                    return ri;
                })
                .toList();
        PurchaseOrder received = receivePurchaseOrder(
                created.getId(), deliveryDate, performedBy, receivedItems);

        // NOTE: this branch used to book a financial_expenses row with
        // category = INVENTORY, on the argument that a cash market
        // purchase has "no later COGS recognition that would
        // double-count". That argument was wrong. receivePurchaseOrder
        // above puts the goods into inventory exactly like any other
        // PO — batches, stock levels and all — so when a product made
        // from them sells, RevenueService.recordCogs charges the same
        // cost again as COGS. A Quick Add purchase therefore hit the
        // books twice: once in full the moment it was entered, and
        // once more as the stock was sold. The purchase is already
        // recorded correctly as Dr Inventory / Cr A/P at receipt and
        // Dr A/P / Cr Cash at payment, which is where the cash outflow
        // belongs; expenses recognise it at sale time, once.
        // V153 soft-deletes the rows this code created.

        // Pay the full total. updatePaymentStatus on PurchaseOrder
        // transitions UNPAID → PAID when paid amount matches total.
        BigDecimal total = received.getTotalAmount() != null
                ? received.getTotalAmount()
                : BigDecimal.ZERO;
        if (total.signum() > 0) {
            return recordPayment(received.getId(), deliveryDate, total,
                    paymentMethod != null ? paymentMethod : "CASH",
                    performedBy);
        }
        return received;
    }
}
