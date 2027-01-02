package com.lookbook.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.firebase.auth.FirebaseAuth
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.lookbook.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Query
import java.io.ByteArrayOutputStream
import java.util.Base64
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
    @SerializedName("imagekit_file_id") val imagekitFileId: String? = null,
    @SerializedName("client_id") val clientId: String? = null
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
    @SerializedName("max_results") val maxResults: Int = 5,
    val weather: String? = null,
    @SerializedName("preferred_palette") val preferredPalette: String? = null,
    val layering: String? = null,
    @SerializedName("include_accessories") val includeAccessories: Boolean = true,
    @SerializedName("style_notes") val styleNotes: String = ""
)

data class BboxDto(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float
)

data class IsolatedItemDto(
    @SerializedName("temp_id") val tempId: String,
    @SerializedName("suggested_name") val suggestedName: String,
    val category: String,
    val colour: String,
    val pattern: String,
    val formality: String = "CASUAL",
    val vibes: List<String> = emptyList(),
    val confidence: Float = 0.8f,
    val bbox: BboxDto? = null,
    @SerializedName("isolated_image_url") val isolatedImageUrl: String? = null,
    @SerializedName("imagekit_file_id") val imagekitFileId: String? = null,
    @SerializedName("local_file_id") val localFileId: String? = null,
    @SerializedName("isolated_png_base64") val isolatedPngBase64: String? = null,
    @SerializedName("has_alpha") val hasAlpha: Boolean = true
)

data class PhotoIsolationResponseDto(
    @SerializedName("is_wearable") val isWearable: Boolean,
    @SerializedName("is_multi_item") val isMultiItem: Boolean = false,
    val reason: String,
    val items: List<IsolatedItemDto> = emptyList()
)

data class WardrobeByCategoryResponseDto(
    @SerializedName("total_count") val totalCount: Int,
    val categories: Map<String, List<WardrobeItemDto>> = emptyMap()
)

data class WardrobeBatchCreateDto(
    val items: List<WardrobeItemCreateDto>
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

data class GarmentAnalysisDto(
    @SerializedName("is_wearable") val isWearable: Boolean,
    val reason: String,
    val category: String,
    val colour: String,
    val pattern: String,
    val confidence: Float
)

data class GarmentAnalysisResult(
    val isWearable: Boolean,
    val reason: String,
    val tags: AutoTags
)

sealed class GarmentAnalysisOutcome {
    data class Result(val analysis: GarmentAnalysisResult) : GarmentAnalysisOutcome()
    data class Error(val message: String, val isHttpRejection: Boolean = false) : GarmentAnalysisOutcome()
}

sealed class UploadCreateOutcome {
    data class Success(val item: ClothingItem) : UploadCreateOutcome()
    data class Rejected(val message: String) : UploadCreateOutcome()
    data class NetworkUnavailable(val message: String) : UploadCreateOutcome()
}

data class HttpFailureClassification(
    val isRejection: Boolean,
    val message: String
)

data class PhotoIsolationResult(
    val isWearable: Boolean,
    val isMultiItem: Boolean,
    val reason: String,
    val drafts: List<IsolatedGarmentDraft>
)

sealed class PhotoIsolationOutcome {
    data class Success(val result: PhotoIsolationResult) : PhotoIsolationOutcome()
    data class Rejected(val message: String) : PhotoIsolationOutcome()
    data class NetworkUnavailable(val message: String) : PhotoIsolationOutcome()
}

sealed class BatchSaveOutcome {
    data class Success(val items: List<ClothingItem>) : BatchSaveOutcome()
    data class Rejected(val message: String) : BatchSaveOutcome()
    data class NetworkUnavailable(val message: String) : BatchSaveOutcome()
}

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

    @retrofit2.http.DELETE("users/me")
    suspend fun deleteMe(@Header("Authorization") bearer: String): retrofit2.Response<Unit>

    @GET("wardrobe")
    suspend fun listWardrobe(
        @Header("Authorization") bearer: String,
        @Query("offset") offset: Int,
        @Query("limit") limit: Int = 100
    ): List<WardrobeItemDto>

    @GET("wardrobe/by-category")
    suspend fun listWardrobeByCategory(
        @Header("Authorization") bearer: String
    ): WardrobeByCategoryResponseDto

    @POST("wardrobe")
    suspend fun createWardrobeItem(
        @Header("Authorization") bearer: String,
        @Body body: WardrobeItemCreateDto,
        @Header("X-Upload-ID") uploadId: String? = null
    ): WardrobeItemDto

    @POST("wardrobe/batch")
    suspend fun createWardrobeBatch(
        @Header("Authorization") bearer: String,
        @Body body: WardrobeBatchCreateDto
    ): List<WardrobeItemDto>

    @Multipart
    @POST("media/upload")
    suspend fun uploadImage(
        @Header("Authorization") bearer: String,
        @Part file: MultipartBody.Part
    ): MediaUploadDto

    @Multipart
    @POST("media/isolate-and-classify")
    suspend fun isolateAndClassify(
        @Header("Authorization") bearer: String,
        @Part file: MultipartBody.Part,
        @Query("auto_save") autoSave: Boolean = false,
        @Query("persist_cdn") persistCdn: Boolean = false
    ): PhotoIsolationResponseDto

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

    @Multipart
    @POST("media/analyze-garment")
    suspend fun analyzeGarment(
        @Header("Authorization") bearer: String,
        @Part file: MultipartBody.Part
    ): GarmentAnalysisDto
}

// ─── Repository (graceful offline fallback) ─────────────────────────────────

object BackendRepository {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain ->
                val request = chain.request()
                val consent = AuthSession.aiAllowed() && request.header("Authorization") != null
                chain.proceed(request.newBuilder().header("X-AI-Consent", consent.toString()).build())
            }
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

    suspend fun deleteAccount(email: String): String? = withContext(Dispatchers.IO) {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null || !email.equals(user.email, true)) return@withContext "Sign in again."
        try {
            val token = user.getIdToken(true).await().token ?: return@withContext "Sign in again."
            val result = api.deleteMe("Bearer $token")
            when {
                result.isSuccessful -> {
                    AuthSession.forgetAccount(email)
                    null
                }
                result.code() in listOf(401, 403) -> "Sign out, sign in again and confirm within five minutes."
                else -> "Deletion incomplete. Please retry or contact support."
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            "Could not confirm deletion. Check your connection and retry."
        }
    }

    suspend fun fetchWardrobe(): List<ClothingItem>? = withContext(Dispatchers.IO) {
        val bearer = bearerToken() ?: return@withContext null
        try {
            val items = linkedMapOf<String, ClothingItem>()
            var offset = 0
            while (true) {
                val page = api.listWardrobe(bearer, offset)
                val before = items.size
                page.forEach { items[it.id] = it.toDomain() }
                if (page.size < 100 || before == items.size) break
                offset += page.size
            }
            items.values.toList()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Pure-JVM helper extracting FastAPI's `{"detail": ...}` error message from an HTTP error body.
     */
    fun parseFastApiDetail(errorBody: String?): String? {
        if (errorBody.isNullOrBlank()) return null
        return try {
            val root = JsonParser.parseString(errorBody)
            if (!root.isJsonObject) return null
            val detailElem = root.asJsonObject.get("detail") ?: return null
            when {
                detailElem.isJsonPrimitive -> detailElem.asString.trim().ifBlank { null }
                detailElem.isJsonArray -> {
                    val messages = detailElem.asJsonArray.mapNotNull { item ->
                        if (item.isJsonObject) {
                            item.asJsonObject.get("msg")?.takeIf { it.isJsonPrimitive }?.asString
                        } else if (item.isJsonPrimitive) {
                            item.asString
                        } else {
                            null
                        }
                    }.filter { it.isNotBlank() }
                    messages.joinToString("; ").ifBlank { null }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Classifies an HTTP failure status code + body.
     * ONLY HTTP 400 and 422 are treated as garment/input rejections; 503, 502, timeouts,
     * and infrastructure/auth errors map to unavailability so local fallback can operate safely.
     */
    fun classifyHttpFailure(code: Int, errorBody: String?): HttpFailureClassification {
        val parsedDetail = parseFastApiDetail(errorBody)
        return when (code) {
            400, 422 -> HttpFailureClassification(
                isRejection = true,
                message = parsedDetail ?: "Image was rejected by the server (HTTP $code)."
            )
            else -> HttpFailureClassification(
                isRejection = false,
                message = parsedDetail ?: "Backend service unavailable (HTTP $code)."
            )
        }
    }

    fun resolveMediaUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.startsWith("http://") ||
            trimmed.startsWith("https://") ||
            trimmed.startsWith("content://") ||
            trimmed.startsWith("file://")
        ) {
            return trimmed
        }
        val base = BuildConfig.BACKEND_BASE_URL.trimEnd('/')
        return if (trimmed.startsWith("/")) "$base$trimmed" else "$base/$trimmed"
    }

    private fun decodeBase64Png(rawBase64: String?): Bitmap? {
        val cleaned = rawBase64?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val payload = cleaned.substringAfter("base64,", cleaned)
        return try {
            val bytes = Base64.getDecoder().decode(payload)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    private fun compressNormalizedJpeg(bitmap: Bitmap): ByteArray {
        val safeBmp = ImageDecoder.normalizeBitmap(bitmap, maxDim = 1024)
        val baos = ByteArrayOutputStream()
        safeBmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        if (safeBmp !== bitmap && !safeBmp.isRecycled) {
            safeBmp.recycle()
        }
        return baos.toByteArray()
    }

    private fun compressPng(bitmap: Bitmap): ByteArray {
        val safeBmp = ImageDecoder.normalizeBitmap(bitmap, maxDim = 1024)
        val baos = ByteArrayOutputStream()
        safeBmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        if (safeBmp !== bitmap && !safeBmp.isRecycled) {
            safeBmp.recycle()
        }
        return baos.toByteArray()
    }

    suspend fun isolateAndClassifyOutcome(bitmap: Bitmap): PhotoIsolationOutcome =
        withContext(Dispatchers.IO) {
            val bearer = bearerToken()
                ?: return@withContext PhotoIsolationOutcome.NetworkUnavailable("Offline or local session.")
            try {
                val jpegBytes = compressNormalizedJpeg(bitmap)
                val reqBody = jpegBytes.toRequestBody("image/jpeg".toMediaType())
                val part = MultipartBody.Part.createFormData(
                    "file",
                    "isolate_${System.currentTimeMillis()}.jpg",
                    reqBody
                )
                val dto = api.isolateAndClassify(
                    bearer = bearer,
                    file = part,
                    autoSave = false,
                    persistCdn = false
                )
                if (!dto.isWearable || dto.items.isEmpty()) {
                    return@withContext PhotoIsolationOutcome.Rejected(
                        dto.reason.ifBlank { "No wearable garments detected in this photo." }
                    )
                }
                val drafts = withContext(Dispatchers.Default) {
                    dto.items.mapIndexed { idx, item ->
                        val cat = enumValueOr(item.category, Category.UNKNOWN)
                        val col = enumValueOr(item.colour, ColourFamily.UNKNOWN)
                        val pat = enumValueOr(item.pattern, Pattern.SOLID)
                        val form = enumValueOr(item.formality, Formality.CASUAL)
                        val vibeSet = item.vibes.mapNotNull { raw ->
                            runCatching { Vibe.valueOf(raw) }.getOrNull()
                        }.toSet().ifEmpty { setOf(Vibe.MINIMALIST) }
                        val decodedBmp = decodeBase64Png(item.isolatedPngBase64)
                        IsolatedGarmentDraft(
                            tempId = item.tempId.ifBlank { "iso-${idx + 1}" },
                            suggestedName = item.suggestedName.ifBlank {
                                "${col.label} ${cat.label}".trim()
                            },
                            category = cat,
                            colour = col,
                            pattern = pat,
                            formality = form,
                            vibes = vibeSet,
                            confidence = item.confidence.coerceIn(0f, 1f),
                            bbox = item.bbox?.let { GarmentBbox(it.x1, it.y1, it.x2, it.y2) },
                            isolatedImageUrl = resolveMediaUrl(item.isolatedImageUrl),
                            imagekitFileId = item.imagekitFileId,
                            localFileId = item.localFileId,
                            isolatedBitmap = decodedBmp,
                            included = cat != Category.UNKNOWN
                        )
                    }
                }
                PhotoIsolationOutcome.Success(
                    PhotoIsolationResult(
                        isWearable = dto.isWearable,
                        isMultiItem = dto.isMultiItem || drafts.size > 1,
                        reason = dto.reason,
                        drafts = drafts
                    )
                )
            } catch (e: HttpException) {
                val errorBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
                val classified = classifyHttpFailure(e.code(), errorBody)
                if (classified.isRejection) {
                    PhotoIsolationOutcome.Rejected(classified.message)
                } else {
                    PhotoIsolationOutcome.NetworkUnavailable(classified.message)
                }
            } catch (e: Exception) {
                PhotoIsolationOutcome.NetworkUnavailable(e.message ?: "Network unavailable.")
            }
        }

    suspend fun saveBatchItemsOutcome(drafts: List<IsolatedGarmentDraft>, clientIds: Map<String, String> = emptyMap()): BatchSaveOutcome =
        withContext(Dispatchers.IO) {
            val confirmed = drafts.filter { it.included && it.category != Category.UNKNOWN }
            if (confirmed.isEmpty()) {
                return@withContext BatchSaveOutcome.Rejected("Select at least one valid garment to save.")
            }
            val bearer = bearerToken()
                ?: return@withContext BatchSaveOutcome.NetworkUnavailable("Offline or local session.")
            try {
                val createItems = confirmed.mapIndexed { idx, draft ->
                    var finalImageUrl = resolveMediaUrl(draft.isolatedImageUrl)
                    var finalFileId = draft.imagekitFileId
                    val bmp = draft.isolatedBitmap
                    if (bmp != null && finalFileId == null) {
                        val pngBytes = withContext(Dispatchers.Default) { compressPng(bmp) }
                        val reqBody = pngBytes.toRequestBody("image/png".toMediaType())
                        val part = MultipartBody.Part.createFormData(
                            "file",
                            "isolated_${System.currentTimeMillis()}_$idx.png",
                            reqBody
                        )
                        try {
                            val uploaded = api.uploadImage(bearer, part)
                            finalImageUrl = resolveMediaUrl(uploaded.imageUrl) ?: uploaded.imageUrl
                            finalFileId = uploaded.imagekitFileId
                        } catch (e: HttpException) {
                            val errorBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
                            val classified = classifyHttpFailure(e.code(), errorBody)
                            if (classified.isRejection) {
                                return@withContext BatchSaveOutcome.Rejected(classified.message)
                            }
                            return@withContext BatchSaveOutcome.NetworkUnavailable(classified.message)
                        }
                    }
                    if (finalImageUrl?.contains("/media/files/") == true) {
                        return@withContext BatchSaveOutcome.NetworkUnavailable("Only a temporary preview is available.")
                    }
                    WardrobeItemCreateDto(
                        name = draft.suggestedName.trim().ifBlank { "${draft.colour.label} ${draft.category.label}" },
                        brand = "",
                        size = "",
                        category = draft.category.name,
                        colour = draft.colour.name,
                        pattern = if (draft.pattern == Pattern.UNKNOWN) Pattern.SOLID.name else draft.pattern.name,
                        formality = draft.formality.name,
                        vibes = draft.vibes.map { it.name }.ifEmpty { listOf(Vibe.MINIMALIST.name) },
                        imageUrl = finalImageUrl,
                        clientId = clientIds[draft.tempId],
                        imagekitFileId = finalFileId
                    )
                }
                val savedDtos = api.createWardrobeBatch(bearer, WardrobeBatchCreateDto(createItems))
                BatchSaveOutcome.Success(savedDtos.map { it.toDomain() })
            } catch (e: HttpException) {
                val errorBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
                val classified = classifyHttpFailure(e.code(), errorBody)
                if (classified.isRejection) {
                    BatchSaveOutcome.Rejected(classified.message)
                } else {
                    BatchSaveOutcome.NetworkUnavailable(classified.message)
                }
            } catch (e: Exception) {
                BatchSaveOutcome.NetworkUnavailable(e.message ?: "Network unavailable.")
            }
        }

    suspend fun uploadAndCreateItemOutcome(
        item: ClothingItem,
        bitmap: Bitmap?,
        owner: String? = null
    ): UploadCreateOutcome = withContext(Dispatchers.IO) {
        val bearer = bearerToken()
            ?: return@withContext UploadCreateOutcome.NetworkUnavailable("Offline or local session.")
        if (owner != null && (!owner.equals(FirebaseAuth.getInstance().currentUser?.email, true) ||
                owner != AuthSession.currentEmail.value)) {
            return@withContext UploadCreateOutcome.NetworkUnavailable("Account changed.")
        }
        try {
            val uploaded = bitmap?.let { bmp ->
                val jpegBytes = compressNormalizedJpeg(bmp)
                val reqBody = jpegBytes.toRequestBody("image/jpeg".toMediaType())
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
                ),
                uploadId = item.id.takeIf { it.startsWith("offline-") }?.removePrefix("offline-")
            )
            UploadCreateOutcome.Success(dto.toDomain())
        } catch (e: HttpException) {
            val errorBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
            val classified = classifyHttpFailure(e.code(), errorBody)
            if (classified.isRejection) {
                UploadCreateOutcome.Rejected(classified.message)
            } else {
                UploadCreateOutcome.NetworkUnavailable(classified.message)
            }
        } catch (e: Exception) {
            UploadCreateOutcome.NetworkUnavailable(e.message ?: "Network unavailable.")
        }
    }

    suspend fun uploadAndCreateItem(item: ClothingItem, bitmap: Bitmap?): ClothingItem? =
        when (val outcome = uploadAndCreateItemOutcome(item, bitmap)) {
            is UploadCreateOutcome.Success -> outcome.item
            is UploadCreateOutcome.Rejected,
            is UploadCreateOutcome.NetworkUnavailable -> null
        }

    suspend fun fetchWardrobeByCategory(): Map<Category, List<ClothingItem>>? =
        withContext(Dispatchers.IO) {
            val bearer = bearerToken() ?: return@withContext null
            try {
                val res = api.listWardrobeByCategory(bearer)
                res.categories.entries.associate { (rawCat, dtos) ->
                    enumValueOr(rawCat, Category.UNKNOWN) to dtos.map { it.toDomain() }
                }
            } catch (_: Exception) {
                null
            }
        }

    suspend fun recommend(occasion: Occasion, vibe: Vibe?): List<ScoredOutfit>? =
        recommend(occasion, vibe, TailoringPreferences())

    suspend fun recommend(
        occasion: Occasion,
        vibe: Vibe?,
        tailoring: TailoringPreferences = TailoringPreferences()
    ): List<ScoredOutfit>? =
        withContext(Dispatchers.IO) {
            val bearer = bearerToken() ?: return@withContext null
            try {
                val res = api.recommend(
                    bearer,
                    RecommendationRequestDto(
                        occasion = occasion.name,
                        vibe = vibe?.name,
                        maxResults = 5,
                        weather = tailoring.weather.name,
                        preferredPalette = tailoring.preferredPalette.name,
                        layering = tailoring.layering.name,
                        includeAccessories = tailoring.includeAccessories,
                        styleNotes = tailoring.styleNotes.trim().take(240)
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

    suspend fun analyzeGarmentOutcome(bitmap: Bitmap): GarmentAnalysisOutcome =
        withContext(Dispatchers.IO) {
            val bearer = bearerToken()
                ?: return@withContext GarmentAnalysisOutcome.Error(
                    message = "Offline or local session.",
                    isHttpRejection = false
                )
            try {
                val jpegBytes = compressNormalizedJpeg(bitmap)
                val reqBody = jpegBytes.toRequestBody("image/jpeg".toMediaType())
                val part = MultipartBody.Part.createFormData(
                    "file",
                    "scan_${System.currentTimeMillis()}.jpg",
                    reqBody
                )
                val dto = api.analyzeGarment(bearer, part)
                val cat = enumValueOr(dto.category, Category.UNKNOWN)
                val col = enumValueOr(dto.colour, ColourFamily.UNKNOWN)
                val pat = enumValueOr(dto.pattern, Pattern.UNKNOWN)
                val conf = dto.confidence.coerceIn(0f, 1f)
                val tags = AutoTags(
                    category = cat,
                    categoryConfidence = conf,
                    colour = col,
                    colourConfidence = conf,
                    pattern = pat,
                    patternConfidence = conf,
                    explanation = "AI scan: ${cat.label}, ${col.label}, ${pat.label.lowercase()} (${(conf * 100).toInt()}%) — ${dto.reason}",
                    isWearable = dto.isWearable,
                    rejectionReason = if (dto.isWearable) null else dto.reason
                )
                GarmentAnalysisOutcome.Result(
                    GarmentAnalysisResult(
                        isWearable = dto.isWearable,
                        reason = dto.reason,
                        tags = tags
                    )
                )
            } catch (e: HttpException) {
                val errorBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
                val classified = classifyHttpFailure(e.code(), errorBody)
                GarmentAnalysisOutcome.Error(
                    message = classified.message,
                    isHttpRejection = classified.isRejection
                )
            } catch (e: Exception) {
                GarmentAnalysisOutcome.Error(
                    message = e.message ?: "Network unavailable.",
                    isHttpRejection = false
                )
            }
        }

    suspend fun analyzeGarment(bitmap: Bitmap): GarmentAnalysisResult? =
        when (val outcome = analyzeGarmentOutcome(bitmap)) {
            is GarmentAnalysisOutcome.Result -> outcome.analysis
            is GarmentAnalysisOutcome.Error -> null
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
    imageUri = BackendRepository.resolveMediaUrl(imageUrl)
)

private inline fun <reified T : Enum<T>> enumValueOr(raw: String, fallback: T): T =
    runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
