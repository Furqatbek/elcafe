package com.elcafe.modules.financial.service;

import com.elcafe.exception.ResourceNotFoundException;
import com.elcafe.modules.financial.dto.ExpenseResponse;
import com.elcafe.modules.financial.entity.Expense;
import com.elcafe.modules.financial.repository.ExpenseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

/**
 * Reads expenses as the payloads clients receive.
 *
 * <p>Same reason as {@link PurchaseOrderQueryService}: an expense reaches its restaurant and its
 * account lazily, and a controller has no session to load them with once open-in-view is off. Mapping
 * there failed the list, the single read and the unpaid list outright — and failed approve after the
 * approval had already been saved.
 */
@Service
@RequiredArgsConstructor
public class ExpenseQueryService {

    private final ExpenseRepository expenseRepository;

    @Transactional(readOnly = true)
    public ExpenseResponse get(Long id) {
        return toResponse(expenseRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Expense not found")));
    }

    /** Every expense of a restaurant, or those dated within a range when both ends are given. */
    @Transactional(readOnly = true)
    public List<ExpenseResponse> list(Long restaurantId, LocalDate startDate, LocalDate endDate) {
        List<Expense> expenses = startDate != null && endDate != null
                ? expenseRepository.findByRestaurant_IdAndExpenseDateBetween(restaurantId, startDate, endDate)
                : expenseRepository.findByRestaurant_IdOrderByCreatedAtDesc(restaurantId);
        return expenses.stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public List<ExpenseResponse> listUnpaid(Long restaurantId) {
        return expenseRepository.findUnpaidExpenses(restaurantId).stream().map(this::toResponse).toList();
    }

    private ExpenseResponse toResponse(Expense expense) {
        return ExpenseResponse.builder()
                .id(expense.getId())
                .restaurantId(expense.getRestaurant().getId())
                .restaurantName(expense.getRestaurant().getName())
                .accountId(expense.getAccount() != null ? expense.getAccount().getId() : null)
                .accountName(expense.getAccount() != null ? expense.getAccount().getName() : null)
                .expenseNumber(expense.getExpenseNumber())
                .expenseDate(expense.getExpenseDate())
                .category(expense.getCategory())
                .description(expense.getDescription())
                .vendor(expense.getVendor())
                .amount(expense.getAmount())
                .taxAmount(expense.getTaxAmount())
                .totalAmount(expense.getTotalAmount())
                .paymentMethod(expense.getPaymentMethod())
                .paymentStatus(expense.getPaymentStatus())
                .paymentDate(expense.getPaymentDate())
                .referenceNumber(expense.getReferenceNumber())
                .notes(expense.getNotes())
                .recurring(expense.getRecurring())
                .recurringPeriod(expense.getRecurringPeriod())
                .attachmentUrl(expense.getAttachmentUrl())
                .createdBy(expense.getCreatedBy())
                .approvedBy(expense.getApprovedBy())
                .approvedAt(expense.getApprovedAt())
                .createdAt(expense.getCreatedAt())
                .updatedAt(expense.getUpdatedAt())
                .employeeShiftId(expense.getEmployeeShift() != null ? expense.getEmployeeShift().getId() : null)
                .paidFromShiftDrawer(expense.getPaidFromShiftDrawer())
                .build();
    }
}
