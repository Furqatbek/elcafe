package com.elcafe.modules.financial.repository;

import com.elcafe.modules.financial.dto.PurchaseOrderFilter;
import com.elcafe.modules.financial.entity.PurchaseOrder;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;

/** Builds the WHERE clause for a filtered purchase order listing. */
public final class PurchaseOrderSpecifications {

    private PurchaseOrderSpecifications() {
    }

    public static Specification<PurchaseOrder> matching(Long restaurantId, PurchaseOrderFilter filter) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("restaurant").get("id"), restaurantId));

            if (filter != null) {
                if (filter.status() != null) {
                    predicates.add(cb.equal(root.get("status"), filter.status()));
                }
                if (filter.paymentStatus() != null) {
                    predicates.add(cb.equal(root.get("paymentStatus"), filter.paymentStatus()));
                }
                if (filter.supplierId() != null) {
                    predicates.add(cb.equal(root.get("supplier").get("id"), filter.supplierId()));
                }
                if (filter.from() != null) {
                    predicates.add(cb.greaterThanOrEqualTo(root.get("orderDate"), filter.from()));
                }
                if (filter.to() != null) {
                    predicates.add(cb.lessThanOrEqualTo(root.get("orderDate"), filter.to()));
                }
                if (filter.search() != null && !filter.search().isBlank()) {
                    String pattern = "%" + escapeLike(filter.search().trim().toLowerCase()) + "%";
                    predicates.add(cb.or(
                            cb.like(cb.lower(root.get("poNumber")), pattern, '\\'),
                            cb.like(cb.lower(root.get("supplierName")), pattern, '\\')));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * Makes the search term literal. Without this a search for "50%" or "a_b"
     * would be read as a pattern and match far more than was typed.
     */
    static String escapeLike(String term) {
        return term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
