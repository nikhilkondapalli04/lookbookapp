package com.lookbook.app.data

/**
 * Represents the set of garments currently equipped on the Home Virtual Try-On Avatar.
 *
 * Dress and Top/Bottom are mutually exclusive: equipping a Dress clears Top & Bottom,
 * while equipping a Top or Bottom clears Dress. Outerwear and Shoes layer independently.
 */
data class VirtualTryOnOutfit(
    val top: ClothingItem? = null,
    val bottom: ClothingItem? = null,
    val outerwear: ClothingItem? = null,
    val dress: ClothingItem? = null,
    val shoes: ClothingItem? = null,
    val accessory: ClothingItem? = null
) {
    val isEmpty: Boolean
        get() = top == null && bottom == null && outerwear == null &&
            dress == null && shoes == null && accessory == null

    val equippedItems: List<ClothingItem>
        get() = listOfNotNull(dress, top, bottom, outerwear, accessory, shoes)

    fun summaryText(): String =
        if (isEmpty) {
            "No garments equipped — tap a piece below to try it on."
        } else {
            equippedItems.joinToString(" • ") { it.name }
        }
}

/**
 * Toggles [item] onto or off of [state], enforcing Dress vs. Top/Bottom mutual exclusion.
 */
fun toggleItem(state: VirtualTryOnOutfit, item: ClothingItem): VirtualTryOnOutfit =
    when (item.category) {
        Category.DRESSES -> {
            if (state.dress?.id == item.id) {
                state.copy(dress = null)
            } else {
                state.copy(dress = item, top = null, bottom = null)
            }
        }
        Category.TOPS -> {
            if (state.top?.id == item.id) {
                state.copy(top = null)
            } else {
                state.copy(top = item, dress = null)
            }
        }
        Category.BOTTOMS -> {
            if (state.bottom?.id == item.id) {
                state.copy(bottom = null)
            } else {
                state.copy(bottom = item, dress = null)
            }
        }
        Category.OUTERWEAR -> {
            if (state.outerwear?.id == item.id) {
                state.copy(outerwear = null)
            } else {
                state.copy(outerwear = item)
            }
        }
        Category.SHOES -> {
            if (state.shoes?.id == item.id) {
                state.copy(shoes = null)
            } else {
                state.copy(shoes = item)
            }
        }
        Category.ACCESSORIES -> {
            if (state.accessory?.id == item.id) {
                state.copy(accessory = null)
            } else {
                state.copy(accessory = item)
            }
        }
        Category.UNKNOWN -> state
    }

/**
 * Swaps [item] (or clears the slot when [item] is null) for [category] in [state],
 * enforcing Dress vs. Top/Bottom mutual exclusion.
 */
fun swapSlotItem(
    state: VirtualTryOnOutfit,
    category: Category,
    item: ClothingItem?
): VirtualTryOnOutfit =
    when (category) {
        Category.DRESSES -> {
            if (item == null) state.copy(dress = null)
            else state.copy(dress = item, top = null, bottom = null)
        }
        Category.TOPS -> {
            if (item == null) state.copy(top = null)
            else state.copy(top = item, dress = null)
        }
        Category.BOTTOMS -> {
            if (item == null) state.copy(bottom = null)
            else state.copy(bottom = item, dress = null)
        }
        Category.OUTERWEAR -> state.copy(outerwear = item)
        Category.SHOES -> state.copy(shoes = item)
        Category.ACCESSORIES -> state.copy(accessory = item)
        Category.UNKNOWN -> state
    }

/**
 * Cycles to the next item in [wardrobe] matching [category] and swaps it into [state].
 */
fun cycleCategoryItem(
    state: VirtualTryOnOutfit,
    category: Category,
    wardrobe: List<ClothingItem>
): VirtualTryOnOutfit {
    val candidates = wardrobe.filter { it.category == category }
    if (candidates.isEmpty()) return state
    val current = when (category) {
        Category.TOPS -> state.top
        Category.BOTTOMS -> state.bottom
        Category.OUTERWEAR -> state.outerwear
        Category.DRESSES -> state.dress
        Category.SHOES -> state.shoes
        Category.ACCESSORIES -> state.accessory
        Category.UNKNOWN -> null
    }
    val next = if (current == null) {
        candidates.first()
    } else {
        val idx = candidates.indexOfFirst { it.id == current.id }
        if (idx < 0) candidates.first() else candidates[(idx + 1) % candidates.size]
    }
    return swapSlotItem(state, category, next)
}

/**
 * Builds an initial look for [items] by equipping the first available Top + Bottom
 * (or Dress if no Top/Bottom is present) plus optional Outerwear, Accessories, and Shoes.
 */
fun defaultForWardrobe(items: List<ClothingItem>): VirtualTryOnOutfit {
    val firstTop = items.firstOrNull { it.category == Category.TOPS }
    val firstBottom = items.firstOrNull { it.category == Category.BOTTOMS }
    val firstDress = items.firstOrNull { it.category == Category.DRESSES }
    val firstOuter = items.firstOrNull { it.category == Category.OUTERWEAR }
    val firstShoes = items.firstOrNull { it.category == Category.SHOES }
    val firstAccessory = items.firstOrNull { it.category == Category.ACCESSORIES }

    return if (firstTop != null || firstBottom != null) {
        VirtualTryOnOutfit(
            top = firstTop,
            bottom = firstBottom,
            outerwear = firstOuter,
            dress = null,
            shoes = firstShoes,
            accessory = firstAccessory
        )
    } else {
        VirtualTryOnOutfit(
            top = null,
            bottom = null,
            outerwear = firstOuter,
            dress = firstDress,
            shoes = firstShoes,
            accessory = firstAccessory
        )
    }
}

/** Returns true if [item] is currently equipped in any slot of [state]. */
fun isWearing(state: VirtualTryOnOutfit, item: ClothingItem): Boolean =
    state.top?.id == item.id ||
        state.bottom?.id == item.id ||
        state.outerwear?.id == item.id ||
        state.dress?.id == item.id ||
        state.shoes?.id == item.id ||
        state.accessory?.id == item.id

/**
 * Drops any equipped garment whose id is no longer present in [items],
 * and refreshes references if an item's metadata changed.
 */
fun syncWithWardrobe(state: VirtualTryOnOutfit, items: List<ClothingItem>): VirtualTryOnOutfit {
    val byId = items.associateBy { it.id }
    return VirtualTryOnOutfit(
        top = state.top?.let { byId[it.id] },
        bottom = state.bottom?.let { byId[it.id] },
        outerwear = state.outerwear?.let { byId[it.id] },
        dress = state.dress?.let { byId[it.id] },
        shoes = state.shoes?.let { byId[it.id] },
        accessory = state.accessory?.let { byId[it.id] }
    )
}
