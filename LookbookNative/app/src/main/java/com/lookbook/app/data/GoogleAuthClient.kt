package com.lookbook.app.data

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

/**
 * Handles Google Sign-In via Android Credential Manager and authenticates
 * the resulting Google ID token with Firebase Authentication.
 */
object GoogleAuthClient {

    /**
     * Launches the Google account picker and signs in to Firebase Auth.
     * Returns `Result.success(email to displayName)` on success.
     */
    suspend fun signIn(activityContext: Context): Result<Pair<String, String?>> {
        val firebaseReady = FirebaseApp.getApps(activityContext).isNotEmpty() ||
            FirebaseApp.initializeApp(activityContext) != null
        if (!firebaseReady) {
            return Result.failure(
                IllegalStateException(
                    "Firebase is not configured yet. Add google-services.json to LookbookNative/app/ and rebuild."
                )
            )
        }

        val webClientIdRes = activityContext.resources.getIdentifier(
            "default_web_client_id",
            "string",
            activityContext.packageName
        )
        val webClientId = if (webClientIdRes != 0) activityContext.getString(webClientIdRes) else ""
        if (webClientId.isBlank()) {
            return Result.failure(
                IllegalStateException(
                    "Missing Web Client ID. Enable Google Sign-In in Firebase Console and update google-services.json."
                )
            )
        }

        return try {
            val credentialManager = CredentialManager.create(activityContext)
            val result = try {
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(webClientId)
                    .setAutoSelectEnabled(false)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()
                credentialManager.getCredential(request = request, context = activityContext)
            } catch (_: NoCredentialException) {
                val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(webClientId).build()
                val fallbackRequest = GetCredentialRequest.Builder()
                    .addCredentialOption(signInWithGoogleOption)
                    .build()
                credentialManager.getCredential(request = fallbackRequest, context = activityContext)
            }

            val credential = result.credential
            if (credential !is CustomCredential ||
                credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                return Result.failure(IllegalStateException("Unexpected credential type returned."))
            }

            val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
            val firebaseCredential = GoogleAuthProvider.getCredential(
                googleIdTokenCredential.idToken,
                null
            )
            val authResult = FirebaseAuth.getInstance()
                .signInWithCredential(firebaseCredential)
                .await()

            val user = authResult.user
            val email = user?.email
            if (email.isNullOrBlank()) {
                Result.failure(IllegalStateException("Google account did not return an email address."))
            } else {
                Result.success(email to user.displayName)
            }
        } catch (_: GetCredentialCancellationException) {
            Result.failure(IllegalStateException("Google sign-in was cancelled."))
        } catch (_: NoCredentialException) {
            Result.failure(
                IllegalStateException(
                    "No Google account available on this device. Add one in Settings or log in with email."
                )
            )
        } catch (e: GetCredentialException) {
            Result.failure(IllegalStateException(e.localizedMessage ?: "Google sign-in failed."))
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.localizedMessage ?: "Firebase Google sign-in failed."))
        }
    }

    suspend fun signOut(context: Context) {
        try {
            if (FirebaseApp.getApps(context).isNotEmpty()) {
                FirebaseAuth.getInstance().signOut()
            }
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        } catch (_: Exception) {
            // Best-effort cleanup.
        }
    }
}
