package com.elcafe.modules.financial.service;

import com.elcafe.modules.financial.service.ExpenseQueryService.LedgerEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The page of "expenses and paid salaries together" is built without reading all the expenses: only
 * the newest {@code offset + size} of them, merged with the payroll. This checks that shortcut
 * against the slow, obviously-right answer — sort everything, cut out the page — for a great many
 * arrangements, because the ways it could be wrong are all off-by-one and none of them shows on a
 * list that fits on a single page.
 */
class ExpenseLedgerPagingTest {

    private static final LocalDate START = LocalDate.of(2026, 3, 1);

    @Test
    @DisplayName("every page, for many random ledgers, equals the page cut from the fully merged list")
    void shortcutMatchesFullMerge() {
        Random random = new Random(20261130);

        for (int round = 0; round < 400; round++) {
            // Few distinct days on purpose: ties are where ordering goes wrong.
            int days = 1 + random.nextInt(6);
            List<LedgerEntry> expenses = entries(random, random.nextInt(60), days, false);
            List<LedgerEntry> payroll = entries(random, random.nextInt(8), days, true);

            List<LedgerEntry> everything = new ArrayList<>(expenses);
            everything.addAll(payroll);
            everything.sort(ExpenseQueryService.NEWEST_FIRST);

            // What the database hands back when asked for the newest expenses first.
            List<LedgerEntry> expensesNewestFirst = new ArrayList<>(expenses);
            expensesNewestFirst.sort(ExpenseQueryService.NEWEST_FIRST);

            int size = 1 + random.nextInt(12);
            for (long offset = 0; offset <= everything.size() + size; offset += size) {
                int needed = (int) ExpenseQueryService.expensesNeeded(offset, size, expenses.size());
                List<LedgerEntry> page = ExpenseQueryService.slice(
                        expensesNewestFirst.subList(0, needed), payroll, offset, size);

                int from = (int) Math.min(offset, everything.size());
                int to = (int) Math.min(offset + size, everything.size());
                assertThat(page)
                        .as("round %d, size %d, offset %d", round, size, offset)
                        .containsExactlyElementsOf(everything.subList(from, to));
            }
        }
    }

    @Test
    @DisplayName("on the same day, expenses come before salaries whatever their ids happen to be")
    void sameDayExpensesBeforeSalaries() {
        // The two kinds of row come from different tables, so their ids mean nothing relative to
        // each other. A salary with a larger id than every expense must still not jump ahead of them.
        LedgerEntry expense = new LedgerEntry(START, false, 3, null);
        LedgerEntry laterExpense = new LedgerEntry(START, false, 9, null);
        LedgerEntry salary = new LedgerEntry(START, true, 500, null);
        LedgerEntry nextDaySalary = new LedgerEntry(START.plusDays(1), true, 1, null);

        List<LedgerEntry> page = ExpenseQueryService.slice(
                List.of(laterExpense, expense), List.of(salary, nextDaySalary), 0, 10);

        assertThat(page).containsExactly(nextDaySalary, laterExpense, expense, salary);
    }

    @Test
    @DisplayName("a row that vanished between the count and the read shortens the page instead of breaking it")
    void shorterThanCounted() {
        LedgerEntry only = new LedgerEntry(START, false, 1, null);

        // Asked for the second page of five, but by the time the rows were read only one was left.
        assertThat(ExpenseQueryService.slice(List.of(only), List.of(), 5, 5)).isEmpty();
        assertThat(ExpenseQueryService.slice(List.of(only), List.of(), 0, 5)).containsExactly(only);
    }

    private static List<LedgerEntry> entries(Random random, int count, int days, boolean payroll) {
        List<LedgerEntry> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            // Ids are unique within a table, as they are in the database.
            out.add(new LedgerEntry(START.plusDays(random.nextInt(days)), payroll, i + 1, null));
        }
        return out;
    }
}
