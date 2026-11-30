package com.elcafe.modules.pricing;

import com.elcafe.modules.auth.entity.User;
import com.elcafe.modules.auth.enums.UserRole;
import com.elcafe.modules.auth.repository.UserRepository;
import com.elcafe.modules.menu.entity.Category;
import com.elcafe.modules.menu.entity.Ingredient;
import com.elcafe.modules.menu.entity.Product;
import com.elcafe.modules.menu.entity.ProductIngredient;
import com.elcafe.modules.menu.repository.CategoryRepository;
import com.elcafe.modules.menu.repository.IngredientRepository;
import com.elcafe.modules.menu.repository.ProductRepository;
import com.elcafe.modules.order.entity.Order;
import com.elcafe.modules.order.entity.OrderItem;
import com.elcafe.modules.order.enums.OrderSource;
import com.elcafe.modules.order.enums.OrderStatus;
import com.elcafe.modules.order.enums.OrderType;
import com.elcafe.modules.order.repository.OrderRepository;
import com.elcafe.modules.restaurant.entity.Restaurant;
import com.elcafe.modules.restaurant.repository.RestaurantRepository;
import com.elcafe.security.JwtUtil;
import com.elcafe.security.UserPrincipal;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The pricing screen's endpoints, with a real menu and real sales and no request-scoped session.
 *
 * <p>The pricing service reads a product's category and its recipe, both loaded lazily, and did so
 * with no transaction open. Once open-in-view went off, the profitability list and the analytics
 * summary returned 500 for any restaurant with a product on its menu, and the screen showed nothing.
 * There was no test of this service at all.
 *
 * <p>The numbers are asserted as well as the status: a pricing screen that loads the wrong figures
 * is no better than one that does not load.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
// The same properties as the finance and inventory tests, so these classes share one application context.
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:financeosiv;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;"
                + "DB_CLOSE_ON_EXIT=FALSE;DATABASE_TO_UPPER=FALSE;NON_KEYWORDS=VALUE;"
                + "INIT=CREATE SCHEMA IF NOT EXISTS public",
        "management.health.redis.enabled=false",
        // The point of the test: production runs with this off.
        "spring.jpa.open-in-view=false",
})
class PricingEndpointsWithoutOpenInViewTest {

    private static final String PRICING = "/api/v1/pricing";

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RestaurantRepository restaurantRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private IngredientRepository ingredientRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;

    private Restaurant restaurant;
    private String adminToken;
    private Long plovId;

    @BeforeAll
    void seed() {
        restaurant = restaurantRepository.save(
                Restaurant.builder().name("Lazy Pricing").address("1 Test St").active(true).build());
        adminToken = adminOf(restaurant, "lazy.pricing@test.com");

        Category mains = categoryRepository.save(Category.builder().restaurant(restaurant).name("Mains").build());
        Category drinks = categoryRepository.save(Category.builder().restaurant(restaurant).name("Drinks").build());

        // A recipe line points at the menu's own ingredient table, where names are unique across venues.
        Ingredient rice = ingredientRepository.save(Ingredient.builder()
                .name("Rice (lazy pricing)").unit("kg").costPerUnit(new BigDecimal("14000")).build());

        // Plov has a recipe — a lazy collection the profitability figures read — and a stated cost.
        Product plov = Product.builder()
                .category(mains).name("Plov").price(new BigDecimal("40000")).costPrice(new BigDecimal("22000"))
                .ingredients(new ArrayList<>()).build();
        plov.getIngredients().add(ProductIngredient.builder()
                .product(plov).ingredient(rice).quantity(new BigDecimal("0.2")).unit("kg").build());
        plovId = productRepository.save(plov).getId();

        Long teaId = productRepository.save(Product.builder()
                .category(drinks).name("Tea").price(new BigDecimal("5000")).costPrice(new BigDecimal("1000"))
                .build()).getId();
        // No cost entered: counted on the menu, left out of anything that needs a margin.
        productRepository.save(Product.builder().category(mains).name("Bread").price(new BigDecimal("3000")).build());

        // Three plov and two teas sold; a cancelled order that must not count.
        order("PRICE-1", OrderStatus.COMPLETED, new BigDecimal("130000"),
                item(plovId, "Plov", 3, "40000"), item(teaId, "Tea", 2, "5000"));
        order("PRICE-2", OrderStatus.CANCELLED, new BigDecimal("400000"), item(plovId, "Plov", 10, "40000"));
    }

    private String adminOf(Restaurant venue, String email) {
        User admin = userRepository.save(User.builder()
                .email(email).password(passwordEncoder.encode("pw"))
                .firstName("L").lastName("P").role(UserRole.ADMIN).active(true)
                .restaurantId(venue.getId()).build());
        return "Bearer " + jwtUtil.generateAccessToken(UserPrincipal.create(admin));
    }

    private OrderItem item(Long productId, String name, int quantity, String unitPrice) {
        BigDecimal price = new BigDecimal(unitPrice);
        return OrderItem.builder()
                .productId(productId).productName(name).quantity(quantity)
                .unitPrice(price).totalPrice(price.multiply(BigDecimal.valueOf(quantity))).build();
    }

    private void order(String number, OrderStatus status, BigDecimal total, OrderItem... items) {
        Order order = Order.builder()
                .orderNumber(number).restaurant(restaurant).status(status)
                .orderType(OrderType.DINE_IN).orderSource(OrderSource.WAITER)
                .subtotal(total).deliveryFee(BigDecimal.ZERO).tax(BigDecimal.ZERO).discount(BigDecimal.ZERO)
                .total(total).items(new ArrayList<>()).build();
        for (OrderItem item : items) {
            order.addItem(item);
        }
        orderRepository.save(order);
    }

    private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        return request.header("Authorization", adminToken);
    }

    /** Yesterday to today: wide enough for the sales just seeded, whatever the hour the test runs at. */
    private MockHttpServletRequestBuilder overTheSeededSales(MockHttpServletRequestBuilder request) {
        return asAdmin(request)
                .param("startDate", LocalDate.now().minusDays(1).toString())
                .param("endDate", LocalDate.now().toString());
    }

    @Test
    @DisplayName("the profitability list loads, best earner first, with each product's category, recipe cost and sales")
    void profitabilityList() throws Exception {
        mvc.perform(overTheSeededSales(get(PRICING + "/profitability/" + restaurant.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].productName", contains("Plov", "Tea", "Bread")))
                .andExpect(jsonPath("$.data[0].categoryName").value("Mains"))
                // 0.2 kg of rice at 14 000: read from the recipe, a lazy collection.
                .andExpect(jsonPath("$.data[0].ingredientCost").value(2800.0))
                .andExpect(jsonPath("$.data[0].costPrice").value(22000))
                .andExpect(jsonPath("$.data[0].grossMargin").value(18000))
                .andExpect(jsonPath("$.data[0].unitsSold").value(3))
                .andExpect(jsonPath("$.data[0].totalRevenue").value(120000))
                .andExpect(jsonPath("$.data[0].totalProfit").value(54000))
                .andExpect(jsonPath("$.data[1].categoryName").value("Drinks"))
                .andExpect(jsonPath("$.data[1].unitsSold").value(2))
                .andExpect(jsonPath("$.data[1].totalProfit").value(8000))
                .andExpect(jsonPath("$.data[2].unitsSold").value(0))
                // Each product is placed against the menu's averages: 2.5 units sold per selling
                // product, and a 62.5% margin across the two products with a cost (45% and 80%).
                .andExpect(jsonPath("$.data[0].menuClass").value("PLOW_HORSE")) // sells, below-average margin
                .andExpect(jsonPath("$.data[1].menuClass").value("STAR"))       // sells, above-average margin
                .andExpect(jsonPath("$.data[2].menuClass").value("PUZZLE"));    // all margin, no sales
    }

    @Test
    @DisplayName("one product's profitability loads")
    void productProfitability() throws Exception {
        mvc.perform(overTheSeededSales(get(PRICING + "/profitability/" + restaurant.getId() + "/product/" + plovId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.productName").value("Plov"))
                .andExpect(jsonPath("$.data.categoryName").value("Mains"))
                .andExpect(jsonPath("$.data.ingredientCost").value(2800.0))
                .andExpect(jsonPath("$.data.unitsSold").value(3))
                .andExpect(jsonPath("$.data.totalProfit").value(54000))
                .andExpect(jsonPath("$.data.menuClass").value("PLOW_HORSE"));
    }

    @Test
    @DisplayName("the analytics summary loads, with the menu counted and the sales broken down by category")
    void analytics() throws Exception {
        mvc.perform(overTheSeededSales(get(PRICING + "/analytics/" + restaurant.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalProducts").value(3))
                .andExpect(jsonPath("$.data.productsWithCostData").value(2))
                .andExpect(jsonPath("$.data.totalRevenue").value(130000))
                // 3 plov at 22 000 and 2 teas at 1 000.
                .andExpect(jsonPath("$.data.totalCost").value(68000))
                .andExpect(jsonPath("$.data.totalProfit").value(62000))
                .andExpect(jsonPath("$.data.categoryPricing[*].categoryName", contains("Mains", "Drinks")))
                .andExpect(jsonPath("$.data.categoryPricing[0].productCount").value(2))
                .andExpect(jsonPath("$.data.categoryPricing[0].totalRevenue").value(120000))
                .andExpect(jsonPath("$.data.categoryPricing[1].totalRevenue").value(10000))
                .andExpect(jsonPath("$.data.totalRecommendations").value(2));
    }

    @Test
    @DisplayName("the recommendations load for every product with a cost, each naming its category")
    void recommendations() throws Exception {
        mvc.perform(asAdmin(get(PRICING + "/recommendations/" + restaurant.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].productName", containsInAnyOrder("Plov", "Tea")))
                .andExpect(jsonPath("$.data[?(@.productName=='Plov')].categoryName").value("Mains"))
                .andExpect(jsonPath("$.data[?(@.productName=='Tea')].categoryName").value("Drinks"))
                .andExpect(jsonPath("$.data[?(@.productName=='Plov')].currentCostPrice").value(22000.0))
                // A recipe on file raises the confidence in the figure: 50 + 20 for a cost + 15 for a recipe
                // + 10 for having sold at all.
                .andExpect(jsonPath("$.data[?(@.productName=='Plov')].confidenceScore").value(95))
                .andExpect(jsonPath("$.data[?(@.productName=='Tea')].confidenceScore").value(80));
    }

    @Test
    @DisplayName("a longer menu does not mean reading the period's orders again for every product on it")
    void profitabilityListDoesNotQueryPerProduct() throws Exception {
        // Its own venue, so the menu can grow without disturbing the figures asserted above.
        Restaurant venue = restaurantRepository.save(
                Restaurant.builder().name("Long Menu").address("2 Test St").active(true).build());
        String token = adminOf(venue, "long.menu@test.com");
        Category sides = categoryRepository.save(Category.builder().restaurant(venue).name("Sides").build());
        addProducts(sides, "Starter", 5);

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            long withFive = statementsForTheList(statistics, venue, token);
            addProducts(sides, "Side", 30);
            long withThirtyFive = statementsForTheList(statistics, venue, token);

            // The list used to read every order of the period, and the whole menu, once per product:
            // thirty more products cost about a hundred and fifty more queries. What may still grow
            // is the loading of the new products' own rows, in batches.
            assertThat(withThirtyFive - withFive)
                    .as("extra queries for 30 more products (%d with 5, %d with 35)", withFive, withThirtyFive)
                    .isLessThan(10);
        } finally {
            statistics.setStatisticsEnabled(wasEnabled);
        }
    }

    private void addProducts(Category category, String name, int count) {
        for (int i = 0; i < count; i++) {
            productRepository.save(Product.builder().category(category).name(name + " " + i)
                    .price(new BigDecimal("10000")).costPrice(new BigDecimal("6000")).build());
        }
    }

    private long statementsForTheList(Statistics statistics, Restaurant venue, String token) throws Exception {
        statistics.clear();
        mvc.perform(get(PRICING + "/profitability/" + venue.getId()).header("Authorization", token))
                .andExpect(status().isOk());
        return statistics.getPrepareStatementCount();
    }

    @Test
    @DisplayName("another restaurant's product cannot be read by naming one's own restaurant in the address")
    void anotherRestaurantsProductIsNotAnswered() throws Exception {
        Restaurant theirs = restaurantRepository.save(
                Restaurant.builder().name("Somebody Else").address("3 Test St").active(true).build());
        Category theirMenu = categoryRepository.save(Category.builder().restaurant(theirs).name("Their mains").build());
        Long theirProduct = productRepository.save(Product.builder()
                .category(theirMenu).name("Their plov").price(new BigDecimal("50000"))
                .costPrice(new BigDecimal("20000")).build()).getId();

        // Our own restaurant in the path — which we may see — and their product's id after it.
        mvc.perform(asAdmin(get(PRICING + "/profitability/" + restaurant.getId() + "/product/" + theirProduct)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.data").doesNotExist());
    }
}
