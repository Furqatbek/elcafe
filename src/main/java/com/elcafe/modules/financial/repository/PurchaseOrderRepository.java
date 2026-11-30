package com.elcafe.modules.financial.repository;

import com.elcafe.modules.financial.entity.PurchaseOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long>,
        JpaSpecificationExecutor<PurchaseOrder> {

    List<PurchaseOrder> findByRestaurant_Id(Long restaurantId);

    Page<PurchaseOrder> findByRestaurant_Id(Long restaurantId, Pageable pageable);

    Optional<PurchaseOrder> findByPoNumber(String poNumber);

    List<PurchaseOrder> findByRestaurant_IdAndStatus(Long restaurantId, PurchaseOrder.Status status);

    List<PurchaseOrder> findByRestaurant_IdAndStatusIn(Long restaurantId, List<PurchaseOrder.Status> statuses);

    List<PurchaseOrder> findByRestaurant_IdAndPaymentStatus(Long restaurantId, PurchaseOrder.PaymentStatus paymentStatus);

    List<PurchaseOrder> findByRestaurant_IdAndSupplierName(Long restaurantId, String supplierName);

    List<PurchaseOrder> findByRestaurant_IdAndOrderDateBetween(
            Long restaurantId, LocalDate startDate, LocalDate endDate);

    @Query("SELECT po FROM FinancialPurchaseOrder po WHERE po.restaurant.id = :restaurantId " +
           "AND po.status IN ('APPROVED', 'ORDERED') " +
           "AND po.expectedDeliveryDate < :date")
    List<PurchaseOrder> findOverduePurchaseOrders(Long restaurantId, LocalDate date);

    @Query("SELECT po FROM FinancialPurchaseOrder po WHERE po.restaurant.id = :restaurantId " +
           "AND po.paymentStatus != 'PAID' " +
           "ORDER BY po.orderDate DESC")
    List<PurchaseOrder> findUnpaidOrders(Long restaurantId);

    @Query("SELECT po FROM FinancialPurchaseOrder po WHERE po.restaurant.id = :restaurantId " +
           "AND po.status = 'RECEIVED' AND po.paymentStatus != 'PAID' " +
           "ORDER BY po.actualDeliveryDate ASC")
    List<PurchaseOrder> findReceivedButUnpaid(Long restaurantId);

    /**
     * The numbers of some of a restaurant's purchase orders, as {@code [id, poNumber]} pairs, without
     * loading the orders. An id that belongs to another restaurant is not answered.
     */
    @Query("SELECT po.id, po.poNumber FROM FinancialPurchaseOrder po " +
           "WHERE po.restaurant.id = :restaurantId AND po.id IN :ids")
    List<Object[]> findNumbersByRestaurantAndIdIn(Long restaurantId, Collection<Long> ids);
}
