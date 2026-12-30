package com.lookbook.app.data

import android.graphics.Bitmap
import com.lookbook.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

// ─── Structured store (Objective 1 output) ──────────────────────────────────
// Single source of truth for the digital wardrobe. Seeded from the bundled
// samples so the app works offline on first launch; user uploads append here.

private fun seedStore(): List<ClothingItem> = listOf(
    ClothingItem(
        id = "1", name = "Crisp Linen Shirt", brand = "Everlane", size = "M",
        category = Category.TOPS, colour = ColourFamily.WHITE,
        pattern = Pattern.SOLID, formality = Formality.SMART_CASUAL,
        vibes = setOf(Vibe.MINIMALIST, Vibe.SMART),
        fallbackRes = R.drawable.crisp_linen_shirt
    ),
    ClothingItem(
        id = "2", name = "Tailored Trousers", brand = "Theory", size = "32",
        category = Category.BOTTOMS, colour = ColourFamily.GREY,
        pattern = Pattern.SOLID, formality = Formality.FORMAL,
        vibes = setOf(Vibe.SMART, Vibe.MINIMALIST),
        fallbackRes = R.drawable.tailored_trousers
    ),
    ClothingItem(
        id = "3", name = "Chunky Knit Sweater", brand = "Acne Studios", size = "L",
        category = Category.TOPS, colour = ColourFamily.BEIGE,
        pattern = Pattern.SOLID, formality = Formality.CASUAL,
        vibes = setOf(Vibe.COZY, Vibe.MINIMALIST),
        fallbackRes = R.drawable.chunky_knit_sweater
    ),
    ClothingItem(
        id = "4", name = "Classic Trench", brand = "Burberry", size = "40",
        category = Category.OUTERWEAR, colour = ColourFamily.BEIGE,
        pattern = Pattern.SOLID, formality = Formality.FORMAL,
        vibes = setOf(Vibe.SMART),
        fallbackRes = R.drawable.classic_trench
    )
)

object WardrobeStore {
    private val _items = MutableStateFlow(seedStore())
    val items: StateFlow<List<ClothingItem>> = _items.asStateFlow()

    // One isolated shelf per account email ("guest" = signed-out demo).
    // New accounts start empty — their own cloud shelf later (users/{uid}).
    private val userShelves = mutableMapOf("guest" to _items.value)
    private var currentKey = "guest"

    fun switchUser(email: String?) {
        userShelves[currentKey] = _items.value
        val key = email?.trim()?.lowercase().orEmpty().ifBlank { "guest" }
        currentKey = key
        _items.value = userShelves.getOrPut(key) {
            if (key == "guest") seedStore() else emptyList()
        }
    }

    fun add(item: ClothingItem) {
        _items.update { current ->
            val updated = current + item
            userShelves[currentKey] = updated
            updated
        }
    }

    fun addAll(items: List<ClothingItem>) {
        if (items.isEmpty()) return
        _items.update { current ->
            val existingIds = current.map { it.id }.toHashSet()
            val newUnique = items.filter { it.id !in existingIds }.distinctBy { it.id }
            val updated = current + newUnique
            userShelves[currentKey] = updated
            updated
        }
    }

    fun replaceAllForCurrentUser(items: List<ClothingItem>) {
        _items.value = items
        userShelves[currentKey] = items
    }

    fun count(): Int = _items.value.size
}

/** Memory cache for camera-captured & isolated cutout bitmaps. */
object ImageCache {
    private const val MAX = 48
    private val map = LinkedHashMap<String, Bitmap>(MAX, 0.75f, true)

    @Synchronized
    fun put(id: String, bmp: Bitmap) {
        map[id] = bmp
        while (map.size > MAX) {
            val eldest = map.keys.iterator().next()
            map.remove(eldest)
        }
    }

    @Synchronized
    fun get(id: String): Bitmap? = map[id]
}

/** Holds the in-progress upload between Home → Collections screens. */
object PendingUpload {
    var imageUri: String? = null
    var bitmap: Bitmap? = null // camera capture (no content Uri)
    var tags: AutoTags? = null
    var isolatedDrafts: List<IsolatedGarmentDraft> = emptyList()
    fun clear() {
        imageUri = null
        bitmap = null
        tags = null
        isolatedDrafts = emptyList()
    }
}
