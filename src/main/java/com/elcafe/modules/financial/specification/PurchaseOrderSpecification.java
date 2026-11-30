package com.elcafe.modules.financial.specification;

import com.elcafe.modules.financial.dto.PurchaseOrderFilter;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class PurchaseOrderSpecification {

    private PurchaseOrderSpecification() {
    }

    /**
     * The purchase orders of one restaurant that satisfy a filter.
     *
     * <p>The restaurant is not optional and is not left to the tenant filter alone: that filter is
     * only switched on in enforce mode, and a search that forgot its restaurant would otherwise
     * return every venue's purchasing to whoever asked.
     */
    public static Specification<PurchaseOrder> matching(PurchaseOrderFilter filter) {
        Objects.requireNonNull(filter.restaurantId(), "A purchase order search needs a restaurant");

        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("restaurant").get("id"), filter.restaurantId()));

            if (filter.status() != null) {
                predicates.add(cb.equal(root.get("status"), filter.status()));
            }
            if (filter.paymentStatus() != null) {
                predicates.add(cb.equal(root.get("paymentStatus"), filter.paymentStatus()));
            }
            if (filter.supplierId() != null) {
                predicates.add(cb.equal(root.get("supplier").get("id"), filter.supplierId()));
            }
            if (filter.startDate() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("orderDate"), filter.startDate()));
            }
            if (filter.endDate() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("orderDate"), filter.endDate()));
            }

            String pattern = LikePatterns.contains(filter.search());
            if (pattern != null) {
                predicates.add(cb.or(
                        LikePatterns.matches(cb, root.get("poNumber"), pattern),
                        LikePatterns.matches(cb, root.get("supplierName"), pattern)));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
