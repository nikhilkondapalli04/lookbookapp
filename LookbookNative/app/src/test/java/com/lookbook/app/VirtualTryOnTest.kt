package com.lookbook.app

import com.lookbook.app.data.Category
import com.lookbook.app.data.ClothingItem
import com.lookbook.app.data.ColourFamily
import com.lookbook.app.data.Pattern
import com.lookbook.app.data.VirtualTryOnOutfit
import com.lookbook.app.data.defaultForWardrobe
import com.lookbook.app.data.isWearing
import com.lookbook.app.data.syncWithWardrobe
import com.lookbook.app.data.toggleItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualTryOnTest {

    private val shirt = ClothingItem(
        id = "top-1",
        name = "Crisp Linen Shirt",
        category = Category.TOPS,
        colour = ColourFamily.WHITE,
        pattern = Pattern.SOLID
    )
    private val sweater = ClothingItem(
        id = "top-2",
        name = "Knit Sweater",
        category = Category.TOPS,
        colour = ColourFamily.BEIGE
    )
    private val trousers = ClothingItem(
        id = "bot-1",
        name = "Tailored Trousers",
        category = Category.BOTTOMS,
        colour = ColourFamily.GREY
    )
    private val trench = ClothingItem(
        id = "out-1",
        name = "Classic Trench",
        category = Category.OUTERWEAR,
        colour = ColourFamily.BEIGE
    )
    private val dress = ClothingItem(
        id = "drs-1",
        name = "Silk Slip Dress",
        category = Category.DRESSES,
        colour = ColourFamily.RED,
        pattern = Pattern.FLORAL
    )
    private val loafers = ClothingItem(
        id = "sho-1",
        name = "Leather Loafers",
        category = Category.SHOES,
        colour = ColourFamily.BLACK
    )
    private val unknown = ClothingItem(
        id = "unk-1",
        name = "Unclassified Piece",
        category = Category.UNKNOWN,
        colour = ColourFamily.BLUE
    )

    @Test
    fun toggleItemEnforcesDressVsTopBottomMutualExclusion() {
        var outfit = VirtualTryOnOutfit()

        // Equip top + bottom + outerwear + shoes
        outfit = toggleItem(outfit, shirt)
        outfit = toggleItem(outfit, trousers)
        outfit = toggleItem(outfit, trench)
        outfit = toggleItem(outfit, loafers)
        assertEquals(shirt, outfit.top)
        assertEquals(trousers, outfit.bottom)
        assertEquals(trench, outfit.outerwear)
        assertEquals(loafers, outfit.shoes)
        assertNull(outfit.dress)

        // Equipping a dress clears top and bottom while keeping outerwear & shoes
        outfit = toggleItem(outfit, dress)
        assertEquals(dress, outfit.dress)
        assertNull(outfit.top)
        assertNull(outfit.bottom)
        assertEquals(trench, outfit.outerwear)
        assertEquals(loafers, outfit.shoes)

        // Equipping a top clears dress
        outfit = toggleItem(outfit, sweater)
        assertEquals(sweater, outfit.top)
        assertNull(outfit.dress)
        assertEquals(trench, outfit.outerwear)

        // Equipping dress again, then bottom clears dress
        outfit = toggleItem(outfit, dress)
        assertEquals(dress, outfit.dress)
        outfit = toggleItem(outfit, trousers)
        assertEquals(trousers, outfit.bottom)
        assertNull(outfit.dress)
    }

    @Test
    fun toggleItemTogglesOffSameItemAndIgnoresUnknown() {
        var outfit = VirtualTryOnOutfit(top = shirt, outerwear = trench, shoes = loafers)

        // Tapping same top unequips it
        outfit = toggleItem(outfit, shirt)
        assertNull(outfit.top)
        assertEquals(trench, outfit.outerwear)

        // Tapping same outerwear and shoes unequips them
        outfit = toggleItem(outfit, trench)
        outfit = toggleItem(outfit, loafers)
        assertTrue(outfit.isEmpty)

        // Tapping UNKNOWN item is a no-op
        val afterUnknown = toggleItem(outfit, unknown)
        assertEquals(outfit, afterUnknown)
        assertTrue(afterUnknown.isEmpty)
    }

    @Test
    fun defaultForWardrobeEquipsTopBottomOrDressPlusOuterwearAndShoes() {
        val mixedWardrobe = listOf(dress, shirt, sweater, trousers, trench, loafers)
        val mixedDefault = defaultForWardrobe(mixedWardrobe)
        assertEquals(shirt, mixedDefault.top)
        assertEquals(trousers, mixedDefault.bottom)
        assertEquals(trench, mixedDefault.outerwear)
        assertEquals(loafers, mixedDefault.shoes)
        assertNull(mixedDefault.dress)

        val dressWardrobe = listOf(dress, trench, loafers)
        val dressDefault = defaultForWardrobe(dressWardrobe)
        assertEquals(dress, dressDefault.dress)
        assertNull(dressDefault.top)
        assertNull(dressDefault.bottom)
        assertEquals(trench, dressDefault.outerwear)
        assertEquals(loafers, dressDefault.shoes)

        assertTrue(defaultForWardrobe(emptyList()).isEmpty)
    }

    @Test
    fun isWearingAndSyncWithWardrobeTrackActiveAndRemovedItems() {
        val outfit = VirtualTryOnOutfit(
            top = shirt,
            bottom = trousers,
            outerwear = trench,
            shoes = loafers
        )
        assertTrue(isWearing(outfit, shirt))
        assertTrue(isWearing(outfit, trousers))
        assertTrue(isWearing(outfit, trench))
        assertTrue(isWearing(outfit, loafers))
        assertFalse(isWearing(outfit, sweater))
        assertFalse(isWearing(outfit, dress))

        val renamedShirt = shirt.copy(name = "Renamed Linen Shirt")
        val synced = syncWithWardrobe(outfit, listOf(renamedShirt, loafers))
        assertEquals(renamedShirt, synced.top)
        assertEquals(loafers, synced.shoes)
        assertNull(synced.bottom)
        assertNull(synced.outerwear)
    }
}
