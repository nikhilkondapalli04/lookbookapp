package com.lookbook.app.data

import androidx.core.content.edit
import androidx.core.net.toUri
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import com.google.gson.Gson
import java.io.File
import com.lookbook.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    private var preferences: SharedPreferences? = null
    private val gson = Gson()

    fun init(context: Context) {
        if (preferences != null) return
        preferences = context.getSharedPreferences("wardrobe_v1", Context.MODE_PRIVATE)
        userShelves.clear()
        _items.value = load(currentKey)
    }

    private fun load(key: String): List<ClothingItem> {
        val stored = preferences?.getString(key, null)
        if (stored != null) {
            runCatching { gson.fromJson(stored, Array<ClothingItem>::class.java).toList() }
                .getOrNull()?.let { return it }
        }
        return if (key == "guest") seedStore() else emptyList()
    }

    private fun publish(items: List<ClothingItem>) {
        preferences?.edit { putString(currentKey, gson.toJson(items)) }
        userShelves[currentKey] = items
        _items.value = items
    }

    fun switchUser(email: String?) {
        userShelves[currentKey] = _items.value
        val key = email?.trim()?.lowercase().orEmpty().ifBlank { "guest" }
        currentKey = key
        _items.value = userShelves.getOrPut(key) { load(key) }
    }

    fun add(item: ClothingItem) = addAll(listOf(item))

    fun addAll(items: List<ClothingItem>) {
        if (items.isNotEmpty()) publish((_items.value + items).distinctBy { it.id })
    }

    fun replaceAllForCurrentUser(items: List<ClothingItem>) {
        val offline = _items.value.filter { it.id.startsWith("offline-") }
        publish((items + offline).distinctBy { it.id })
    }

    fun completeUpload(email: String, id: String, saved: ClothingItem): Boolean {
        if (email != currentKey || _items.value.none { it.id == id }) return false
        publish(_items.value.map { if (it.id == id) saved else it }.distinctBy { it.id })
        return true
    }

    fun forget(ctx: Context, email: String) {
        val records = userShelves.remove(email) ?: load(email)
        records.filter { it.id.matches(Regex("offline-[a-fA-F0-9-]{36}")) }
            .forEach { File(ctx.filesDir, it.id + ".png").delete() }
        preferences?.edit { remove(email) }
        if (currentKey == email) _items.value = emptyList()
    }

    fun count(): Int = _items.value.size
}

// Called on Dispatchers.IO. Use a private copy rather than a temporary gallery grant.
fun persistOfflinePhoto(context: Context, id: String, bitmap: Bitmap?, source: String?): String {
    val file = File(context.filesDir, "$id.png")
    try {
        file.outputStream().use { out ->
            if (bitmap != null) {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            } else {
                val uri = requireNotNull(source).toUri()
                require(uri.scheme == "content" || uri.scheme == "file")
                requireNotNull(context.contentResolver.openInputStream(uri)).use { it.copyTo(out) }
            }
        }
        return Uri.fromFile(file).toString()
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

/** Memory cache for camera-captured & isolated cutout bitmaps. */
object ImageCache {
    private const val MAX = 48
    private val budget = minOf(24L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 10)
    @Synchronized fun clear() = map.clear()
    private val map = LinkedHashMap<String, Bitmap>(MAX, 0.75f, true)

    @Synchronized
    fun put(id: String, bmp: Bitmap) {
        map[id] = bmp
        while (map.size > MAX || map.values.sumOf { it.allocationByteCount.toLong() } > budget) {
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
