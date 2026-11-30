package com.elcafe.modules.inventory.controller;

import com.elcafe.common.security.service.RestaurantAuthorizationService;
import com.elcafe.modules.auth.enums.UserRole;
import com.elcafe.modules.inventory.dto.AddStockRequest;
import com.elcafe.modules.inventory.dto.AdjustStockRequest;
import com.elcafe.modules.inventory.dto.IngredientRequest;
import com.elcafe.modules.inventory.dto.IngredientResponse;
import com.elcafe.security.UserPrincipal;
import com.elcafe.modules.inventory.entity.Ingredient;
import com.elcafe.modules.inventory.entity.InventoryTransaction;
import com.elcafe.modules.inventory.repository.InventoryIngredientRepository;
import com.elcafe.modules.inventory.repository.SupplierRepository;
import com.elcafe.modules.inventory.service.IngredientQueryService;
import com.elcafe.modules.inventory.service.InventoryService;
import com.elcafe.modules.inventory.service.StockOperationService;
import com.elcafe.modules.menu.service.ProductCostService;
import com.elcafe.modules.restaurant.entity.Restaurant;
import com.elcafe.modules.restaurant.repository.RestaurantRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.core.MethodParameter;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InventoryIngredientControllerTest {

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Mock private InventoryIngredientRepository ingredientRepository;
    @Mock private RestaurantRepository restaurantRepository;
    @Mock private SupplierRepository supplierRepository;
    @Mock private InventoryService inventoryService;
    @Mock private IngredientQueryService ingredientQueryService;
    @Mock private ProductCostService productCostService;
    @Mock private StockOperationService stockOperationService;
    @Mock private RestaurantAuthorizationService restaurantAuthorizationService;
    @InjectMocks private InventoryIngredientController controller;

    private Restaurant restaurant;
    private Ingredient ingredient;
    private IngredientResponse response;

    @BeforeEach
    void setUp() {
        UserPrincipal testUser = new UserPrincipal(1L, "admin@test.com", "pass", UserRole.ADMIN, true, 1L);
        HandlerMethodArgumentResolver authResolver = new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter parameter) {
                return parameter.hasParameterAnnotation(AuthenticationPrincipal.class);
            }
            @Override
            public Object resolveArgument(MethodParameter parameter, org.springframework.web.method.support.ModelAndViewContainer mavContainer,
                    org.springframework.web.context.request.NativeWebRequest webRequest, org.springframework.web.bind.support.WebDataBinderFactory binderFactory) {
                return testUser;
            }
        };
        mockMvc = MockMvcBuilders.standaloneSetup(controller).setCustomArgumentResolvers(authResolver).build();

        restaurant = new Restaurant();
        restaurant.setId(1L);
        restaurant.setName("Test Restaurant");

        ingredient = Ingredient.builder()
                .id(1L).name("Flour").unit("kg")
                .currentStock(new BigDecimal("100"))
                .minimumStock(new BigDecimal("10"))
                .reorderLevel(new BigDecimal("20"))
                .active(true).trackInventory(true).trackExpiry(false)
                .version(0L).build();
        ingredient.setRestaurant(restaurant);

        // The controller no longer builds responses itself: it asks the query service, which reads
        // the ingredient back inside a transaction. What that returns is what the client must get.
        response = IngredientResponse.builder()
                .id(1L).restaurantId(1L).restaurantName("Test Restaurant").name("Flour").unit("kg")
                .currentStock(new BigDecimal("100")).build();
        when(ingredientQueryService.get(1L)).thenReturn(response);
    }

    @Test @DisplayName("GET / — returns ingredients for restaurant")
    void getIngredients() throws Exception {
        when(ingredientQueryService.list(1L, null)).thenReturn(List.of(response));
        mockMvc.perform(get("/api/v1/inventory/ingredients").param("restaurantId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].name").value("Flour"));
        verify(restaurantAuthorizationService).validateRestaurantAccess(1L);
    }

    @Test
    @DisplayName("Class-level @PreAuthorize permits ADMIN, OPERATOR and WAITER")
    void classLevelPreAuthorize_permitsWaiter() {
        org.springframework.security.access.prepost.PreAuthorize ann =
                InventoryIngredientController.class.getAnnotation(
                        org.springframework.security.access.prepost.PreAuthorize.class);
        assertEquals(true, ann != null, "Class must carry @PreAuthorize");
        String expr = ann.value();
        // Tolerates any whitespace/quote style. We only care the role list
        // contains ADMIN, OPERATOR and WAITER — the three roles allowed
        // to read the ingredient catalog.
        assertEquals(true, expr.contains("ADMIN"),    "WAITER role missing from " + expr);
        assertEquals(true, expr.contains("OPERATOR"), "OPERATOR role missing from " + expr);
        assertEquals(true, expr.contains("WAITER"),   "WAITER role missing from " + expr);
    }

    @Test @DisplayName("GET /{id} — returns single ingredient")
    void getById() throws Exception {
        mockMvc.perform(get("/api/v1/inventory/ingredients/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Flour"));
        // Access is checked against the restaurant the ingredient belongs to.
        verify(restaurantAuthorizationService).validateRestaurantAccess(1L);
    }

    @Test @DisplayName("GET /low-stock — returns low stock ingredients")
    void getLowStock() throws Exception {
        when(ingredientQueryService.listLowStock(1L)).thenReturn(List.of(response));
        mockMvc.perform(get("/api/v1/inventory/ingredients/low-stock").param("restaurantId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("Flour"));
    }

    @Test @DisplayName("GET /reorder — returns reorder ingredients")
    void getReorder() throws Exception {
        when(ingredientQueryService.listNeedingReorder(1L)).thenReturn(List.of(response));
        mockMvc.perform(get("/api/v1/inventory/ingredients/reorder").param("restaurantId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("Flour"));
    }

    @Test @DisplayName("POST / — creates ingredient")
    void create() throws Exception {
        IngredientRequest request = IngredientRequest.builder()
                .restaurantId(1L).name("Flour").unit("kg")
                .currentStock(BigDecimal.ZERO).minimumStock(BigDecimal.TEN)
                .reorderLevel(new BigDecimal("20")).build();
        when(restaurantRepository.findById(1L)).thenReturn(Optional.of(restaurant));
        when(ingredientRepository.save(any(Ingredient.class))).thenAnswer(i -> {
            Ingredient saved = i.getArgument(0);
            saved.setId(1L);
            saved.setRestaurant(restaurant);
            return saved;
        });

        mockMvc.perform(post("/api/v1/inventory/ingredients")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.restaurantName").value("Test Restaurant"));
    }

    @Test @DisplayName("PUT /{id} — updates ingredient")
    void update() throws Exception {
        IngredientRequest request = IngredientRequest.builder()
                .restaurantId(1L).name("Updated Flour").unit("kg")
                .currentStock(new BigDecimal("100")).minimumStock(BigDecimal.TEN)
                .reorderLevel(new BigDecimal("20"))
                .active(true).trackInventory(true).trackExpiry(false).build();
        when(ingredientRepository.findById(1L)).thenReturn(Optional.of(ingredient));
        when(ingredientRepository.save(any(Ingredient.class))).thenAnswer(i -> {
            Ingredient saved = i.getArgument(0);
            saved.setRestaurant(restaurant);
            return saved;
        });

        mockMvc.perform(put("/api/v1/inventory/ingredients/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());
        verify(productCostService).recalculateProductsUsingIngredient(1L);
    }

    @Test @DisplayName("PUT /{id} — does not overwrite currentStock")
    void update_doesNotOverwriteCurrentStock() throws Exception {
        ingredient.setCurrentStock(new BigDecimal("100"));

        IngredientRequest request = IngredientRequest.builder()
                .restaurantId(1L).name("Updated Flour").unit("kg")
                .currentStock(new BigDecimal("999")).minimumStock(BigDecimal.TEN)
                .reorderLevel(new BigDecimal("20"))
                .active(true).trackInventory(true).trackExpiry(false).build();
        when(ingredientRepository.findById(1L)).thenReturn(Optional.of(ingredient));
        when(ingredientRepository.save(any(Ingredient.class))).thenAnswer(i -> {
            Ingredient saved = i.getArgument(0);
            saved.setRestaurant(restaurant);
            return saved;
        });

        mockMvc.perform(put("/api/v1/inventory/ingredients/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        ArgumentCaptor<Ingredient> captor = ArgumentCaptor.forClass(Ingredient.class);
        verify(ingredientRepository).save(captor.capture());
        assertEquals(0, new BigDecimal("100").compareTo(captor.getValue().getCurrentStock()),
                "PUT must not overwrite currentStock — stock should remain 100 even though request sent 999");
    }

    @Test @DisplayName("PUT /{id} — accepts an edit that does not carry the stock, which is how the inventory screen sends it")
    void update_withoutCurrentStock() throws Exception {
        IngredientRequest request = IngredientRequest.builder()
                .restaurantId(1L).name("Updated Flour").unit("kg")
                .minimumStock(BigDecimal.TEN).reorderLevel(new BigDecimal("20"))
                .active(true).trackInventory(true).trackExpiry(false).build();
        when(ingredientRepository.findById(1L)).thenReturn(Optional.of(ingredient));
        when(ingredientRepository.save(any(Ingredient.class))).thenAnswer(i -> i.getArgument(0));

        mockMvc.perform(put("/api/v1/inventory/ingredients/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        ArgumentCaptor<Ingredient> captor = ArgumentCaptor.forClass(Ingredient.class);
        verify(ingredientRepository).save(captor.capture());
        assertEquals("Updated Flour", captor.getValue().getName());
        assertEquals(0, new BigDecimal("100").compareTo(captor.getValue().getCurrentStock()),
                "an edit leaves the stock where it was");
    }

    @Test @DisplayName("POST / — still refuses a new ingredient that does not say how much of it there is")
    void create_withoutCurrentStock() throws Exception {
        IngredientRequest request = IngredientRequest.builder()
                .restaurantId(1L).name("Flour").unit("kg")
                .minimumStock(BigDecimal.TEN).reorderLevel(new BigDecimal("20")).build();

        mockMvc.perform(post("/api/v1/inventory/ingredients")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
        verify(ingredientRepository, never()).save(any(Ingredient.class));
    }

    @Test @DisplayName("DELETE /{id} — deletes ingredient")
    void deleteIngredient() throws Exception {
        when(ingredientRepository.findById(1L)).thenReturn(Optional.of(ingredient));
        mockMvc.perform(delete("/api/v1/inventory/ingredients/1"))
                .andExpect(status().isOk());
        verify(ingredientRepository).deleteById(1L);
    }

    @Test @DisplayName("POST /{id}/add-stock — adds stock")
    void addStock() throws Exception {
        AddStockRequest request = AddStockRequest.builder()
                .quantity(new BigDecimal("50")).notes("Received delivery").build();
        when(ingredientRepository.findById(1L)).thenReturn(Optional.of(ingredient));

        mockMvc.perform(post("/api/v1/inventory/ingredients/1/add-stock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restaurantName").value("Test Restaurant"));
        verify(inventoryService).addStock(eq(1L), eq(new BigDecimal("50")), eq("Received delivery"), anyString());
    }

    @Test @DisplayName("POST /{id}/adjust-stock — adjusts stock")
    void adjustStock() throws Exception {
        AdjustStockRequest request = AdjustStockRequest.builder()
                .newQuantity(new BigDecimal("90")).notes("Physical count correction").build();
        when(ingredientRepository.findById(1L)).thenReturn(Optional.of(ingredient));

        mockMvc.perform(post("/api/v1/inventory/ingredients/1/adjust-stock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restaurantName").value("Test Restaurant"));
        verify(inventoryService).adjustStock(eq(1L), eq(new BigDecimal("90")), eq("Physical count correction"), anyString());
    }

    @Test @DisplayName("GET /{id}/transactions — returns transaction history")
    void getTransactions() throws Exception {
        when(ingredientRepository.findById(1L)).thenReturn(Optional.of(ingredient));
        when(inventoryService.getTransactionHistory(1L)).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/inventory/ingredients/1/transactions"))
                .andExpect(status().isOk());
    }

    @Test @DisplayName("GET /{id}/reconcile — reconciles single ingredient")
    void reconcile() throws Exception {
        when(ingredientRepository.findById(1L)).thenReturn(Optional.of(ingredient));
        StockOperationService.StockReconciliationResult result =
                new StockOperationService.StockReconciliationResult(
                        1L, "Flour", new BigDecimal("100"), new BigDecimal("100"),
                        BigDecimal.ZERO, true, "Stock is consistent");
        when(stockOperationService.reconcileStock(1L)).thenReturn(result);

        mockMvc.perform(get("/api/v1/inventory/ingredients/1/reconcile"))
                .andExpect(status().isOk());
    }

    @Test @DisplayName("GET /reconcile — reconciles all for restaurant")
    void reconcileAll() throws Exception {
        when(stockOperationService.reconcileAllStock(1L)).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/inventory/ingredients/reconcile").param("restaurantId", "1"))
                .andExpect(status().isOk());
    }
}
