package com.elcafe.modules.inventory.service;

import com.elcafe.exception.ResourceNotFoundException;
import com.elcafe.modules.inventory.dto.IngredientResponse;
import com.elcafe.modules.inventory.entity.Ingredient;
import com.elcafe.modules.inventory.entity.IngredientCategory;
import com.elcafe.modules.inventory.entity.Supplier;
import com.elcafe.modules.inventory.repository.InventoryIngredientRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Reads ingredients as the payloads clients receive.
 *
 * <p>An ingredient reaches its restaurant, its category and its supplier lazily, and a controller has
 * no session to load them with once open-in-view is off. Building the response there failed every
 * read outright — the inventory screen and every screen that lists ingredients came up empty — and
 * failed the writes after their work had been saved: stock was added, and the screen was told it had
 * not been. So the response is built here, inside a transaction, and after a write the controller
 * asks for it by id.
 */
@Service
@RequiredArgsConstructor
public class IngredientQueryService {

    private final InventoryIngredientRepository ingredientRepository;

    @Transactional(readOnly = true)
    public IngredientResponse get(Long id) {
        return toResponse(ingredientRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ingredient not found with id: " + id)));
    }

    /** A restaurant's ingredients, or only those of one category when one is given. */
    @Transactional(readOnly = true)
    public List<IngredientResponse> list(Long restaurantId, Long categoryId) {
        List<Ingredient> ingredients = categoryId != null
                ? ingredientRepository.findByRestaurantIdAndCategoryId(restaurantId, categoryId)
                : ingredientRepository.findByRestaurant_Id(restaurantId);
        return toResponses(ingredients);
    }

    /** Active ingredients at or below their minimum stock. */
    @Transactional(readOnly = true)
    public List<IngredientResponse> listLowStock(Long restaurantId) {
        return toResponses(ingredientRepository.findLowStockIngredients(restaurantId));
    }

    /** Active ingredients at or below their reorder level. */
    @Transactional(readOnly = true)
    public List<IngredientResponse> listNeedingReorder(Long restaurantId) {
        return toResponses(ingredientRepository.findIngredientsNeedingReorder(restaurantId));
    }

    private List<IngredientResponse> toResponses(List<Ingredient> ingredients) {
        return ingredients.stream().map(this::toResponse).toList();
    }

    private IngredientResponse toResponse(Ingredient ingredient) {
        Supplier supplier = ingredient.getSupplierEntity();
        IngredientCategory category = ingredient.getCategory();
        return IngredientResponse.builder()
                .id(ingredient.getId())
                .restaurantId(ingredient.getRestaurant().getId())
                .restaurantName(ingredient.getRestaurant().getName())
                .categoryId(category != null ? category.getId() : null)
                .categoryName(category != null ? category.getName() : null)
                .name(ingredient.getName())
                .description(ingredient.getDescription())
                .unit(ingredient.getUnit())
                .currentStock(ingredient.getCurrentStock())
                .minimumStock(ingredient.getMinimumStock())
                .reorderLevel(ingredient.getReorderLevel())
                .reorderQuantity(ingredient.getReorderQuantity())
                .costPerUnit(ingredient.getCostPerUnit())
                .supplier(ingredient.getSupplier())
                .supplierId(supplier != null ? supplier.getId() : null)
                // The supplier record's name where there is one; otherwise whatever was typed in.
                .supplierName(supplier != null ? supplier.getName() : ingredient.getSupplier())
                .sku(ingredient.getSku())
                .active(ingredient.getActive())
                .trackInventory(ingredient.getTrackInventory())
                .trackExpiry(ingredient.getTrackExpiry())
                .defaultShelfLifeDays(ingredient.getDefaultShelfLifeDays())
                .expiryAlertDays(ingredient.getExpiryAlertDays())
                .createdAt(ingredient.getCreatedAt())
                .updatedAt(ingredient.getUpdatedAt())
                .build();
    }
}
