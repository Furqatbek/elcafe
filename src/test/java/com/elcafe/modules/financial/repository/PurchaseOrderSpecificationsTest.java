package com.elcafe.modules.financial.repository;

import com.elcafe.config.JpaConfig;
import com.elcafe.modules.financial.dto.PurchaseOrderFilter;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import com.elcafe.modules.inventory.entity.Supplier;
import com.elcafe.modules.restaurant.entity.Restaurant;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the filter against a real database, since a mistyped attribute only fails at query time. */
@DataJpaTest
@ActiveProfiles("test")
@Import(JpaConfig.class)
class PurchaseOrderSpecificationsTest {

    private static final Sort NEWEST_FIRST =
            Sort.by(Sort.Order.desc("orderDate"), Sort.Order.desc("id"));

    @Autowired private PurchaseOrderRepository repository;
    @Autowired private EntityManager em;

    private Restaurant restaurant;
    private Restaurant otherRestaurant;
    private Supplier metro;

    @BeforeEach
    void setUp() {
        restaurant = restaurant("Qahvoon");
        otherRestaurant = restaurant("Somewhere else");

        metro = new Supplier();
        metro.setRestaurant(restaurant);
        metro.setName("Metro");
        em.persist(metro);

        po(restaurant, "PO-001", "Metro", metro, "2026-11-01",
                PurchaseOrder.Status.RECEIVED, PurchaseOrder.PaymentStatus.PAID);
        po(restaurant, "PO-002", "Metro", metro, "2026-11-10",
                PurchaseOrder.Status.RECEIVED, PurchaseOrder.PaymentStatus.UNPAID);
        po(restaurant, "PO-003", "Bozor 50%", null, "2026-11-20",
                PurchaseOrder.Status.DRAFT, PurchaseOrder.PaymentStatus.UNPAID);
        po(restaurant, "PO-004", "Bozor 500", null, "2026-11-20",
                PurchaseOrder.Status.APPROVED, PurchaseOrder.PaymentStatus.PARTIALLY_PAID);
        po(otherRestaurant, "PO-900", "Metro", null, "2026-11-10",
                PurchaseOrder.Status.RECEIVED, PurchaseOrder.PaymentStatus.PAID);
        em.flush();
    }

    private Restaurant restaurant(String name) {
        Restaurant r = new Restaurant();
        r.setName(name);
        r.setAddress("123 Test St");
        r.setActive(true);
        em.persist(r);
        return r;
    }

    private void po(Restaurant owner, String number, String supplierName, Supplier supplier, String date,
                    PurchaseOrder.Status status, PurchaseOrder.PaymentStatus paymentStatus) {
        em.persist(PurchaseOrder.builder()
                .restaurant(owner).poNumber(number).supplierName(supplierName).supplier(supplier)
                .orderDate(LocalDate.parse(date)).status(status).paymentStatus(paymentStatus)
                .subtotal(BigDecimal.TEN).totalAmount(BigDecimal.TEN)
                .build());
    }

    private List<String> numbers(PurchaseOrderFilter filter) {
        return repository.findAll(PurchaseOrderSpecifications.matching(restaurant.getId(), filter), NEWEST_FIRST)
                .stream().map(PurchaseOrder::getPoNumber).toList();
    }

    private static PurchaseOrderFilter filter(PurchaseOrder.Status status, PurchaseOrder.PaymentStatus payment,
                                              Long supplierId, String from, String to, String search) {
        return new PurchaseOrderFilter(status, payment, supplierId,
                from != null ? LocalDate.parse(from) : null,
                to != null ? LocalDate.parse(to) : null, search);
    }

    @Test @DisplayName("no filter returns only this restaurant's orders, newest first")
    void noFilter() {
        assertThat(numbers(filter(null, null, null, null, null, null)))
                .containsExactly("PO-004", "PO-003", "PO-002", "PO-001");
        assertThat(numbers(null)).hasSize(4);
    }

    @Test @DisplayName("status and payment status filter independently and together")
    void statusFilters() {
        assertThat(numbers(filter(PurchaseOrder.Status.RECEIVED, null, null, null, null, null)))
                .containsExactly("PO-002", "PO-001");
        assertThat(numbers(filter(null, PurchaseOrder.PaymentStatus.UNPAID, null, null, null, null)))
                .containsExactly("PO-003", "PO-002");
        assertThat(numbers(filter(PurchaseOrder.Status.RECEIVED, PurchaseOrder.PaymentStatus.UNPAID,
                null, null, null, null)))
                .containsExactly("PO-002");
    }

    @Test @DisplayName("supplier filter matches linked suppliers only")
    void supplierFilter() {
        assertThat(numbers(filter(null, null, metro.getId(), null, null, null)))
                .containsExactly("PO-002", "PO-001");
    }

    @Test @DisplayName("date bounds are inclusive and each works alone")
    void dateRange() {
        assertThat(numbers(filter(null, null, null, "2026-11-10", "2026-11-20", null)))
                .containsExactly("PO-004", "PO-003", "PO-002");
        assertThat(numbers(filter(null, null, null, "2026-11-11", null, null)))
                .containsExactly("PO-004", "PO-003");
        assertThat(numbers(filter(null, null, null, null, "2026-11-01", null)))
                .containsExactly("PO-001");
    }

    @Test @DisplayName("search matches PO number or supplier name, ignoring case")
    void search() {
        assertThat(numbers(filter(null, null, null, null, null, "po-002"))).containsExactly("PO-002");
        assertThat(numbers(filter(null, null, null, null, null, "  METRO "))).containsExactly("PO-002", "PO-001");
    }

    @Test @DisplayName("a % in the search term is literal, not a wildcard")
    void searchWildcardsAreLiteral() {
        // Unescaped, "50%" would also match "Bozor 500".
        assertThat(numbers(filter(null, null, null, null, null, "50%"))).containsExactly("PO-003");
        assertThat(numbers(filter(null, null, null, null, null, "_"))).isEmpty();
    }

    @Test @DisplayName("paging reports the filtered total and walks the pages in order")
    void paging() {
        var spec = PurchaseOrderSpecifications.matching(restaurant.getId(),
                filter(null, null, null, null, null, null));

        Page<PurchaseOrder> first = repository.findAll(spec, PageRequest.of(0, 3, NEWEST_FIRST));
        Page<PurchaseOrder> second = repository.findAll(spec, PageRequest.of(1, 3, NEWEST_FIRST));

        assertThat(first.getTotalElements()).isEqualTo(4);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first.getContent()).extracting(PurchaseOrder::getPoNumber)
                .containsExactly("PO-004", "PO-003", "PO-002");
        assertThat(second.getContent()).extracting(PurchaseOrder::getPoNumber)
                .containsExactly("PO-001");
    }
}
