package com.elcafe.modules.inventory;

import com.elcafe.modules.auth.entity.User;
import com.elcafe.modules.auth.enums.UserRole;
import com.elcafe.modules.auth.repository.UserRepository;
import com.elcafe.modules.inventory.entity.Supplier;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The supplier reads, with real rows and no request-scoped session.
 *
 * <p>A supplier's response names its restaurant, which is loaded lazily. The service mapped it with
 * no transaction open, so once open-in-view went off every read returned 500 — the suppliers screen
 * was empty, and so was every supplier dropdown that is filled from it, the purchase orders screen's
 * among them. Same failure, and the same blind spot in the mocked tests, as
 * {@code FinanceEndpointsWithoutOpenInViewTest} describes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
// The same properties as the finance tests, so the three classes share one application context.
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:financeosiv;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;"
                + "DB_CLOSE_ON_EXIT=FALSE;DATABASE_TO_UPPER=FALSE;NON_KEYWORDS=VALUE;"
                + "INIT=CREATE SCHEMA IF NOT EXISTS public",
        "management.health.redis.enabled=false",
        // The point of the test: production runs with this off.
        "spring.jpa.open-in-view=false",
})
class SupplierEndpointsWithoutOpenInViewTest {

    private static final String SUPPLIERS = "/api/v1/inventory/suppliers";

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RestaurantRepository restaurantRepository;
    @Autowired private SupplierRepository supplierRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;

    private Restaurant restaurant;
    private String adminToken;
    private Long retiredSupplierId;

    @BeforeAll
    void seed() {
        restaurant = restaurantRepository.save(
                Restaurant.builder().name("Lazy Suppliers").address("1 Test St").active(true).build());

        User admin = userRepository.save(User.builder()
                .email("lazy.suppliers@test.com").password(passwordEncoder.encode("pw"))
                .firstName("L").lastName("S").role(UserRole.ADMIN).active(true)
                .restaurantId(restaurant.getId()).build());
        adminToken = "Bearer " + jwtUtil.generateAccessToken(UserPrincipal.create(admin));

        supplierRepository.save(Supplier.builder().restaurant(restaurant).name("Chorsu Bazaar").build());
        retiredSupplierId = supplierRepository.save(
                Supplier.builder().restaurant(restaurant).name("Old Bazaar").active(false).build()).getId();
    }

    @Test
    @DisplayName("the supplier list loads, retired suppliers included, each naming its restaurant")
    void listsEverySupplier() throws Exception {
        mvc.perform(get(SUPPLIERS).header("Authorization", adminToken)
                        .param("restaurantId", restaurant.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].name", contains("Chorsu Bazaar", "Old Bazaar")))
                .andExpect(jsonPath("$.data[*].active", contains(true, false)))
                // The lazy hop that used to fail.
                .andExpect(jsonPath("$.data[*].restaurantName", contains("Lazy Suppliers", "Lazy Suppliers")));
    }

    @Test
    @DisplayName("the active-only list loads too, and leaves the retired supplier out")
    void listsActiveSuppliers() throws Exception {
        mvc.perform(get(SUPPLIERS).header("Authorization", adminToken)
                        .param("restaurantId", restaurant.getId().toString())
                        .param("activeOnly", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].name", contains("Chorsu Bazaar")))
                .andExpect(jsonPath("$.data[0].restaurantName").value("Lazy Suppliers"));
    }

    @Test
    @DisplayName("a single supplier loads")
    void readsOneSupplier() throws Exception {
        mvc.perform(get(SUPPLIERS + "/" + retiredSupplierId).header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Old Bazaar"))
                .andExpect(jsonPath("$.data.restaurantName").value("Lazy Suppliers"));
    }
}
