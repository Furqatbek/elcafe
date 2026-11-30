package com.elcafe.modules.financial.specification;

import com.elcafe.config.JpaConfig;
import com.elcafe.modules.financial.dto.ExpenseLedgerFilter;
import com.elcafe.modules.financial.dto.PurchaseOrderFilter;
import com.elcafe.modules.financial.entity.Expense;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import com.elcafe.modules.financial.repository.ExpenseRepository;
import com.elcafe.modules.financial.repository.PurchaseOrderRepository;
import com.elcafe.modules.restaurant.entity.Restaurant;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The finance searches scope themselves to one restaurant, without help.
 *
 * <p>Through the API a second mechanism — the tenant filter — also hides other restaurants' rows, so
 * a search that forgot its restaurant would still look right in any test that goes through a logged-in
 * user. That filter is only switched on in enforce mode, though, and here it is not on at all: nothing
 * stands between these queries and every venue's purchasing except the specification itself.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(JpaConfig.class)
class FinanceSpecificationScopeTest {

    @Autowired private PurchaseOrderRepository purchaseOrderRepository;
    @Autowired private ExpenseRepository expenseRepository;
    @Autowired private EntityManager em;

    private Restaurant mine;
    private Restaurant theirs;

    @BeforeEach
    void setUp() {
        mine = restaurant("Mine");
        theirs = restaurant("Theirs");

        for (Restaurant restaurant : new Restaurant[]{mine, theirs}) {
            em.persist(PurchaseOrder.builder()
                    .restaurant(restaurant).poNumber("PO-" + restaurant.getName()).supplierName("Chorsu Bazaar")
                    .orderDate(LocalDate.of(2026, 3, 10)).build());
            em.persist(Expense.builder()
                    .restaurant(restaurant).expenseNumber("EXP-" + restaurant.getName())
                    .expenseDate(LocalDate.of(2026, 3, 10)).category(Expense.ExpenseCategory.RENT)
                    .description("March rent").amount(new BigDecimal("1000")).totalAmount(new BigDecimal("1000"))
                    .build());
        }
        em.flush();
        em.clear();
    }

    private Restaurant restaurant(String name) {
        Restaurant restaurant = new Restaurant();
        restaurant.setName(name);
        restaurant.setAddress("1 Test St");
        restaurant.setActive(true);
        em.persist(restaurant);
        return restaurant;
    }

    @Test
    @DisplayName("a purchase order search returns its own restaurant's orders and nobody else's")
    void purchaseOrdersAreScoped() {
        PurchaseOrderFilter filter = new PurchaseOrderFilter(mine.getId(), "chorsu", null, null, null, null, null);

        assertThat(purchaseOrderRepository.findAll(PurchaseOrderSpecification.matching(filter)))
                .extracting(PurchaseOrder::getPoNumber)
                .containsExactly("PO-Mine");
    }

    @Test
    @DisplayName("an expense search returns its own restaurant's expenses and nobody else's")
    void expensesAreScoped() {
        ExpenseLedgerFilter filter = new ExpenseLedgerFilter(mine.getId(), "rent", null, null, null, null, null, null);

        assertThat(expenseRepository.findAll(ExpenseSpecification.matching(filter)))
                .extracting(Expense::getExpenseNumber)
                .containsExactly("EXP-Mine");
    }

    @Test
    @DisplayName("a search with no restaurant is refused rather than answered for every restaurant")
    void aSearchNeedsARestaurant() {
        assertThatThrownBy(() -> PurchaseOrderSpecification.matching(
                new PurchaseOrderFilter(null, null, null, null, null, null, null)))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("restaurant");

        assertThatThrownBy(() -> ExpenseSpecification.matching(
                new ExpenseLedgerFilter(null, null, null, null, null, null, null, null)))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("restaurant");
    }

    @Test
    @DisplayName("purchase order numbers are looked up for one restaurant, whatever ids are asked for")
    void orderNumbersAreScoped() {
        Long myOrder = orderId("PO-Mine");
        Long theirOrder = orderId("PO-Theirs");

        // An expense row carrying the id of another restaurant's order must not be told its number.
        assertThat(purchaseOrderRepository.findNumbersByRestaurantAndIdIn(mine.getId(), List.of(myOrder, theirOrder)))
                .singleElement()
                .satisfies(pair -> {
                    assertThat(pair[0]).isEqualTo(myOrder);
                    assertThat(pair[1]).isEqualTo("PO-Mine");
                });
    }

    private Long orderId(String poNumber) {
        return em.createQuery("SELECT po.id FROM FinancialPurchaseOrder po WHERE po.poNumber = :number", Long.class)
                .setParameter("number", poNumber)
                .getSingleResult();
    }

    @Test
    @DisplayName("asking for payroll alone matches no expense at all")
    void payrollCategoryExcludesEveryExpense() {
        ExpenseLedgerFilter filter = new ExpenseLedgerFilter(
                mine.getId(), null, ExpenseLedgerFilter.PAYROLL, null, null, null, null, null);

        assertThat(expenseRepository.findAll(ExpenseSpecification.matching(filter))).isEmpty();
    }
}
