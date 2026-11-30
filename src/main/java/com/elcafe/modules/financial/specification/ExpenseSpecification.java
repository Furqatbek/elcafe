package com.elcafe.modules.financial.specification;

import com.elcafe.modules.financial.dto.ExpenseLedgerFilter;
import com.elcafe.modules.financial.entity.Expense;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class ExpenseSpecification {

    private ExpenseSpecification() {
    }

    /**
     * The expenses of one restaurant that satisfy a filter. Soft-deleted rows never appear: the entity
     * carries that restriction itself.
     *
     * <p>As with purchase orders, the restaurant is required here rather than left to the tenant
     * filter, which is only on in enforce mode.
     */
    public static Specification<Expense> matching(ExpenseLedgerFilter filter) {
        Objects.requireNonNull(filter.restaurantId(), "An expense search needs a restaurant");

        return (root, query, cb) -> {
            if (!filter.admitsExpenses()) {
                return cb.disjunction();
            }

            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("restaurant").get("id"), filter.restaurantId()));

            if (filter.expenseCategory() != null) {
                predicates.add(cb.equal(root.get("category"), filter.expenseCategory()));
            }
            if (filter.status() != null) {
                predicates.add(cb.equal(root.get("paymentStatus"), filter.status()));
            }
            if (filter.paymentMethod() != null) {
                predicates.add(cb.equal(root.get("paymentMethod"), filter.paymentMethod()));
            }
            if (filter.approved() != null) {
                predicates.add(filter.approved()
                        ? cb.isNotNull(root.get("approvedBy"))
                        : cb.isNull(root.get("approvedBy")));
            }
            if (filter.startDate() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("expenseDate"), filter.startDate()));
            }
            if (filter.endDate() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("expenseDate"), filter.endDate()));
            }

            String pattern = LikePatterns.contains(filter.search());
            if (pattern != null) {
                predicates.add(cb.or(
                        LikePatterns.matches(cb, root.get("description"), pattern),
                        LikePatterns.matches(cb, root.get("vendor"), pattern),
                        LikePatterns.matches(cb, root.get("expenseNumber"), pattern)));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
