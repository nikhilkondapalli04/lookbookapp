package com.lookbook.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lookbook.app.ui.theme.LookbookTheme

// PAGE: Login — email login + Continue with Google + link to sign-up (profile).
// onLogin returns an error message or null on success (caller navigates Home).
@Composable
fun LoginScreen(
    onLogin: suspend (String, String) -> String? = { _, _ -> null },
    onGoSignup: () -> Unit = {},
    onGoogle: suspend () -> String? = { null }
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var attempted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var loginLoading by remember { mutableStateOf(false) }
    var googleError by remember { mutableStateOf<String?>(null) }
    var googleLoading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val emailValid = email.contains("@") && email.contains(".")
    val passwordValid = password.length >= 6

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(48.dp))
        Text("LOOKBOOK", fontSize = 28.sp, letterSpacing = 4.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        Text("Welcome back. Log in to your curated wardrobe.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
        Spacer(Modifier.height(24.dp))

        OutlinedButton(
            onClick = {
                if (!googleLoading) {
                    googleError = null
                    googleLoading = true
                    scope.launch {
                        googleError = onGoogle()
                        googleLoading = false
                    }
                }
            },
            enabled = !googleLoading,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(26.dp)
        ) {
            if (googleLoading) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.padding(4.dp))
                Text("Signing in with Google...")
            } else {
                Icon(Icons.Filled.AccountCircle, contentDescription = null)
                Spacer(Modifier.padding(4.dp))
                Text("Continue with Google")
            }
        }
        if (googleError != null) {
            Spacer(Modifier.height(8.dp))
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Text(
                    googleError!!,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("— or log in with email —", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(12.dp))

        Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(24.dp)) {
                Text("EMAIL ADDRESS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = email, onValueChange = { email = it; error = null },
                    placeholder = { Text("you@example.com") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp),
                    isError = attempted && !emailValid,
                    supportingText = {
                        if (attempted && !emailValid) Text("Enter a valid email address")
                    }
                )
                Spacer(Modifier.height(16.dp))
                Text("PASSWORD", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = password, onValueChange = { password = it; error = null },
                    placeholder = { Text("••••••••") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp),
                    isError = attempted && !passwordValid,
                    supportingText = {
                        if (attempted && !passwordValid) Text("Password must be at least 6 characters")
                    }
                )
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(error!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = {
                        attempted = true
                        if (emailValid && passwordValid && !loginLoading) {
                            loginLoading = true
                            error = null
                            scope.launch {
                                error = onLogin(email.trim(), password)
                                loginLoading = false
                            }
                        }
                    },
                    enabled = email.isNotBlank() && password.isNotBlank() && !loginLoading,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(26.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) { Text(if (loginLoading) "Logging in..." else "Log In") }
            }
        }
        Spacer(Modifier.height(16.dp))
        var resetStatus by remember { mutableStateOf<String?>(null) }
        TextButton(onClick = {
            if (!emailValid) resetStatus = "Enter your email above first."
            else runCatching {
                com.google.firebase.auth.FirebaseAuth.getInstance().sendPasswordResetEmail(email.trim())
                    .addOnCompleteListener {
                        resetStatus = if (it.isSuccessful) "If your account supports password reset, check your email."
                        else "Could not send the reset request. Check your connection."
                    }
            }.onFailure { resetStatus = "Password reset is unavailable." }
        }) { Text("Forgot password?") }
        resetStatus?.let { Text(it) }
        PrivacyLink()
        TextButton(onClick = onGoSignup) { Text("New here? Sign up & build your profile") }
    }
}

@Preview(showBackground = true, name = "Login - Light")
@Composable
fun LoginPreviewLight() {
    LookbookTheme(darkTheme = false) { LoginScreen() }
}

@Preview(showBackground = true, name = "Login - Dark")
@Composable
fun LoginPreviewDark() {
    LookbookTheme(darkTheme = true) { LoginScreen() }
}

@Composable
internal fun PrivacyLink() {
    val handler = androidx.compose.ui.platform.LocalUriHandler.current
    var failed by remember { mutableStateOf(false) }
    val url = com.lookbook.app.BuildConfig.BACKEND_BASE_URL + "privacy"
    TextButton(onClick = { failed = runCatching { handler.openUri(url) }.isFailure }) {
        Text("Privacy and account deletion")
    }
    if (failed) Text(url)
}
