package com.elcafe.modules.inventory;

import com.elcafe.modules.auth.entity.User;
import com.elcafe.modules.auth.enums.UserRole;
import com.elcafe.modules.auth.repository.UserRepository;
import com.elcafe.modules.financial.repository.PurchaseOrderRepository;
import com.elcafe.modules.inventory.entity.Ingredient;
import com.elcafe.modules.inventory.entity.IngredientCategory;
import com.elcafe.modules.inventory.entity.Supplier;
import com.elcafe.modules.inventory.repository.IngredientCategoryRepository;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The ingredient endpoints, with real rows and no request-scoped session.
 *
 * <p>An ingredient's response names its restaurant, its category and its supplier, all three loaded
 * lazily, and the controller built it with no session open. Once open-in-view went off, the list
 * returned 500 as soon as a restaurant had one ingredient — which emptied the inventory screen and
 * every screen that lists ingredients — and the writes were worse: add stock, adjust stock and edit
 * did their work and then failed, so the screen reported an error for a change that had been saved.
 *
 * <p>The controller test beside this one mocks the repositories and could not see any of it. This runs
 * the whole stack and asserts the fields that sit behind the lazy associations.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
// A database of its own, unlike the other open-in-view tests, which share one. Creating an ingredient
// with opening stock issues a purchase order number, and those are unique across all restaurants
// while being counted per restaurant: in a database where another restaurant has already bought
// something this month, this one's first purchase is refused. That is a fault in the numbering, to
// be fixed there, and not what is being tested here.
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:ingredientosiv;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;"
                + "DB_CLOSE_ON_EXIT=FALSE;DATABASE_TO_UPPER=FALSE;NON_KEYWORDS=VALUE;"
                + "INIT=CREATE SCHEMA IF NOT EXISTS public",
        "management.health.redis.enabled=false",
        // The point of the test: production runs with this off.
        "spring.jpa.open-in-view=false",
})
class IngredientEndpointsWithoutOpenInViewTest {

    private static final String INGREDIENTS = "/api/v1/inventory/ingredients";

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RestaurantRepository restaurantRepository;
    @Autowired private SupplierRepository supplierRepository;
    @Autowired private IngredientCategoryRepository categoryRepository;
    @Autowired private InventoryIngredientRepository ingredientRepository;
    @Autowired private PurchaseOrderRepository purchaseOrderRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;

    private Restaurant restaurant;
    private Supplier supplier;
    private IngredientCategory grains;
    private String adminToken;
    private Long riceId;
    private Long saffronId;

    @BeforeAll
    void seed() {
        restaurant = restaurantRepository.save(
                Restaurant.builder().name("Lazy Kitchen").address("1 Test St").active(true).build());

        User admin = userRepository.save(User.builder()
                .email("lazy.kitchen@test.com").password(passwordEncoder.encode("pw"))
                .firstName("L").lastName("K").role(UserRole.ADMIN).active(true)
                .restaurantId(restaurant.getId()).build());
        adminToken = "Bearer " + jwtUtil.generateAccessToken(UserPrincipal.create(admin));

        supplier = supplierRepository.save(Supplier.builder().restaurant(restaurant).name("Chorsu Bazaar").build());
        grains = categoryRepository.save(IngredientCategory.builder().restaurant(restaurant).name("Grains").build());

        // Category and supplier record: all three lazy hops a response has to make.
        riceId = ingredientRepository.save(ingredient("Rice")
                .category(grains).supplierEntity(supplier)
                .currentStock(new BigDecimal("10")).build()).getId();
        // No category, no supplier record, only a supplier typed in by hand — and out of stock.
        saffronId = ingredientRepository.save(ingredient("Saffron")
                .supplier("Market stall").currentStock(BigDecimal.ZERO).build()).getId();
    }

    private Ingredient.IngredientBuilder ingredient(String name) {
        return Ingredient.builder()
                .restaurant(restaurant).name(name).unit("kg")
                .currentStock(new BigDecimal("10")).minimumStock(BigDecimal.ONE).reorderLevel(new BigDecimal("2"));
    }

    private Long anIngredient(String name) {
        return ingredientRepository.save(ingredient(name).category(grains).supplierEntity(supplier).build()).getId();
    }

    private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        return request.header("Authorization", adminToken);
    }

    private String restaurantParam() {
        return String.valueOf(restaurant.getId());
    }

    private String body(String name, String currentStock, String costPerUnit) {
        return "{\"restaurantId\":" + restaurant.getId() + ",\"name\":\"" + name + "\",\"unit\":\"kg\","
                + "\"categoryId\":" + grains.getId() + ",\"supplierId\":" + supplier.getId() + ","
                + "\"currentStock\":" + currentStock + ",\"minimumStock\":1,\"reorderLevel\":2"
                + (costPerUnit != null ? ",\"costPerUnit\":" + costPerUnit : "") + "}";
    }

    /**
     * What the inventory screen sends when an ingredient is edited: every field of the form except
     * the stock, which is changed by adding or adjusting it and never by an edit.
     */
    private String editBody(String name, String costPerUnit) {
        return "{\"restaurantId\":" + restaurant.getId() + ",\"name\":\"" + name + "\",\"description\":\"\","
                + "\"unit\":\"kg\",\"minimumStock\":1,\"reorderLevel\":2,\"costPerUnit\":" + costPerUnit + ","
                + "\"supplierId\":" + supplier.getId() + ",\"categoryId\":" + grains.getId() + ",\"sku\":\"\","
                + "\"active\":true,\"trackInventory\":true,\"trackExpiry\":false,"
                + "\"defaultShelfLifeDays\":null,\"expiryAlertDays\":7}";
    }

    private BigDecimal stockOf(Long ingredientId) {
        return ingredientRepository.findById(ingredientId).orElseThrow().getCurrentStock();
    }

    // ------------------------------------------------------------------ reads

    @Test
    @DisplayName("the ingredient list loads, each row naming its restaurant, category and supplier")
    void list() throws Exception {
        mvc.perform(asAdmin(get(INGREDIENTS).param("restaurantId", restaurantParam())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.name=='Rice')].restaurantName").value("Lazy Kitchen"))
                .andExpect(jsonPath("$.data[?(@.name=='Rice')].categoryName").value("Grains"))
                .andExpect(jsonPath("$.data[?(@.name=='Rice')].supplierName").value("Chorsu Bazaar"))
                .andExpect(jsonPath("$.data[?(@.name=='Rice')].supplierId").value(supplier.getId().intValue()))
                // No category and no supplier record is a normal ingredient, not an error.
                .andExpect(jsonPath("$.data[?(@.name=='Saffron')].restaurantName").value("Lazy Kitchen"))
                .andExpect(jsonPath("$.data[?(@.name=='Saffron')].categoryName").value(contains((Object) null)))
                .andExpect(jsonPath("$.data[?(@.name=='Saffron')].supplierName").value("Market stall"));
    }

    @Test
    @DisplayName("the list can be narrowed to one category")
    void listByCategory() throws Exception {
        mvc.perform(asAdmin(get(INGREDIENTS).param("restaurantId", restaurantParam())
                        .param("categoryId", grains.getId().toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].name", hasItem("Rice")))
                .andExpect(jsonPath("$.data[?(@.name=='Saffron')]").isEmpty())
                .andExpect(jsonPath("$.data[?(@.name=='Rice')].categoryName").value("Grains"));
    }

    @Test
    @DisplayName("a single ingredient loads")
    void byId() throws Exception {
        mvc.perform(asAdmin(get(INGREDIENTS + "/" + riceId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Rice"))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Kitchen"))
                .andExpect(jsonPath("$.data.categoryName").value("Grains"))
                .andExpect(jsonPath("$.data.supplierName").value("Chorsu Bazaar"));
    }

    @Test
    @DisplayName("the low-stock list and the reorder list load, and are not the same list")
    void lowStockAndReorder() throws Exception {
        // Down to its reorder level of 2, but still above its minimum of 1: time to order, not yet short.
        ingredientRepository.save(ingredient("Flour").currentStock(new BigDecimal("2")).build());

        mvc.perform(asAdmin(get(INGREDIENTS + "/low-stock").param("restaurantId", restaurantParam())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].name", hasItem("Saffron")))
                .andExpect(jsonPath("$.data[?(@.name=='Rice')]").isEmpty())
                .andExpect(jsonPath("$.data[?(@.name=='Flour')]").isEmpty())
                .andExpect(jsonPath("$.data[?(@.name=='Saffron')].restaurantName").value("Lazy Kitchen"));

        mvc.perform(asAdmin(get(INGREDIENTS + "/reorder").param("restaurantId", restaurantParam())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].name", hasItem("Saffron")))
                .andExpect(jsonPath("$.data[*].name", hasItem("Flour")))
                .andExpect(jsonPath("$.data[?(@.name=='Rice')]").isEmpty())
                .andExpect(jsonPath("$.data[?(@.name=='Flour')].restaurantName").value("Lazy Kitchen"));
    }

    @Test
    @DisplayName("another restaurant's ingredients are refused, by id and as a list")
    void anotherRestaurantsIngredientsAreRefused() throws Exception {
        Restaurant theirs = restaurantRepository.save(
                Restaurant.builder().name("Somebody Else's Kitchen").address("2 Test St").active(true).build());
        Long theirIngredient = ingredientRepository.save(Ingredient.builder()
                .restaurant(theirs).name("Their truffle").unit("kg")
                .currentStock(BigDecimal.ONE).minimumStock(BigDecimal.ONE).reorderLevel(BigDecimal.ONE)
                .build()).getId();

        // By id it does not exist as far as this user is concerned; asking for their list outright is refused.
        mvc.perform(asAdmin(get(INGREDIENTS + "/" + theirIngredient)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.data").doesNotExist());
        mvc.perform(asAdmin(get(INGREDIENTS).param("restaurantId", theirs.getId().toString())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    // ------------------------------------------------------------------ writes

    @Test
    @DisplayName("a new ingredient comes back whole")
    void create() throws Exception {
        mvc.perform(asAdmin(post(INGREDIENTS)).contentType(MediaType.APPLICATION_JSON)
                        .content(body("Barley", "0", null)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value("Barley"))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Kitchen"))
                .andExpect(jsonPath("$.data.categoryName").value("Grains"))
                .andExpect(jsonPath("$.data.supplierName").value("Chorsu Bazaar"));
    }

    @Test
    @DisplayName("a new ingredient entered with stock and a cost is bought in, and comes back with that stock")
    void createWithOpeningStock() throws Exception {
        long ordersBefore = purchaseOrderRepository.findByRestaurant_Id(restaurant.getId()).size();

        mvc.perform(asAdmin(post(INGREDIENTS)).contentType(MediaType.APPLICATION_JSON)
                        .content(body("Lentils", "5", "9000")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value("Lentils"))
                .andExpect(jsonPath("$.data.currentStock").value(5.0))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Kitchen"));

        // The opening stock goes through a purchase order, so the books show what it cost.
        assertThat(purchaseOrderRepository.findByRestaurant_Id(restaurant.getId())).hasSize((int) ordersBefore + 1);
    }

    @Test
    @DisplayName("editing an ingredient answers with the edited ingredient, not a 500 after the fact")
    void update() throws Exception {
        Long id = anIngredient("Oats");

        mvc.perform(asAdmin(put(INGREDIENTS + "/" + id)).contentType(MediaType.APPLICATION_JSON)
                        .content(editBody("Rolled oats", "7000")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Rolled oats"))
                .andExpect(jsonPath("$.data.costPerUnit").value(7000))
                .andExpect(jsonPath("$.data.currentStock").value(10.0))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Kitchen"))
                .andExpect(jsonPath("$.data.categoryName").value("Grains"))
                .andExpect(jsonPath("$.data.supplierName").value("Chorsu Bazaar"));

        assertThat(ingredientRepository.findById(id).orElseThrow().getName()).isEqualTo("Rolled oats");
        assertThat(stockOf(id)).isEqualByComparingTo("10");
    }

    @Test
    @DisplayName("an edit does not have to carry the stock, but a new ingredient still does")
    void onlyCreatingNeedsTheStock() throws Exception {
        // The same fields the edit above sends, as a create: no stock, so it is turned away.
        mvc.perform(asAdmin(post(INGREDIENTS)).contentType(MediaType.APPLICATION_JSON)
                        .content(editBody("Quinoa", "7000")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.currentStock").value("Current stock is required"));
        assertThat(ingredientRepository.findByRestaurant_IdAndName(restaurant.getId(), "Quinoa")).isEmpty();

        // Optional on an edit is not the same as unchecked: a stock that is sent still has to make sense.
        Long id = anIngredient("Buckwheat");
        mvc.perform(asAdmin(put(INGREDIENTS + "/" + id)).contentType(MediaType.APPLICATION_JSON)
                        .content(body("Buckwheat", "-1", "7000")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.currentStock").value("Current stock must be zero or positive"));
    }

    @Test
    @DisplayName("adding stock answers with the new stock — an error here invites adding it twice")
    void addStock() throws Exception {
        Long id = anIngredient("Millet");

        mvc.perform(asAdmin(post(INGREDIENTS + "/" + id + "/add-stock")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quantity\":4,\"notes\":\"delivery\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentStock").value(14.0))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Kitchen"))
                .andExpect(jsonPath("$.data.categoryName").value("Grains"));

        assertThat(stockOf(id)).isEqualByComparingTo("14");
    }

    @Test
    @DisplayName("adjusting stock answers with the adjusted stock")
    void adjustStock() throws Exception {
        Long id = anIngredient("Rye");

        mvc.perform(asAdmin(post(INGREDIENTS + "/" + id + "/adjust-stock")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newQuantity\":7.5,\"notes\":\"stock count\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentStock").value(7.5))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Kitchen"));

        assertThat(stockOf(id)).isEqualByComparingTo("7.5");
    }

    @Test
    @DisplayName("an ingredient's stock movements load")
    void transactions() throws Exception {
        Long id = anIngredient("Spelt");
        mvc.perform(asAdmin(post(INGREDIENTS + "/" + id + "/add-stock")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"quantity\":3,\"notes\":\"delivery\"}"));

        mvc.perform(asAdmin(get(INGREDIENTS + "/" + id + "/transactions")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].quantity").value(3.0));
    }

    @Test
    @DisplayName("stock reconciliation loads, for one ingredient and for the restaurant")
    void reconcile() throws Exception {
        mvc.perform(asAdmin(get(INGREDIENTS + "/" + riceId + "/reconcile")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ingredientId").value(riceId.intValue()));

        mvc.perform(asAdmin(get(INGREDIENTS + "/reconcile").param("restaurantId", restaurantParam())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    @DisplayName("an ingredient can be deleted")
    void remove() throws Exception {
        Long id = anIngredient("Sorghum");

        mvc.perform(asAdmin(delete(INGREDIENTS + "/" + id)))
                .andExpect(status().isOk());

        assertThat(ingredientRepository.findById(id)).isEmpty();
        // The two the other tests read are still there.
        mvc.perform(asAdmin(get(INGREDIENTS).param("restaurantId", restaurantParam())))
                .andExpect(jsonPath("$.data[*].id", hasItem(saffronId.intValue())))
                .andExpect(jsonPath("$.data[*].name", containsInAnyOrder(
                        ingredientRepository.findByRestaurant_Id(restaurant.getId()).stream()
                                .map(Ingredient::getName).toArray())));
    }
}
