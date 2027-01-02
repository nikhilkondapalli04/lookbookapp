package com.lookbook.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lookbook.app.data.isEmailValid
import com.lookbook.app.data.normalizeEmail
import com.lookbook.app.ui.theme.LookbookTheme
import kotlinx.coroutines.launch

// PAGE: Create Account — Continue with Google or sign up with email & password.
// After account creation, the user completes their profile on CompleteProfileScreen.
@Composable
fun BuildWardrobeScreen(
    initialEmail: String = "",
    onComplete: suspend (email: String, password: String) -> String? = { _, _ -> null },
    onBackToLogin: () -> Unit = {},
    onGoogle: suspend () -> String? = { null }
) {
    var email by remember(initialEmail) { mutableStateOf(initialEmail) }
    var password by remember { mutableStateOf("") }
    var attempted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var signupLoading by remember { mutableStateOf(false) }
    var googleError by remember { mutableStateOf<String?>(null) }
    var googleLoading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val emailValid = isEmailValid(email)
    val passwordValid = password.length >= 6

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(40.dp))
        Text(
            "LOOKBOOK",
            fontSize = 26.sp,
            letterSpacing = 4.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text("Create Account", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(
            "Sign up with Google or email — your wardrobe shelf lives under your email.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp
        )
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
        Spacer(Modifier.height(16.dp))
        Text(
            "— or create with email —",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))

        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(Modifier.padding(24.dp)) {
                Text(
                    "EMAIL ADDRESS",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it; error = null },
                    placeholder = { Text("you@example.com") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    isError = attempted && !emailValid,
                    supportingText = {
                        if (attempted && !emailValid) Text("Enter a valid email address")
                    }
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "PASSWORD",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; error = null },
                    placeholder = { Text("Min 6 characters") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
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
                        if (emailValid && passwordValid && !signupLoading) {
                            signupLoading = true
                            error = null
                            scope.launch {
                                error = onComplete(normalizeEmail(email), password)
                                signupLoading = false
                            }
                        }
                    },
                    enabled = email.isNotBlank() && password.isNotBlank() && !signupLoading,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(26.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) { Text(if (signupLoading) "Creating account..." else "Create Account & Continue") }
            }
        }
        Spacer(Modifier.height(16.dp))
        PrivacyLink()
        TextButton(onClick = onBackToLogin) { Text("Already have an account? Log in") }
        Spacer(Modifier.height(24.dp))
    }
}

@Preview(showBackground = true, name = "BuildWardrobe - Light")
@Composable
fun BuildWardrobePreviewLight() {
    LookbookTheme(darkTheme = false) { BuildWardrobeScreen() }
}

@Preview(showBackground = true, name = "BuildWardrobe - Dark")
@Composable
fun BuildWardrobePreviewDark() {
    LookbookTheme(darkTheme = true) { BuildWardrobeScreen() }
}
