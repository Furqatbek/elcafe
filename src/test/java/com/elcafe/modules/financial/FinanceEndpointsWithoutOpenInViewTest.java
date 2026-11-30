package com.elcafe.modules.financial;

import com.elcafe.modules.auth.entity.User;
import com.elcafe.modules.auth.enums.UserRole;
import com.elcafe.modules.auth.repository.UserRepository;
import com.elcafe.modules.financial.entity.Expense;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import com.elcafe.modules.financial.entity.PurchaseOrderItem;
import com.elcafe.modules.financial.repository.ExpenseRepository;
import com.elcafe.modules.financial.repository.PurchaseOrderRepository;
import com.elcafe.modules.inventory.entity.Ingredient;
import com.elcafe.modules.inventory.entity.Supplier;
import com.elcafe.modules.inventory.repository.InventoryIngredientRepository;
import com.elcafe.modules.inventory.repository.SupplierRepository;
import com.elcafe.modules.restaurant.entity.Restaurant;
import com.elcafe.modules.restaurant.repository.RestaurantRepository;
import com.elcafe.security.JwtUtil;
import com.elcafe.security.UserPrincipal;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The purchase-order and expense endpoints, with real rows and no request-scoped session.
 *
 * <p>These controllers mapped entities to responses themselves. After open-in-view went off that
 * meant reaching lazy associations with no session, and every one of the reads here returned 500 as
 * soon as a restaurant had a single row. The existing controller tests could not see it: they mock
 * the service and hand back an empty list, and an empty list has nothing lazy in it.
 *
 * <p>So this runs the whole stack against a database and asserts the parts of each payload that sit
 * behind a lazy association — a purchase order's lines, a line's ingredient, the supplier's terms,
 * the restaurant's name. Those are exactly what fails when a response is built in the wrong place.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:financeosiv;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;"
                + "DB_CLOSE_ON_EXIT=FALSE;DATABASE_TO_UPPER=FALSE;NON_KEYWORDS=VALUE;"
                + "INIT=CREATE SCHEMA IF NOT EXISTS public",
        "management.health.redis.enabled=false",
        // The point of the test: production runs with this off.
        "spring.jpa.open-in-view=false",
})
class FinanceEndpointsWithoutOpenInViewTest {

    private static final String AUTH = "Authorization";
    private static final String PO = "/api/v1/financial/purchase-orders";
    private static final String EXPENSES = "/api/v1/financial/expenses";

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RestaurantRepository restaurantRepository;
    @Autowired private PurchaseOrderRepository purchaseOrderRepository;
    @Autowired private ExpenseRepository expenseRepository;
    @Autowired private SupplierRepository supplierRepository;
    @Autowired private InventoryIngredientRepository ingredientRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;

    private Restaurant restaurant;
    private String adminToken;
    private Long purchaseOrderId;
    private Long draftPurchaseOrderId;
    private Long expenseId;
    private Long unapprovedExpenseId;
    private Long unpaidExpenseId;

    @BeforeAll
    void seed() {
        restaurant = restaurantRepository.save(
                Restaurant.builder().name("Lazy Finance").address("1 Test St").active(true).build());

        User admin = userRepository.save(User.builder()
                .email("lazy.finance@test.com").password(passwordEncoder.encode("pw"))
                .firstName("L").lastName("F").role(UserRole.ADMIN).active(true)
                .restaurantId(restaurant.getId()).build());
        adminToken = "Bearer " + jwtUtil.generateAccessToken(UserPrincipal.create(admin));

        Supplier supplier = supplierRepository.save(Supplier.builder()
                .restaurant(restaurant).name("Chorsu Bazaar").paymentTerms("Net 14").build());
        Ingredient rice = ingredientRepository.save(Ingredient.builder()
                .restaurant(restaurant).name("Rice").unit("kg")
                .currentStock(BigDecimal.TEN).minimumStock(BigDecimal.ONE).build());

        // Supplier, a line, and that line's ingredient: three lazy hops a response has to make.
        PurchaseOrder received = PurchaseOrder.builder()
                .restaurant(restaurant).supplier(supplier).poNumber("PO-LAZY-1").supplierName("Chorsu Bazaar")
                .orderDate(LocalDate.now()).status(PurchaseOrder.Status.RECEIVED).build();
        received.addItem(PurchaseOrderItem.builder()
                .ingredient(rice).itemName("Rice").quantity(new BigDecimal("10")).unit("kg")
                .unitPrice(new BigDecimal("14000")).totalPrice(new BigDecimal("140000")).build());
        purchaseOrderId = purchaseOrderRepository.save(received).getId();

        PurchaseOrder draft = PurchaseOrder.builder()
                .restaurant(restaurant).poNumber("PO-LAZY-2").supplierName("Walk-in market")
                .orderDate(LocalDate.now()).build();
        draft.addItem(PurchaseOrderItem.builder()
                .itemName("Salt").quantity(BigDecimal.ONE).unit("kg")
                .unitPrice(new BigDecimal("5000")).totalPrice(new BigDecimal("5000")).build());
        draftPurchaseOrderId = purchaseOrderRepository.save(draft).getId();

        // Linked to the first purchase order, the way a quick-add purchase leaves it.
        expenseId = expenseRepository.save(expense("EXP-LAZY-1", "Rice from the bazaar")
                .category(Expense.ExpenseCategory.INVENTORY).purchaseOrderId(purchaseOrderId).build()).getId();
        unapprovedExpenseId = expenseRepository.save(expense("EXP-LAZY-2", "Rent").build()).getId();
        unpaidExpenseId = expenseRepository.save(expense("EXP-LAZY-3", "Electricity").build()).getId();
    }

    private Expense.ExpenseBuilder expense(String number, String description) {
        return Expense.builder()
                .restaurant(restaurant).expenseNumber(number).expenseDate(LocalDate.now())
                .category(Expense.ExpenseCategory.RENT).description(description)
                .amount(new BigDecimal("500000")).totalAmount(new BigDecimal("500000"));
    }

    private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        return request.header(AUTH, adminToken);
    }

    private String restaurantParam() {
        return String.valueOf(restaurant.getId());
    }

    // ------------------------------------------------------------------ purchase orders

    @Test
    @DisplayName("purchase order list: lines, the line's ingredient, the supplier's terms and the linked expense all arrive")
    void purchaseOrderList() throws Exception {
        mvc.perform(asAdmin(get(PO).param("restaurantId", restaurantParam())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.poNumber=='PO-LAZY-1')].restaurantName").value("Lazy Finance"))
                .andExpect(jsonPath("$.data[?(@.poNumber=='PO-LAZY-1')].supplierPaymentTerms").value("Net 14"))
                .andExpect(jsonPath("$.data[?(@.poNumber=='PO-LAZY-1')].items[0].itemName").value("Rice"))
                .andExpect(jsonPath("$.data[?(@.poNumber=='PO-LAZY-1')].items[0].ingredientName").value("Rice"))
                .andExpect(jsonPath("$.data[?(@.poNumber=='PO-LAZY-1')].expenseNumber").value("EXP-LAZY-1"))
                // No supplier record and no linked expense is a normal purchase order, not an error.
                .andExpect(jsonPath("$.data[?(@.poNumber=='PO-LAZY-2')].items[0].itemName").value("Salt"));
    }

    @Test
    @DisplayName("a single purchase order reads with its lines")
    void purchaseOrderById() throws Exception {
        mvc.perform(asAdmin(get(PO + "/" + purchaseOrderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.poNumber").value("PO-LAZY-1"))
                .andExpect(jsonPath("$.data.items[0].ingredientName").value("Rice"))
                .andExpect(jsonPath("$.data.expenseNumber").value("EXP-LAZY-1"));
    }

    @Test
    @DisplayName("approving a purchase order answers with the approved order, not a 500 after the fact")
    void approvePurchaseOrder() throws Exception {
        mvc.perform(asAdmin(post(PO + "/" + draftPurchaseOrderId + "/approve").param("approvedBy", "manager")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.approvedBy").value("manager"))
                .andExpect(jsonPath("$.data.items[0].itemName").value("Salt"));
    }

    @Test
    @DisplayName("a quick-add purchase is created, received and paid, and comes back whole")
    void quickAddPurchaseOrder() throws Exception {
        mvc.perform(asAdmin(post(PO)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"restaurantId\":" + restaurant.getId() + ",\"supplierName\":\"Market\","
                                + "\"orderDate\":\"" + LocalDate.now() + "\",\"autoFinalize\":true,"
                                + "\"paymentMethod\":\"CASH\",\"items\":[{\"itemName\":\"Onion\","
                                + "\"quantity\":2,\"unit\":\"kg\",\"unitPrice\":4000}]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("RECEIVED"))
                .andExpect(jsonPath("$.data.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Finance"))
                .andExpect(jsonPath("$.data.items[0].itemName").value("Onion"))
                // Quick add books its own expense; the response has to find it.
                .andExpect(jsonPath("$.data.expenseNumber").isNotEmpty());
    }

    // ------------------------------------------------------------------ expenses

    @Test
    @DisplayName("expense list: the restaurant's name arrives, with and without a date range")
    void expenseList() throws Exception {
        mvc.perform(asAdmin(get(EXPENSES).param("restaurantId", restaurantParam())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.expenseNumber=='EXP-LAZY-1')].restaurantName").value("Lazy Finance"));

        mvc.perform(asAdmin(get(EXPENSES).param("restaurantId", restaurantParam())
                        .param("startDate", LocalDate.now().minusDays(1).toString())
                        .param("endDate", LocalDate.now().plusDays(1).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.expenseNumber=='EXP-LAZY-1')].restaurantName").value("Lazy Finance"));
    }

    @Test
    @DisplayName("a single expense and the unpaid list both read")
    void expenseByIdAndUnpaid() throws Exception {
        mvc.perform(asAdmin(get(EXPENSES + "/" + expenseId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Finance"));

        mvc.perform(asAdmin(get(EXPENSES + "/unpaid").param("restaurantId", restaurantParam())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.expenseNumber=='EXP-LAZY-1')].restaurantName").value("Lazy Finance"));
    }

    @Test
    @DisplayName("approving an expense answers 200 — it used to save the approval and then report failure")
    void approveExpense() throws Exception {
        mvc.perform(asAdmin(post(EXPENSES + "/" + unapprovedExpenseId + "/approve").param("approvedBy", "manager")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvedBy").value("manager"))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Finance"));

        // And the answer matches what was stored, which is the half that was already true.
        assertThat(expenseRepository.findById(unapprovedExpenseId).orElseThrow().getApprovedBy())
                .isEqualTo("manager");
    }

    @Test
    @DisplayName("recording a payment answers 200 even where no chart of accounts loads the restaurant for it")
    void payExpense() throws Exception {
        // With accounts set up, posting the journal entry happened to load the restaurant and the
        // response survived by accident. A restaurant without them got the same payment and a 500.
        mvc.perform(asAdmin(post(EXPENSES + "/" + unpaidExpenseId + "/pay")
                        .param("paymentDate", LocalDate.now().toString()).param("recordedBy", "manager")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Finance"));
    }

    @Test
    @DisplayName("a new expense comes back whole")
    void createExpense() throws Exception {
        mvc.perform(asAdmin(post(EXPENSES)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"restaurantId\":" + restaurant.getId() + ",\"expenseDate\":\"" + LocalDate.now()
                                + "\",\"category\":\"SUPPLIES\",\"description\":\"Napkins\",\"amount\":12000,"
                                + "\"paymentMethod\":\"CASH\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Finance"))
                .andExpect(jsonPath("$.data.expenseNumber").isNotEmpty())
                .andExpect(jsonPath("$.data.totalAmount").value(12000.0));
    }
}
