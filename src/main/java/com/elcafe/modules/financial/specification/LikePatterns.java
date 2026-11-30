package com.elcafe.modules.financial.specification;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;

import java.util.Locale;

/**
 * "Contains this text, whatever its case" for the finance search boxes.
 *
 * <p>The escaping is the part worth having in one place. A search box is typed into by people, and
 * {@code %} and {@code _} mean something to LIKE: without escaping, searching for "100%" matches
 * every row that contains "100", and "_" on its own matches everything.
 */
final class LikePatterns {

    private static final char ESCAPE = '\\';

    private LikePatterns() {
    }

    /** The pattern for "contains {@code raw}", or null when there is nothing to search for. */
    static String contains(String raw) {
        if (raw == null) {
            return null;
        }
        String needle = raw.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            return null;
        }
        return "%" + needle
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_") + "%";
    }

    static Predicate matches(CriteriaBuilder cb, Expression<String> column, String pattern) {
        return cb.like(cb.lower(column), pattern, ESCAPE);
    }
}
