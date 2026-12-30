package com.lookbook.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.min

// ─── Accounts + per-user storage ─────────────────────────────────────────────
// Local-first: accounts and profiles persist in SharedPreferences keyed by
// normalized email, and WardrobeStore keeps one isolated shelf per email.
// Cloud seam: when Firebase is added, replace the body of signUp/signIn/
// saveProfile with Firestore (users/{uid}, wardrobe subcollection) + Storage
// (wardrobe/{uid}/…), keyed by the same normalized email / Firebase UID.
// Firebase setup needed (do in console, then paste google-services.json):
//  1. Firebase console → create project → add Android app (package
//     com.lookbook.app, add your debug SHA-1 from `keytool -list`).
//  2. Authentication → Sign-in method → enable Email/Password AND Google.
//  3. Create OAuth web client ID → put it in the Credential Manager request.
//  4. Firestore + Storage → create database/bucket, add per-user rules:
//     users/{uid} readable/writable only by that uid.

object AuthSession {
    private const val PREFS = "lookbook_users"
    private const val KEY_LAST = "last_email"

    private var appContext: Context? = null
    private val mem = mutableMapOf<String, String>() // preview / no-context fallback
    private val facePhotoMem = mutableMapOf<String, Bitmap>() // JVM test / memory cache

    private val _currentEmail = MutableStateFlow<String?>(null)
    val currentEmail: StateFlow<String?> = _currentEmail.asStateFlow()

    private val _currentProfile = MutableStateFlow<UserProfile?>(null)
    val currentProfile: StateFlow<UserProfile?> = _currentProfile.asStateFlow()

    private val _currentFacePhoto = MutableStateFlow<Bitmap?>(null)
    val currentFacePhoto: StateFlow<Bitmap?> = _currentFacePhoto.asStateFlow()

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
    }

    // ── storage helpers ──
    private fun read(key: String): String? {
        val ctx = appContext
        return if (ctx != null) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null)
        } else mem[key]
    }

    private fun write(key: String, value: String?) {
        val ctx = appContext
        if (ctx != null) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
                if (value == null) remove(key) else putString(key, value)
            }.apply()
        } else {
            if (value == null) mem.remove(key) else mem[key] = value
        }
    }

    private fun userKey(email: String) = "user_" + normalizeEmail(email)

    private fun loadProfile(email: String): Pair<UserProfile, JSONObject>? {
        val raw = read(userKey(email)) ?: return null
        return try {
            val o = JSONObject(raw)
            UserProfile(
                name = o.getString("name"),
                email = o.getString("email"),
                heightCm = o.getInt("height"),
                weightKg = o.getDouble("weight").toFloat(),
                faceColorLabel = o.optString("faceLabel", ""),
                faceColorHex = o.optString("faceHex", ""),
                style = o.optString("style", "Minimalist & Neutral")
            ) to o
        } catch (e: Exception) {
            null
        }
    }

    private fun sha256(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }

    private fun avatarFile(ctx: Context, email: String): File {
        val dir = File(ctx.filesDir, "avatars")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "${sha256(normalizeEmail(email))}.jpg")
    }

    private fun resizeAvatar256(bitmap: Bitmap): Bitmap {
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val side = min(w, h)
        val x = ((w - side) / 2).coerceAtLeast(0)
        val y = ((h - side) / 2).coerceAtLeast(0)
        val cropped = if (w == h) bitmap else Bitmap.createBitmap(bitmap, x, y, side, side)
        val scaled = if (cropped.width == 256 && cropped.height == 256) {
            cropped
        } else {
            Bitmap.createScaledBitmap(cropped, 256, 256, true)
        }
        if (cropped !== bitmap && cropped !== scaled && !cropped.isRecycled) {
            cropped.recycle()
        }
        return scaled
    }

    fun saveFacePhoto(email: String, bitmap: Bitmap) {
        val key = normalizeEmail(email)
        if (key.isBlank()) return
        val ctx = appContext
        val storedBitmap = if (ctx != null) {
            val resized = resizeAvatar256(bitmap)
            try {
                val file = avatarFile(ctx, key)
                FileOutputStream(file).use { out ->
                    resized.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
            } catch (_: Exception) {
                // Keep in-memory copy if disk write fails.
            }
            resized
        } else {
            // In JVM unit tests without Android Context, avoid calling unmocked Bitmap statics.
            bitmap
        }
        facePhotoMem[key] = storedBitmap
        if (_currentEmail.value == key) {
            _currentFacePhoto.value = storedBitmap
        }
    }

    fun loadFacePhoto(email: String): Bitmap? {
        val key = normalizeEmail(email)
        if (key.isBlank()) return null
        facePhotoMem[key]?.let { return it }
        val ctx = appContext ?: return null
        val file = File(File(ctx.filesDir, "avatars"), "${sha256(key)}.jpg")
        if (!file.exists()) return null
        return try {
            BitmapFactory.decodeFile(file.absolutePath)?.also { decoded ->
                facePhotoMem[key] = decoded
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun resetMemoryForTests() {
        mem.clear()
        facePhotoMem.clear()
        _currentEmail.value = null
        _currentProfile.value = null
        _currentFacePhoto.value = null
        WardrobeStore.switchUser(null)
    }

    internal fun simulateProcessRestartForTests() {
        _currentEmail.value = null
        _currentProfile.value = null
        _currentFacePhoto.value = null
        WardrobeStore.switchUser(null)
    }

    // ── public API ──
    /**
     * Step 1 of email sign-up: registers email + password and leaves profile
     * details to be completed on CompleteProfileScreen.
     */
    fun signUpCredentials(email: String, password: String): String? {
        val key = normalizeEmail(email)
        if (!isEmailValid(key)) return "Enter a valid email address."
        if (password.length < 6) return "Password must be at least 6 characters."
        if (read(userKey(key)) != null) return "Account already exists — please log in."

        val starter = UserProfile(
            name = key.substringBefore("@").ifBlank { "Lookbook User" },
            email = key,
            heightCm = 170,
            weightKg = 65f,
            faceColorLabel = "",
            faceColorHex = "",
            style = "Minimalist & Neutral"
        )
        val o = JSONObject()
            .put("name", starter.name)
            .put("email", key)
            .put("height", starter.heightCm)
            .put("weight", starter.weightKg.toDouble())
            .put("faceLabel", "")
            .put("faceHex", "")
            .put("style", starter.style)
            .put("pass", sha256(password))
            .put("google", false)
            .put("profileComplete", false)
        write(userKey(key), o.toString())
        write(KEY_LAST, key)
        _currentEmail.value = key
        _currentProfile.value = starter
        _currentFacePhoto.value = loadFacePhoto(key)
        WardrobeStore.switchUser(key)
        return null
    }

    /**
     * Step 2: saves full profile details (name, height, weight, face scan, style)
     * after either email sign-up or first-time Google Sign-In.
     */
    fun updateProfile(profile: UserProfile): String? {
        val key = normalizeEmail(profile.email)
        val validationError = validateProfile(
            name = profile.name,
            heightCm = profile.heightCm,
            weightKg = profile.weightKg,
            faceHex = profile.faceColorHex,
            requireFaceHex = true
        )
        if (validationError != null) return validationError

        val existingObj = loadProfile(key)?.second ?: JSONObject()
        val o = existingObj
            .put("name", profile.name.trim())
            .put("email", key)
            .put("height", profile.heightCm)
            .put("weight", profile.weightKg.toDouble())
            .put("faceLabel", profile.faceColorLabel)
            .put("faceHex", profile.faceColorHex)
            .put("style", profile.style)
            .put("profileComplete", true)
        write(userKey(key), o.toString())
        write(KEY_LAST, key)
        val updated = profile.copy(name = profile.name.trim(), email = key)
        _currentEmail.value = key
        _currentProfile.value = updated
        _currentFacePhoto.value = loadFacePhoto(key)
        WardrobeStore.switchUser(key)
        return null
    }

    fun isCurrentProfileComplete(): Boolean {
        val email = _currentEmail.value ?: return false
        val (profile, obj) = loadProfile(email) ?: return false
        return if (obj.has("profileComplete")) {
            obj.optBoolean("profileComplete", false)
        } else {
            profile.faceColorHex.isNotBlank()
        }
    }

    /** Returns null on success, otherwise an error message for the UI. */
    fun signUp(profile: UserProfile, password: String): String? {
        val key = normalizeEmail(profile.email)
        if (read(userKey(key)) != null) return "Account already exists — please log in."
        val errs = validateSignup(
            profile.name, key, password,
            profile.heightCm, profile.weightKg, profile.faceColorHex
        )
        if (errs.isNotEmpty()) return errs.first()
        val o = JSONObject()
            .put("name", profile.name.trim())
            .put("email", key)
            .put("height", profile.heightCm)
            .put("weight", profile.weightKg.toDouble())
            .put("faceLabel", profile.faceColorLabel)
            .put("faceHex", profile.faceColorHex)
            .put("style", profile.style)
            .put("pass", sha256(password))
            .put("google", false)
        write(userKey(key), o.toString())
        write(KEY_LAST, key)
        _currentEmail.value = key
        _currentProfile.value = profile.copy(email = key)
        _currentFacePhoto.value = loadFacePhoto(key)
        WardrobeStore.switchUser(key)
        return null
    }

    /** Returns null on success, otherwise an error message for the UI. */
    fun signIn(email: String, password: String): String? {
        val key = normalizeEmail(email)
        val (profile, o) = loadProfile(key)
            ?: return "No account for this email — create one first."
        if (o.optBoolean("google", false) && o.optString("pass", "").isEmpty()) {
            return "This account uses Google — tap Continue with Google."
        }
        if (o.optString("pass", "") != sha256(password)) return "Wrong password."
        write(KEY_LAST, key)
        _currentEmail.value = key
        _currentProfile.value = profile
        _currentFacePhoto.value = loadFacePhoto(key)
        WardrobeStore.switchUser(key)
        return null
    }

    /**
     * Signs in or provisions a local profile for a Firebase-authenticated Google user.
     * Returns null on success, otherwise an error message for the UI.
     */
    fun signInWithGoogle(email: String, displayName: String?): String? {
        val key = normalizeEmail(email)
        if (!isEmailValid(key)) return "Google account did not provide a valid email."
        val existing = loadProfile(key)
        val profile = if (existing != null) {
            val (loaded, obj) = existing
            if (!obj.optBoolean("google", false)) {
                obj.put("google", true)
                write(userKey(key), obj.toString())
            }
            loaded
        } else {
            val fallbackName = key.substringBefore("@").ifBlank { "Lookbook User" }
            val resolvedName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackName
            val created = UserProfile(
                name = resolvedName,
                email = key,
                heightCm = 170,
                weightKg = 65f,
                faceColorLabel = "",
                faceColorHex = "",
                style = "Minimalist & Neutral"
            )
            val o = JSONObject()
                .put("name", created.name)
                .put("email", key)
                .put("height", created.heightCm)
                .put("weight", created.weightKg.toDouble())
                .put("faceLabel", created.faceColorLabel)
                .put("faceHex", created.faceColorHex)
                .put("style", created.style)
                .put("pass", "")
                .put("google", true)
                .put("profileComplete", false)
            write(userKey(key), o.toString())
            created
        }
        write(KEY_LAST, key)
        _currentEmail.value = key
        _currentProfile.value = profile
        _currentFacePhoto.value = loadFacePhoto(key)
        WardrobeStore.switchUser(key)
        return null
    }

    fun signOut() {
        appContext?.let { ctx ->
            try {
                if (FirebaseApp.getApps(ctx).isNotEmpty()) {
                    FirebaseAuth.getInstance().signOut()
                }
            } catch (_: Exception) {
                // Ignore in unit tests or when Firebase is not configured.
            }
        }
        write(KEY_LAST, null)
        _currentEmail.value = null
        _currentProfile.value = null
        _currentFacePhoto.value = null
        WardrobeStore.switchUser(null)
    }

    /** Re-login from the last session (call after init in MainActivity). */
    fun restoreLast(): Boolean {
        val last = read(KEY_LAST) ?: return false
        val normalized = normalizeEmail(last)
        val (profile, _) = loadProfile(normalized) ?: return false
        _currentEmail.value = normalized
        _currentProfile.value = profile
        _currentFacePhoto.value = loadFacePhoto(normalized)
        WardrobeStore.switchUser(normalized)
        return true
    }

    /**
     * Authenticates email/password with Firebase Auth when configured, then syncs
     * local session + backend profile, falling back to local SharedPreferences.
     */
    suspend fun signInEmailWithFirebase(email: String, password: String): String? {
        val key = normalizeEmail(email)
        val ctx = appContext
        val firebaseReady = ctx != null && try {
            FirebaseApp.getApps(ctx).isNotEmpty() || FirebaseApp.initializeApp(ctx) != null
        } catch (_: Exception) {
            false
        }

        if (firebaseReady) {
            try {
                FirebaseAuth.getInstance().signInWithEmailAndPassword(key, password).await()
                val remoteProfile = BackendRepository.fetchMe()
                if (remoteProfile != null) {
                    updateProfile(remoteProfile)
                    return null
                }
                // Local profile may already exist; if not, provision minimal starter.
                if (loadProfile(key) == null) {
                    signUpCredentials(key, password)
                } else {
                    val (profile, _) = loadProfile(key)!!
                    write(KEY_LAST, key)
                    _currentEmail.value = key
                    _currentProfile.value = profile
                    _currentFacePhoto.value = loadFacePhoto(key)
                    WardrobeStore.switchUser(key)
                }
                return null
            } catch (e: Exception) {
                // If user only exists locally (pre-Firebase account), allow local login fallback.
                if (loadProfile(key) != null) {
                    return signIn(key, password)
                }
                return e.localizedMessage ?: "Firebase email login failed."
            }
        }
        return signIn(key, password)
    }

    /**
     * Registers email/password with Firebase Auth when configured, plus local credentials.
     */
    suspend fun signUpEmailWithFirebase(email: String, password: String): String? {
        val key = normalizeEmail(email)
        if (!isEmailValid(key)) return "Enter a valid email address."
        if (password.length < 6) return "Password must be at least 6 characters."

        val ctx = appContext
        val firebaseReady = ctx != null && try {
            FirebaseApp.getApps(ctx).isNotEmpty() || FirebaseApp.initializeApp(ctx) != null
        } catch (_: Exception) {
            false
        }

        if (firebaseReady) {
            try {
                FirebaseAuth.getInstance().createUserWithEmailAndPassword(key, password).await()
            } catch (e: Exception) {
                return e.localizedMessage ?: "Firebase sign-up failed."
            }
        }
        return signUpCredentials(key, password)
    }

    suspend fun syncCurrentProfileToBackend(
        syncer: suspend (UserProfile) -> UserProfile? = BackendRepository::syncUser
    ): UserProfile? {
        val profile = _currentProfile.value ?: return null
        return syncer(profile)
    }
}
