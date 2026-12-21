package com.lookbook.app.data

// ─── Account profile ─────────────────────────────────────────────────────────
// Stored per email (local SharedPreferences now; Firestore document later with
// the normalized email as the document id). Pure validation lives here so it
// is unit-testable without Android.

data class UserProfile(
    val name: String,
    val email: String, // normalized (trimmed + lowercased)
    val heightCm: Int,
    val weightKg: Float,
    val faceColorLabel: String,
    val faceColorHex: String, // e.g. "#C8917A" from the face scan
    val style: String = "Minimalist & Neutral"
)

fun normalizeEmail(raw: String): String = raw.trim().lowercase()

fun isEmailValid(raw: String): Boolean {
    val e = raw.trim()
    return e.contains("@") && e.contains(".") && e.length >= 5
}

/** Returns error messages; empty means the sign-up form is valid. */
fun validateSignup(
    name: String,
    email: String,
    password: String,
    heightCm: Int?,
    weightKg: Float?,
    faceHex: String
): List<String> {
    val errors = mutableListOf<String>()
    if (name.trim().length < 2) errors += "Enter your name."
    if (!isEmailValid(email)) errors += "Enter a valid email address."
    if (password.length < 6) errors += "Password must be at least 6 characters."
    if (heightCm == null || heightCm !in 100..250) errors += "Height must be 100–250 cm."
    if (weightKg == null || weightKg !in 25f..300f) errors += "Weight must be 25–300 kg."
    if (faceHex.isBlank()) errors += "Scan your face for face colour first."
    return errors
}
