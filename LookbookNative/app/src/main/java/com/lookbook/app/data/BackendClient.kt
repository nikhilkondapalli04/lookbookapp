package com.lookbook.app.data

import android.graphics.Bitmap
import com.google.firebase.auth.FirebaseAuth
import com.google.gson.annotations.SerializedName
import com.lookbook.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

// ─── DTOs matching LookbookBackend FastAPI schemas ──────────────────────────

data class UserSyncDto(
    val name: String,
    @SerializedName("height_cm") val heightCm: Int,
    @SerializedName("weight_kg") val weightKg: Float,
    @SerializedName("face_color_label") val faceColorLabel: String,
    @SerializedName("face_color_hex") val faceColorHex: String,
    val style: String
)

data class UserProfileDto(
    val id: String,
    @SerializedName("firebase_uid") val firebaseUid: String,
    val email: String,
    val name: String,
    @SerializedName("height_cm") val heightCm: Int,
    @SerializedName("weight_kg") val weightKg: Float,
    @SerializedName("face_color_label") val faceColorLabel: String,
    @SerializedName("face_color_hex") val faceColorHex: String,
    val style: String
)

data class MediaUploadDto(
    @SerializedName("image_url") val imageUrl: String,
    @SerializedName("imagekit_file_id") val imagekitFileId: String
)

data class WardrobeItemCreateDto(
    val name: String,
    val brand: String = "",
    val size: String = "",
    val category: String,
    val colour: String,
    val pattern: String,
    val formality: String,
    val vibes: List<String>,
    @SerializedName("image_url") val imageUrl: String? = null,
    @SerializedName("imagekit_file_id") val imagekitFileId: String? = null
)

data class WardrobeItemDto(
    val id: String,
    @SerializedName("user_id") val userId: String,
    val name: String,
    val brand: String = "",
    val size: String = "",
    val category: String,
    val colour: String,
    val pattern: String,
    val formality: String,
    val vibes: List<String> = emptyList(),
    @SerializedName("image_url") val imageUrl: String? = null,
    @SerializedName("imagekit_file_id") val imagekitFileId: String? = null
)

data class RecommendationRequestDto(
    val occasion: String,
    val vibe: String? = null,
    @SerializedName("max_results") val maxResults: Int = 5
)

data class ScoreBreakdownDto(
    val completeness: Int,
    val colour: Int,
    val formality: Int,
    val vibe: Int
)

data class ScoredOutfitDto(
    val id: String,
    val title: String,
    val items: List<WardrobeItemDto>,
    val occasion: String,
    val score: ScoreBreakdownDto,
    @SerializedName("why_it_works") val whyItWorks: List<String>,
    @SerializedName("match_percent") val matchPercent: Int
)

data class RecommendationResponseDto(
    val source: String,
    val outfits: List<ScoredOutfitDto>
)

data class WornLogCreateDto(
    @SerializedName("outfit_id") val outfitId: String,
    @SerializedName("item_ids") val itemIds: List<String>,
    val occasion: String
)

// ─── Retrofit API ───────────────────────────────────────────────────────────

interface LookbookApi {
    @POST("users/sync")
    suspend fun syncUser(
        @Header("Authorization") bearer: String,
        @Body body: UserSyncDto
    ): UserProfileDto

    @GET("users/me")
    suspend fun getMe(
        @Header("Authorization") bearer: String
    ): UserProfileDto

    @GET("wardrobe")
    suspend fun listWardrobe(
        @Header("Authorization") bearer: String
    ): List<WardrobeItemDto>

    @POST("wardrobe")
    suspend fun createWardrobeItem(
        @Header("Authorization") bearer: String,
        @Body body: WardrobeItemCreateDto
    ): WardrobeItemDto

    @Multipart
    @POST("media/upload")
    suspend fun uploadImage(
        @Header("Authorization") bearer: String,
        @Part file: MultipartBody.Part
    ): MediaUploadDto

    @POST("recommendations")
    suspend fun recommend(
        @Header("Authorization") bearer: String,
        @Body body: RecommendationRequestDto
    ): RecommendationResponseDto

    @POST("outfits/log-worn")
    suspend fun logWorn(
        @Header("Authorization") bearer: String,
        @Body body: WornLogCreateDto
    )
}

// ─── Repository (graceful offline fallback) ─────────────────────────────────

object BackendRepository {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val api: LookbookApi by lazy {
        Retrofit.Builder()
            .baseUrl(BuildConfig.BACKEND_BASE_URL)
            .client(httpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(LookbookApi::class.java)
    }

    private suspend fun bearerToken(): String? = try {
        val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
        token?.let { "Bearer $it" }
    } catch (_: Exception) {
        null
    }

    suspend fun syncUser(profile: UserProfile): UserProfile? = withContext(Dispatchers.IO) {
        val bearer = bearerToken() ?: return@withContext null
        try {
            val dto = api.syncUser(
                bearer,
                UserSyncDto(
                    name = profile.name,
                    heightCm = profile.heightCm,
                    weightKg = profile.weightKg,
                    faceColorLabel = profile.faceColorLabel,
                    faceColorHex = profile.faceColorHex,
                    style = profile.style
                )
            )
            dto.toDomain()
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchMe(): UserProfile? = withContext(Dispatchers.IO) {
        val bearer = bearerToken() ?: return@withContext null
        try {
            api.getMe(bearer).toDomain()
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchWardrobe(): List<ClothingItem>? = withContext(Dispatchers.IO) {
        val bearer = bearerToken() ?: return@withContext null
        try {
            api.listWardrobe(bearer).map { it.toDomain() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun uploadAndCreateItem(item: ClothingItem, bitmap: Bitmap?): ClothingItem? =
        withContext(Dispatchers.IO) {
            val bearer = bearerToken() ?: return@withContext null
            try {
                val uploaded = bitmap?.let { bmp ->
                    val baos = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
                    val reqBody = baos.toByteArray().toRequestBody("image/jpeg".toMediaType())
                    val part = MultipartBody.Part.createFormData(
                        "file",
                        "garment_${System.currentTimeMillis()}.jpg",
                        reqBody
                    )
                    api.uploadImage(bearer, part)
                }
                val dto = api.createWardrobeItem(
                    bearer,
                    WardrobeItemCreateDto(
                        name = item.name,
                        brand = item.brand,
                        size = item.size,
                        category = item.category.name,
                        colour = item.colour.name,
                        pattern = item.pattern.name,
                        formality = item.formality.name,
                        vibes = item.vibes.map { it.name },
                        imageUrl = uploaded?.imageUrl ?: item.imageUri?.takeIf { it.startsWith("http") },
                        imagekitFileId = uploaded?.imagekitFileId
                    )
                )
                dto.toDomain()
            } catch (_: Exception) {
                null
            }
        }

    suspend fun recommend(occasion: Occasion, vibe: Vibe?): List<ScoredOutfit>? =
        withContext(Dispatchers.IO) {
            val bearer = bearerToken() ?: return@withContext null
            try {
                val res = api.recommend(
                    bearer,
                    RecommendationRequestDto(
                        occasion = occasion.name,
                        vibe = vibe?.name,
                        maxResults = 5
                    )
                )
                res.outfits.map { o ->
                    ScoredOutfit(
                        id = o.id,
                        title = o.title,
                        items = o.items.map { it.toDomain() },
                        occasion = enumValueOr(o.occasion, occasion),
                        score = ScoreBreakdown(
                            completeness = o.score.completeness,
                            colour = o.score.colour,
                            formality = o.score.formality,
                            vibe = o.score.vibe
                        ),
                        whyItWorks = o.whyItWorks
                    )
                }
            } catch (_: Exception) {
                null
            }
        }

    suspend fun logWorn(outfit: ScoredOutfit): Boolean = withContext(Dispatchers.IO) {
        val bearer = bearerToken() ?: return@withContext false
        try {
            api.logWorn(
                bearer,
                WornLogCreateDto(
                    outfitId = outfit.id,
                    itemIds = outfit.items.map { it.id },
                    occasion = outfit.occasion.name
                )
            )
            true
        } catch (_: Exception) {
            false
        }
    }
}

private fun UserProfileDto.toDomain() = UserProfile(
    name = name,
    email = email,
    heightCm = heightCm,
    weightKg = weightKg,
    faceColorLabel = faceColorLabel,
    faceColorHex = faceColorHex,
    style = style
)

private fun WardrobeItemDto.toDomain() = ClothingItem(
    id = id,
    name = name,
    brand = brand,
    size = size,
    category = enumValueOr(category, Category.UNKNOWN),
    colour = enumValueOr(colour, ColourFamily.UNKNOWN),
    pattern = enumValueOr(pattern, Pattern.SOLID),
    formality = enumValueOr(formality, Formality.CASUAL),
    vibes = vibes.mapNotNull { runCatching { Vibe.valueOf(it) }.getOrNull() }.toSet(),
    imageUri = imageUrl
)

private inline fun <reified T : Enum<T>> enumValueOr(raw: String, fallback: T): T =
    runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
