package com.elcafe.modules.financial;

import com.elcafe.modules.auth.entity.User;
import com.elcafe.modules.auth.enums.UserRole;
import com.elcafe.modules.auth.repository.UserRepository;
import com.elcafe.modules.financial.entity.Expense;
import com.elcafe.modules.financial.entity.PayrollEntry;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import com.elcafe.modules.financial.entity.PurchaseOrderItem;
import com.elcafe.modules.financial.repository.ExpenseRepository;
import com.elcafe.modules.financial.repository.PayrollEntryRepository;
import com.elcafe.modules.financial.repository.PurchaseOrderRepository;
import com.elcafe.modules.inventory.entity.Supplier;
import com.elcafe.modules.inventory.repository.SupplierRepository;
import com.elcafe.modules.restaurant.entity.Restaurant;
import com.elcafe.modules.restaurant.repository.RestaurantRepository;
import com.elcafe.modules.waiter.entity.Waiter;
import com.elcafe.modules.waiter.enums.WaiterRole;
import com.elcafe.modules.waiter.repository.WaiterRepository;
import com.elcafe.security.JwtUtil;
import com.elcafe.security.UserPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The paged, filtered lists behind the Purchase Orders and Expenses screens, against a database.
 *
 * <p>The dates are fixed and the data is arranged to be awkward on purpose: a block of rows that all
 * share one day and straddle several page boundaries, salaries paid in the middle of that block,
 * names with {@code %} and {@code _} in them, and a second restaurant holding rows that look just
 * like the first one's.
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
        "spring.jpa.open-in-view=false",
})
class FinanceSearchEndpointsTest {

    private static final String AUTH = "Authorization";
    private static final String PO_SEARCH = "/api/v1/financial/purchase-orders/search";
    private static final String EXPENSE_SEARCH = "/api/v1/financial/expenses/search";

    private static final LocalDate BUSY_DAY = LocalDate.of(2026, 3, 10);

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RestaurantRepository restaurantRepository;
    @Autowired private SupplierRepository supplierRepository;
    @Autowired private WaiterRepository waiterRepository;
    @Autowired private PurchaseOrderRepository purchaseOrderRepository;
    @Autowired private ExpenseRepository expenseRepository;
    @Autowired private PayrollEntryRepository payrollRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;

    private Restaurant venue;
    private Restaurant otherVenue;
    private String token;
    private Long metroSupplierId;
    private Long linkedPurchaseOrderId;

    /** Every purchase order of {@link #venue}, in the order the screen must show them. */
    private final List<String> purchaseOrdersNewestFirst = new ArrayList<>();
    /** Every ledger row of {@link #venue}, in the order the screen must show them. */
    private final List<String> ledgerNewestFirst = new ArrayList<>();

    @BeforeAll
    void seed() {
        venue = restaurantRepository.save(
                Restaurant.builder().name("Search Venue").address("1 Test St").active(true).build());
        otherVenue = restaurantRepository.save(
                Restaurant.builder().name("Somebody Else").address("2 Test St").active(true).build());

        User admin = userRepository.save(User.builder()
                .email("finance.search@test.com").password(passwordEncoder.encode("pw"))
                .firstName("Aziz").lastName("Karimov").role(UserRole.ADMIN).active(true)
                .restaurantId(venue.getId()).build());
        token = "Bearer " + jwtUtil.generateAccessToken(UserPrincipal.create(admin));

        seedPurchaseOrders();
        seedExpensesAndPayroll(admin);
    }

    // ------------------------------------------------------------------ purchase orders

    private void seedPurchaseOrders() {
        Supplier chorsu = supplierRepository.save(Supplier.builder().restaurant(venue).name("Chorsu Bazaar").build());
        Supplier metro = supplierRepository.save(Supplier.builder().restaurant(venue).name("Metro Cash").build());
        metroSupplierId = metro.getId();

        record Seeded(LocalDate date, Long id, String number) {
        }
        List<Seeded> seeded = new ArrayList<>();

        // Twenty-five orders on one day: with ten to a page, the day spans three pages.
        for (int i = 1; i <= 25; i++) {
            String number = String.format("PO-S-%03d", i);
            PurchaseOrder po = purchaseOrder(venue, number, "Chorsu Bazaar", BUSY_DAY)
                    .supplier(chorsu).status(PurchaseOrder.Status.RECEIVED)
                    .paymentStatus(PurchaseOrder.PaymentStatus.PAID).build();
            seeded.add(new Seeded(BUSY_DAY, save(po, "Rice"), number));
        }

        PurchaseOrder draft = purchaseOrder(venue, "PO-S-100", "Metro Cash", LocalDate.of(2026, 3, 20))
                .supplier(metro).build();
        seeded.add(new Seeded(draft.getOrderDate(), save(draft, "Oil"), "PO-S-100"));

        // A supplier typed by hand, in Cyrillic, with no supplier record behind it.
        PurchaseOrder approved = purchaseOrder(venue, "PO-S-101", "Базар Чорсу", LocalDate.of(2026, 2, 1))
                .status(PurchaseOrder.Status.APPROVED)
                .paymentStatus(PurchaseOrder.PaymentStatus.PARTIALLY_PAID).build();
        seeded.add(new Seeded(approved.getOrderDate(), save(approved, "Lamb"), "PO-S-101"));

        PurchaseOrder organic = purchaseOrder(venue, "PO-S-102", "100% Organic_Farm", LocalDate.of(2026, 3, 15))
                .status(PurchaseOrder.Status.RECEIVED).paymentStatus(PurchaseOrder.PaymentStatus.PAID).build();
        linkedPurchaseOrderId = save(organic, "Greens");
        seeded.add(new Seeded(organic.getOrderDate(), linkedPurchaseOrderId, "PO-S-102"));

        // Same supplier name, same busy day, another restaurant.
        save(purchaseOrder(otherVenue, "PO-S-900", "Chorsu Bazaar", BUSY_DAY).build(), "Rice");

        seeded.stream()
                .sorted(Comparator.comparing(Seeded::date).reversed()
                        .thenComparing(Seeded::id, Comparator.reverseOrder()))
                .forEach(po -> purchaseOrdersNewestFirst.add(po.number()));
    }

    private PurchaseOrder.PurchaseOrderBuilder purchaseOrder(Restaurant restaurant, String number,
                                                              String supplierName, LocalDate date) {
        return PurchaseOrder.builder()
                .restaurant(restaurant).poNumber(number).supplierName(supplierName).orderDate(date);
    }

    private Long save(PurchaseOrder po, String item) {
        po.addItem(PurchaseOrderItem.builder()
                .itemName(item).quantity(BigDecimal.ONE).unit("kg")
                .unitPrice(new BigDecimal("1000")).totalPrice(new BigDecimal("1000")).build());
        return purchaseOrderRepository.save(po).getId();
    }

    @Nested
    @DisplayName("purchase orders")
    class PurchaseOrders {

        @Test
        @DisplayName("the first page is the newest ten, and says how many there are in all")
        void firstPage() throws Exception {
            JsonNode page = purchaseOrders(Map.of("size", "10"));

            assertThat(page.get("totalElements").asLong()).isEqualTo(28);
            assertThat(page.get("totalPages").asInt()).isEqualTo(3);
            assertThat(page.get("number").asInt()).isZero();
            assertThat(page.get("size").asInt()).isEqualTo(10);
            assertThat(numbers(page, "poNumber")).containsExactlyElementsOf(purchaseOrdersNewestFirst.subList(0, 10));
            assertThat(numbers(page, "poNumber").get(0)).isEqualTo("PO-S-100");
        }

        @Test
        @DisplayName("paging through shows every order exactly once, in order, though 25 share a day")
        void everyOrderOnce() throws Exception {
            List<String> seen = new ArrayList<>();
            for (int page = 0; page < 3; page++) {
                seen.addAll(numbers(purchaseOrders(Map.of("size", "10", "page", String.valueOf(page))), "poNumber"));
            }

            // Without a tie-break the database may order same-day rows differently on each query,
            // and a paged list then repeats some orders and never shows others.
            assertThat(seen).containsExactlyElementsOf(purchaseOrdersNewestFirst);
        }

        @Test
        @DisplayName("each row still carries its lines and its linked expense")
        void rowsAreWhole() throws Exception {
            JsonNode row = purchaseOrders(Map.of("search", "PO-S-102")).get("content").get(0);

            assertThat(row.get("items").get(0).get("itemName").asText()).isEqualTo("Greens");
            // EXP-S-102 is seeded against this order.
            assertThat(row.get("expenseNumber").asText()).isEqualTo("EXP-S-102");
            assertThat(row.get("restaurantName").asText()).isEqualTo("Search Venue");
        }

        @Test
        @DisplayName("status, payment status and supplier each narrow the list")
        void singleFilters() throws Exception {
            assertThat(numbers(purchaseOrders(Map.of("status", "DRAFT")), "poNumber")).containsExactly("PO-S-100");
            assertThat(numbers(purchaseOrders(Map.of("paymentStatus", "PARTIALLY_PAID")), "poNumber"))
                    .containsExactly("PO-S-101");
            assertThat(numbers(purchaseOrders(Map.of("supplierId", String.valueOf(metroSupplierId))), "poNumber"))
                    .containsExactly("PO-S-100");
        }

        @Test
        @DisplayName("the date range is inclusive, and either end may be left open")
        void dateRange() throws Exception {
            assertThat(numbers(purchaseOrders(Map.of("startDate", "2026-03-15", "endDate", "2026-03-20")), "poNumber"))
                    .containsExactly("PO-S-100", "PO-S-102");
            assertThat(numbers(purchaseOrders(Map.of("startDate", "2026-03-11")), "poNumber"))
                    .containsExactly("PO-S-100", "PO-S-102");
            assertThat(numbers(purchaseOrders(Map.of("endDate", "2026-02-28")), "poNumber"))
                    .containsExactly("PO-S-101");
        }

        @Test
        @DisplayName("search matches PO number or supplier, whatever the case, Cyrillic included")
        void search() throws Exception {
            assertThat(numbers(purchaseOrders(Map.of("search", "metro")), "poNumber")).containsExactly("PO-S-100");
            assertThat(numbers(purchaseOrders(Map.of("search", "po-s-10")), "poNumber"))
                    .containsExactly("PO-S-100", "PO-S-102", "PO-S-101");
            assertThat(numbers(purchaseOrders(Map.of("search", "базар")), "poNumber")).containsExactly("PO-S-101");
            assertThat(numbers(purchaseOrders(Map.of("search", "  Metro  ")), "poNumber")).containsExactly("PO-S-100");
        }

        @Test
        @DisplayName("% and _ typed into the search box are text, not wildcards")
        void searchIsLiteral() throws Exception {
            // "100%" must not match PO-S-100, and "_" must not match every row.
            assertThat(numbers(purchaseOrders(Map.of("search", "100%")), "poNumber")).containsExactly("PO-S-102");
            assertThat(numbers(purchaseOrders(Map.of("search", "_")), "poNumber")).containsExactly("PO-S-102");
        }

        @Test
        @DisplayName("filters combine: all of them have to hold")
        void filtersCombine() throws Exception {
            JsonNode page = purchaseOrders(Map.of(
                    "status", "RECEIVED", "search", "chorsu",
                    "startDate", BUSY_DAY.toString(), "endDate", BUSY_DAY.toString(), "size", "50"));

            assertThat(page.get("totalElements").asLong()).isEqualTo(25);
            assertThat(purchaseOrders(Map.of("status", "DRAFT", "search", "chorsu")).get("totalElements").asLong())
                    .isZero();
        }

        @Test
        @DisplayName("an oversized page is cut to the limit, and a page past the end is empty rather than an error")
        void bounds() throws Exception {
            JsonNode huge = purchaseOrders(Map.of("size", "100000"));
            assertThat(huge.get("size").asInt()).isEqualTo(100);
            assertThat(huge.get("content")).hasSize(28);

            assertThat(purchaseOrders(Map.of("size", "0")).get("size").asInt()).isEqualTo(1);
            assertThat(purchaseOrders(Map.of("page", "-4")).get("number").asInt()).isZero();

            JsonNode beyond = purchaseOrders(Map.of("page", "40", "size", "10"));
            assertThat(beyond.get("content")).isEmpty();
            assertThat(beyond.get("totalElements").asLong()).isEqualTo(28);
        }

        @Test
        @DisplayName("another restaurant's orders never appear, and asking for them outright is refused")
        void tenantScoped() throws Exception {
            assertThat(purchaseOrdersNewestFirst).doesNotContain("PO-S-900");
            assertThat(numbers(purchaseOrders(Map.of("search", "PO-S-9")), "poNumber")).isEmpty();

            mvc.perform(asAdmin(get(PO_SEARCH)).param("restaurantId", String.valueOf(otherVenue.getId())))
                    .andExpect(status().isForbidden());
        }

        @Test
        @DisplayName("a filter value that means nothing is a 400, as is leaving the restaurant out")
        void badRequests() throws Exception {
            mvc.perform(asAdmin(get(PO_SEARCH)).param("restaurantId", String.valueOf(venue.getId()))
                    .param("status", "NOT_A_STATUS")).andExpect(status().isBadRequest());
            mvc.perform(asAdmin(get(PO_SEARCH))).andExpect(status().isBadRequest());
        }

        private JsonNode purchaseOrders(Map<String, String> params) throws Exception {
            return fetch(PO_SEARCH, params);
        }
    }

    // ------------------------------------------------------------------ expenses

    private void seedExpensesAndPayroll(User employee) {
        record Seeded(LocalDate date, boolean payroll, Long id, String number) {
        }
        List<Seeded> seeded = new ArrayList<>();

        // Thirty small expenses on one day.
        for (int i = 1; i <= 30; i++) {
            String number = String.format("EXP-S-%03d", i);
            Long id = expenseRepository.save(expense(number, "Supplies", BUSY_DAY, "1000")
                    .category(Expense.ExpenseCategory.SUPPLIES)
                    .paymentStatus(Expense.PaymentStatus.PAID).approvedBy("boss").build()).getId();
            seeded.add(new Seeded(BUSY_DAY, false, id, number));
        }

        Long rent = expenseRepository.save(expense("EXP-S-100", "March rent", LocalDate.of(2026, 3, 20), "5000000")
                .category(Expense.ExpenseCategory.RENT).vendor("Landlord LLC")
                .paymentMethod(Expense.PaymentMethod.BANK_TRANSFER).build()).getId();
        seeded.add(new Seeded(LocalDate.of(2026, 3, 20), false, rent, "EXP-S-100"));

        Long power = expenseRepository.save(expense("EXP-S-101", "Electricity 50%", LocalDate.of(2026, 3, 5), "700000")
                .category(Expense.ExpenseCategory.UTILITIES).approvedBy("boss")
                .paymentMethod(Expense.PaymentMethod.CARD).build()).getId();
        seeded.add(new Seeded(LocalDate.of(2026, 3, 5), false, power, "EXP-S-101"));

        Long rice = expenseRepository.save(expense("EXP-S-102", "Rice", LocalDate.of(2026, 2, 15), "140000")
                .category(Expense.ExpenseCategory.INVENTORY).vendor("Базар")
                .paymentStatus(Expense.PaymentStatus.PAID).approvedBy("boss")
                .purchaseOrderId(linkedPurchaseOrderId).build()).getId();
        seeded.add(new Seeded(LocalDate.of(2026, 2, 15), false, rice, "EXP-S-102"));

        // Deleted: must neither be listed nor counted.
        Expense deleted = expenseRepository.save(
                expense("EXP-S-DELETED", "Entered by mistake", LocalDate.of(2026, 3, 12), "9999999").build());
        deleted.softDelete("boss");
        expenseRepository.save(deleted);

        Waiter waiter = new Waiter();
        waiter.setRestaurantId(venue.getId());
        waiter.setName("Dilnoza");
        waiter.setPinCode("4821");
        waiter.setRole(WaiterRole.WAITER);
        waiter.setActive(true);
        waiter = waiterRepository.save(waiter);

        // February's salary, paid in March on the busy day: it belongs to March.
        Long paidOnBusyDay = payrollRepository.save(payroll("PAY-S-1", BUSY_DAY, "3000000")
                .employee(employee).payPeriodStart(LocalDate.of(2026, 2, 1)).payPeriodEnd(LocalDate.of(2026, 2, 28))
                .paymentMethod(PayrollEntry.PaymentMethod.CASH).build()).getId();
        seeded.add(new Seeded(BUSY_DAY, true, paidOnBusyDay, "PAY-S-1"));

        Long waiterPay = payrollRepository.save(payroll("PAY-S-2", LocalDate.of(2026, 3, 25), "2000000")
                .waiter(waiter).paymentMethod(PayrollEntry.PaymentMethod.BANK_TRANSFER).build()).getId();
        seeded.add(new Seeded(LocalDate.of(2026, 3, 25), true, waiterPay, "PAY-S-2"));

        Long january = payrollRepository.save(payroll("PAY-S-4", LocalDate.of(2026, 1, 10), "1500000")
                .employee(employee).paymentMethod(PayrollEntry.PaymentMethod.DIRECT_DEPOSIT).build()).getId();
        seeded.add(new Seeded(LocalDate.of(2026, 1, 10), true, january, "PAY-S-4"));

        // Not paid yet, so not an expense yet.
        payrollRepository.save(payroll("PAY-S-3", null, "800000")
                .employee(employee).status(PayrollEntry.PaymentStatus.PENDING).build());

        // Another restaurant's spending.
        expenseRepository.save(Expense.builder()
                .restaurant(otherVenue).expenseNumber("EXP-S-900").expenseDate(BUSY_DAY)
                .category(Expense.ExpenseCategory.RENT).description("March rent")
                .amount(new BigDecimal("4000000")).totalAmount(new BigDecimal("4000000")).build());
        payrollRepository.save(PayrollEntry.builder()
                .restaurant(otherVenue).payrollNumber("PAY-S-900")
                .payPeriodStart(LocalDate.of(2026, 3, 1)).payPeriodEnd(LocalDate.of(2026, 3, 31))
                .paymentDate(BUSY_DAY).payrollType(PayrollEntry.PayrollType.SALARY)
                .baseSalary(new BigDecimal("6000000")).status(PayrollEntry.PaymentStatus.PAID).build());

        seeded.stream()
                .sorted(Comparator.comparing(Seeded::date).reversed()
                        .thenComparing(Seeded::payroll)
                        .thenComparing(Seeded::id, Comparator.reverseOrder()))
                .forEach(row -> ledgerNewestFirst.add(row.number()));
    }

    private Expense.ExpenseBuilder expense(String number, String description, LocalDate date, String amount) {
        return Expense.builder()
                .restaurant(venue).expenseNumber(number).expenseDate(date).description(description)
                .category(Expense.ExpenseCategory.OTHER)
                .amount(new BigDecimal(amount)).totalAmount(new BigDecimal(amount));
    }

    private PayrollEntry.PayrollEntryBuilder payroll(String number, LocalDate paidOn, String amount) {
        return PayrollEntry.builder()
                .restaurant(venue).payrollNumber(number)
                .payPeriodStart(LocalDate.of(2026, 3, 1)).payPeriodEnd(LocalDate.of(2026, 3, 31))
                .paymentDate(paidOn).payrollType(PayrollEntry.PayrollType.SALARY)
                .baseSalary(new BigDecimal(amount)).status(PayrollEntry.PaymentStatus.PAID);
    }

    @Nested
    @DisplayName("expenses")
    class Expenses {

        // 30 x 1 000 + rent + electricity + rice, plus the three salaries that were paid.
        private static final long EXPENSES_TOTAL = 30_000L + 5_000_000L + 700_000L + 140_000L;
        private static final long PAYROLL_TOTAL = 3_000_000L + 2_000_000L + 1_500_000L;
        private static final long UNPAID_TOTAL = 5_000_000L + 700_000L;

        @Test
        @DisplayName("everything, all time: 33 expenses and 3 paid salaries, with totals for all of it")
        void everything() throws Exception {
            JsonNode page = expenses(Map.of("size", "10"));

            assertThat(page.get("totalElements").asLong()).isEqualTo(36);
            assertThat(page.get("totalPages").asInt()).isEqualTo(4);
            assertThat(page.get("content")).hasSize(10);
            // The deleted expense and the unpaid salary are in neither figure.
            assertThat(page.get("totalAmount").decimalValue()).isEqualByComparingTo(
                    BigDecimal.valueOf(EXPENSES_TOTAL + PAYROLL_TOTAL));
            assertThat(page.get("unpaidAmount").decimalValue()).isEqualByComparingTo(BigDecimal.valueOf(UNPAID_TOTAL));
        }

        @Test
        @DisplayName("paging through shows every row exactly once, salaries in their place by the day they were paid")
        void everyRowOnce() throws Exception {
            // Seven to a page puts the salary paid on the busy day behind 30 same-day expenses, in
            // the middle of a page well past the first — where a merge that only looked at each
            // page's own slice of expenses would lose it or show it twice.
            List<String> seen = new ArrayList<>();
            for (int page = 0; page < 6; page++) {
                seen.addAll(numbers(expenses(Map.of("size", "7", "page", String.valueOf(page))), "expenseNumber"));
            }

            assertThat(seen).containsExactlyElementsOf(ledgerNewestFirst);
            assertThat(seen.get(0)).isEqualTo("PAY-S-2");
            assertThat(seen.indexOf("PAY-S-1")).isEqualTo(seen.indexOf("EXP-S-001") + 1);
        }

        @Test
        @DisplayName("the totals describe the filter, not the page being looked at")
        void totalsDoNotChangeWithThePage() throws Exception {
            JsonNode first = expenses(Map.of("size", "7", "page", "0"));
            JsonNode last = expenses(Map.of("size", "7", "page", "5"));

            assertThat(last.get("content")).hasSize(1);
            assertThat(last.get("totalAmount").decimalValue()).isEqualByComparingTo(first.get("totalAmount").decimalValue());
            assertThat(last.get("unpaidAmount").decimalValue()).isEqualByComparingTo(first.get("unpaidAmount").decimalValue());
            assertThat(last.get("totalElements").asLong()).isEqualTo(36);
        }

        @Test
        @DisplayName("an expense row and a payroll row each say what they are")
        void rowShapes() throws Exception {
            JsonNode rice = expenses(Map.of("search", "EXP-S-102")).get("content").get(0);
            assertThat(rice.get("payroll").asBoolean()).isFalse();
            assertThat(rice.get("rowKey").asText()).isEqualTo("expense-" + rice.get("id").asLong());
            assertThat(rice.get("category").asText()).isEqualTo("INVENTORY");
            assertThat(rice.get("purchaseOrderId").asLong()).isEqualTo(linkedPurchaseOrderId);
            // The order's number, not just its id: that is what the screen shows and links by.
            assertThat(rice.get("purchaseOrderNumber").asText()).isEqualTo("PO-S-102");
            assertThat(rice.get("approvedBy").asText()).isEqualTo("boss");

            JsonNode rent = expenses(Map.of("search", "EXP-S-100")).get("content").get(0);
            assertThat(rent.get("purchaseOrderId").isNull()).isTrue();
            assertThat(rent.get("purchaseOrderNumber").isNull()).isTrue();

            // On a page that mixes both kinds, the number goes to the row it belongs to and no other.
            Map<String, String> numbered = new java.util.HashMap<>();
            for (JsonNode row : expenses(Map.of("size", "100")).get("content")) {
                if (!row.get("purchaseOrderNumber").isNull()) {
                    numbered.put(row.get("expenseNumber").asText(), row.get("purchaseOrderNumber").asText());
                }
            }
            assertThat(numbered).containsExactly(Map.entry("EXP-S-102", "PO-S-102"));

            JsonNode salary = expenses(Map.of("search", "PAY-S-1")).get("content").get(0);
            assertThat(salary.get("payroll").asBoolean()).isTrue();
            assertThat(salary.get("purchaseOrderNumber").isNull()).isTrue();
            assertThat(salary.get("id").isNull()).isTrue();
            assertThat(salary.get("rowKey").asText()).startsWith("payroll-");
            assertThat(salary.get("category").asText()).isEqualTo("PAYROLL");
            assertThat(salary.get("paymentStatus").asText()).isEqualTo("PAID");
            assertThat(salary.get("description").asText()).isEqualTo("Aziz Karimov (2026-02-01 — 2026-02-28)");
            assertThat(salary.get("totalAmount").decimalValue()).isEqualByComparingTo("3000000");
        }

        @Test
        @DisplayName("a category shows its expenses and no salaries; PAYROLL shows salaries and no expenses")
        void category() throws Exception {
            JsonNode rent = expenses(Map.of("category", "RENT"));
            assertThat(numbers(rent, "expenseNumber")).containsExactly("EXP-S-100");
            assertThat(rent.get("totalAmount").decimalValue()).isEqualByComparingTo("5000000");

            JsonNode payroll = expenses(Map.of("category", "PAYROLL"));
            assertThat(numbers(payroll, "expenseNumber")).containsExactly("PAY-S-2", "PAY-S-1", "PAY-S-4");
            assertThat(payroll.get("totalAmount").decimalValue()).isEqualByComparingTo(BigDecimal.valueOf(PAYROLL_TOTAL));
            assertThat(payroll.get("unpaidAmount").decimalValue()).isEqualByComparingTo("0");

            // The screen sends what its dropdown holds; a hand-written request need not shout.
            assertThat(numbers(expenses(Map.of("category", "rent")), "expenseNumber")).containsExactly("EXP-S-100");
        }

        @Test
        @DisplayName("unpaid leaves salaries out — one is only listed once it has been paid")
        void byPaymentStatus() throws Exception {
            JsonNode unpaid = expenses(Map.of("status", "UNPAID"));
            assertThat(numbers(unpaid, "expenseNumber")).containsExactly("EXP-S-100", "EXP-S-101");
            assertThat(unpaid.get("totalAmount").decimalValue()).isEqualByComparingTo(BigDecimal.valueOf(UNPAID_TOTAL));

            assertThat(expenses(Map.of("status", "PAID")).get("totalElements").asLong()).isEqualTo(31 + 3);
        }

        @Test
        @DisplayName("awaiting approval is the expenses nobody has approved, never payroll")
        void approval() throws Exception {
            assertThat(numbers(expenses(Map.of("approved", "false")), "expenseNumber")).containsExactly("EXP-S-100");
            assertThat(expenses(Map.of("approved", "true")).get("totalElements").asLong()).isEqualTo(32 + 3);
        }

        @Test
        @DisplayName("payment method narrows expenses and salaries alike")
        void paymentMethod() throws Exception {
            assertThat(numbers(expenses(Map.of("paymentMethod", "CARD")), "expenseNumber")).containsExactly("EXP-S-101");
            assertThat(numbers(expenses(Map.of("paymentMethod", "BANK_TRANSFER")), "expenseNumber"))
                    .containsExactly("PAY-S-2", "EXP-S-100");
            // Thirty supplies and the rice were cash, and so was one salary.
            assertThat(expenses(Map.of("paymentMethod", "CASH")).get("totalElements").asLong()).isEqualTo(31 + 1);
        }

        @Test
        @DisplayName("a salary falls in the period it was paid in, not the period it was earned in")
        void dateRangeUsesThePaymentDay() throws Exception {
            JsonNode march = expenses(Map.of("startDate", "2026-03-01", "endDate", "2026-03-31", "size", "100"));

            // February's salary paid on 10 March is March's cost, as it is on the dashboard and the
            // profit and loss report; January's salary and February's rice are not.
            assertThat(numbers(march, "expenseNumber"))
                    .contains("PAY-S-1", "PAY-S-2", "EXP-S-100", "EXP-S-101")
                    .doesNotContain("PAY-S-4", "EXP-S-102");
            assertThat(march.get("totalElements").asLong()).isEqualTo(32 + 2);

            assertThat(numbers(expenses(Map.of("endDate", "2026-02-28")), "expenseNumber"))
                    .containsExactly("EXP-S-102", "PAY-S-4");
            assertThat(numbers(expenses(Map.of("startDate", "2026-03-20")), "expenseNumber"))
                    .containsExactly("PAY-S-2", "EXP-S-100");
        }

        @Test
        @DisplayName("search reaches description, vendor and number — and a salary's employee")
        void search() throws Exception {
            assertThat(numbers(expenses(Map.of("search", "rent")), "expenseNumber")).containsExactly("EXP-S-100");
            assertThat(numbers(expenses(Map.of("search", "LANDLORD")), "expenseNumber")).containsExactly("EXP-S-100");
            assertThat(numbers(expenses(Map.of("search", "exp-s-10")), "expenseNumber"))
                    .containsExactly("EXP-S-100", "EXP-S-101", "EXP-S-102");
            assertThat(numbers(expenses(Map.of("search", "базар")), "expenseNumber")).containsExactly("EXP-S-102");
            assertThat(numbers(expenses(Map.of("search", "karimov")), "expenseNumber"))
                    .containsExactly("PAY-S-1", "PAY-S-4");
            assertThat(numbers(expenses(Map.of("search", "dilnoza")), "expenseNumber")).containsExactly("PAY-S-2");
            assertThat(numbers(expenses(Map.of("search", "pay-s-2")), "expenseNumber")).containsExactly("PAY-S-2");
        }

        @Test
        @DisplayName("% typed into the search box is text, not a wildcard")
        void searchIsLiteral() throws Exception {
            assertThat(numbers(expenses(Map.of("search", "50%")), "expenseNumber")).containsExactly("EXP-S-101");
            assertThat(expenses(Map.of("search", "%")).get("totalElements").asLong()).isEqualTo(1);
        }

        @Test
        @DisplayName("an oversized page is cut to the limit; a page past the end is empty but keeps its totals")
        void bounds() throws Exception {
            JsonNode huge = expenses(Map.of("size", "100000"));
            assertThat(huge.get("size").asInt()).isEqualTo(100);
            assertThat(huge.get("content")).hasSize(36);

            JsonNode beyond = expenses(Map.of("page", "50", "size", "10"));
            assertThat(beyond.get("content")).isEmpty();
            assertThat(beyond.get("totalElements").asLong()).isEqualTo(36);
            assertThat(beyond.get("totalAmount").decimalValue()).isEqualByComparingTo(
                    BigDecimal.valueOf(EXPENSES_TOTAL + PAYROLL_TOTAL));
        }

        @Test
        @DisplayName("another restaurant's spending never appears, and asking for it outright is refused")
        void tenantScoped() throws Exception {
            assertThat(numbers(expenses(Map.of("search", "-S-900")), "expenseNumber")).isEmpty();

            mvc.perform(asAdmin(get(EXPENSE_SEARCH)).param("restaurantId", String.valueOf(otherVenue.getId())))
                    .andExpect(status().isForbidden());
        }

        @Test
        @DisplayName("a category that does not exist is a 400, not an empty list")
        void unknownCategory() throws Exception {
            mvc.perform(asAdmin(get(EXPENSE_SEARCH)).param("restaurantId", String.valueOf(venue.getId()))
                    .param("category", "SNACKS")).andExpect(status().isBadRequest());
        }

        private JsonNode expenses(Map<String, String> params) throws Exception {
            return fetch(EXPENSE_SEARCH, params);
        }
    }

    // ------------------------------------------------------------------ helpers

    private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        return request.header(AUTH, token);
    }

    /** The page payload ({@code data}) of a search for this test's restaurant. */
    private JsonNode fetch(String url, Map<String, String> params) throws Exception {
        MockHttpServletRequestBuilder request = asAdmin(get(url)).param("restaurantId", String.valueOf(venue.getId()));
        params.forEach(request::param);
        String body = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return objectMapper.readTree(body).get("data");
    }

    private static List<String> numbers(JsonNode page, String field) {
        List<String> out = new ArrayList<>();
        page.get("content").forEach(row -> out.add(row.get(field).asText()));
        return out;
    }
}
