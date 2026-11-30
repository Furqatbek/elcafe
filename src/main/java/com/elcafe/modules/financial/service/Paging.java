package com.elcafe.modules.financial.service;

/**
 * Keeps a paging request within what one screen can use.
 *
 * <p>The size is capped rather than trusted. These lists were paged because loading every row at
 * once stopped being reasonable, and {@code size=100000} would be the same request by another name.
 * An out-of-range value is brought into range instead of refused: the response says which size was
 * used, and a caller asking for too much is better served by a full page than by an error.
 */
final class Paging {

    static final int MAX_SIZE = 100;

    private Paging() {
    }

    static int page(int requested) {
        return Math.max(requested, 0);
    }

    static int size(int requested) {
        return Math.min(Math.max(requested, 1), MAX_SIZE);
    }
}
