package com.elcafe.modules.financial.controller;

import com.elcafe.common.security.service.RestaurantAuthorizationService;
import com.elcafe.modules.financial.dto.PurchaseOrderResponse;
import com.elcafe.modules.financial.service.PurchaseOrderQueryService;
import com.elcafe.modules.financial.service.PurchaseOrderService;
import com.elcafe.modules.inventory.repository.InventoryIngredientRepository;
import com.elcafe.modules.inventory.repository.SupplierRepository;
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

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PurchaseOrderControllerTest {

    private MockMvc mockMvc;
    @Mock private PurchaseOrderService purchaseOrderService;
    @Mock private PurchaseOrderQueryService purchaseOrderQueryService;
    @Mock private RestaurantRepository restaurantRepository;
    @Mock private InventoryIngredientRepository ingredientRepository;
    @Mock private SupplierRepository supplierRepository;
    @Mock private RestaurantAuthorizationService restaurantAuthorizationService;
    @InjectMocks private PurchaseOrderController controller;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test @DisplayName("GET / returns POs") void getAll() throws Exception {
        when(purchaseOrderQueryService.listByRestaurant(1L)).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/financial/purchase-orders").param("restaurantId", "1")).andExpect(status().isOk());
    }
    @Test @DisplayName("GET /{id}") void getById() throws Exception {
        when(purchaseOrderQueryService.get(1L)).thenReturn(
                PurchaseOrderResponse.builder().id(1L).totalAmount(BigDecimal.ZERO).build());
        mockMvc.perform(get("/api/v1/financial/purchase-orders/1")).andExpect(status().isOk());
    }
}
