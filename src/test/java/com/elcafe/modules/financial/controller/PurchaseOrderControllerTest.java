package com.elcafe.modules.financial.controller;

import com.elcafe.modules.financial.entity.PurchaseOrder;
import com.elcafe.modules.financial.service.PurchaseOrderService;
import com.elcafe.modules.inventory.repository.InventoryIngredientRepository;
import com.elcafe.modules.inventory.repository.SupplierRepository;
import com.elcafe.modules.financial.repository.ExpenseRepository;
import com.elcafe.modules.restaurant.repository.RestaurantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.elcafe.modules.financial.dto.PurchaseOrderFilter;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PurchaseOrderControllerTest {

    private MockMvc mockMvc;
    @Mock private PurchaseOrderService purchaseOrderService;
    @Mock private RestaurantRepository restaurantRepository;
    @Mock private InventoryIngredientRepository ingredientRepository;
    @Mock private SupplierRepository supplierRepository;
    @Mock private ExpenseRepository expenseRepository;
    @InjectMocks private PurchaseOrderController controller;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new com.elcafe.exception.GlobalExceptionHandler())
                .build();
    }

    @Test @DisplayName("GET / returns POs") void getAll() throws Exception {
        when(purchaseOrderService.getPurchaseOrdersByRestaurant(1L)).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/financial/purchase-orders").param("restaurantId", "1")).andExpect(status().isOk());
    }
    @Test @DisplayName("GET / with no paging or filter takes the legacy list path")
    void legacyPathUntouched() throws Exception {
        when(purchaseOrderService.getPurchaseOrdersByRestaurant(1L)).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/financial/purchase-orders").param("restaurantId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

        verify(purchaseOrderService, never()).searchPurchaseOrders(any(), any(), anyInt(), anyInt());
        verify(purchaseOrderService, never()).searchPurchaseOrders(any(), any());
    }

    @Test @DisplayName("GET / with page+size returns a Page and passes every filter through")
    void pagedAndFiltered() throws Exception {
        PurchaseOrder po = PurchaseOrder.builder().id(7L).poNumber("PO-007").totalAmount(BigDecimal.TEN)
                .restaurant(com.elcafe.modules.waiter.helper.TestDataFactory.createRestaurant()).build();
        when(purchaseOrderService.searchPurchaseOrders(eq(1L), any(), eq(2), eq(20)))
                .thenReturn(new PageImpl<>(List.of(po), PageRequest.of(2, 20), 41));

        mockMvc.perform(get("/api/v1/financial/purchase-orders")
                        .param("restaurantId", "1").param("page", "2").param("size", "20")
                        .param("status", "received").param("paymentStatus", "UNPAID")
                        .param("supplierId", "5").param("from", "2026-11-01").param("to", "2026-11-30")
                        .param("search", "metro"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].poNumber").value("PO-007"))
                .andExpect(jsonPath("$.data.totalElements").value(41))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.number").value(2));

        ArgumentCaptor<PurchaseOrderFilter> filter = ArgumentCaptor.forClass(PurchaseOrderFilter.class);
        verify(purchaseOrderService).searchPurchaseOrders(eq(1L), filter.capture(), eq(2), eq(20));
        assertThat(filter.getValue().status()).isEqualTo(PurchaseOrder.Status.RECEIVED);
        assertThat(filter.getValue().paymentStatus()).isEqualTo(PurchaseOrder.PaymentStatus.UNPAID);
        assertThat(filter.getValue().supplierId()).isEqualTo(5L);
        assertThat(filter.getValue().from()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(filter.getValue().to()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(filter.getValue().search()).isEqualTo("metro");
    }

    @Test @DisplayName("page size is clamped and a negative page becomes the first")
    void pageBoundsClamped() throws Exception {
        when(purchaseOrderService.searchPurchaseOrders(eq(1L), any(), eq(0), eq(200)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 200), 0));

        mockMvc.perform(get("/api/v1/financial/purchase-orders")
                        .param("restaurantId", "1").param("page", "-3").param("size", "100000"))
                .andExpect(status().isOk());

        verify(purchaseOrderService).searchPurchaseOrders(eq(1L), any(), eq(0), eq(200));
    }

    @Test @DisplayName("a filter without paging returns a plain filtered list")
    void filteredWithoutPaging() throws Exception {
        when(purchaseOrderService.searchPurchaseOrders(eq(1L), any())).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/financial/purchase-orders")
                        .param("restaurantId", "1").param("status", "DRAFT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

        verify(purchaseOrderService, never()).getPurchaseOrdersByRestaurant(any());
    }

    @Test @DisplayName("an unknown status or a reversed date range is a 400, not a 500")
    void badFilterIsBadRequest() throws Exception {
        mockMvc.perform(get("/api/v1/financial/purchase-orders")
                        .param("restaurantId", "1").param("status", "NOPE"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/financial/purchase-orders")
                        .param("restaurantId", "1").param("from", "2026-11-30").param("to", "2026-11-01"))
                .andExpect(status().isBadRequest());
    }

    @Test @DisplayName("GET /{id}") void getById() throws Exception {
        when(purchaseOrderService.getPurchaseOrderById(1L)).thenReturn(
                PurchaseOrder.builder().id(1L).totalAmount(BigDecimal.ZERO)
                        .restaurant(com.elcafe.modules.waiter.helper.TestDataFactory.createRestaurant()).build());
        mockMvc.perform(get("/api/v1/financial/purchase-orders/1")).andExpect(status().isOk());
    }
}
