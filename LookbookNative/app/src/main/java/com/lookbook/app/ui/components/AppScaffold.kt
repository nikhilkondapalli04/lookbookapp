package com.lookbook.app.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.lookbook.app.ui.navigation.Routes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScaffold(
    currentRoute: String?,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onNavigate: (String) -> Unit,
    onProfileClick: () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    // Bottom bar shows only on the signed-in tabs — never on onboarding/login/signup.
    val showBottomBar = currentRoute in listOf(
        Routes.WARDROBE, Routes.DISCOVER, Routes.COLLECTIONS
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "LOOKBOOK",
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 4.sp,
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                },
                actions = {
                    IconButton(onClick = onToggleTheme) {
                        Icon(
                            imageVector = if (darkTheme) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                            contentDescription = "Toggle theme"
                        )
                    }
                    IconButton(onClick = onProfileClick) {
                        Icon(Icons.Filled.Person, contentDescription = "Profile")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentRoute == Routes.ONBOARDING,
                        onClick = { onNavigate(Routes.ONBOARDING) },
                        icon = { Icon(Icons.Filled.Home, contentDescription = "Home") },
                        label = { Text("Home") }
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.WARDROBE,
                        onClick = { onNavigate(Routes.WARDROBE) },
                        icon = { Icon(Icons.Filled.Upload, contentDescription = "Wardrobe") },
                        label = { Text("Gallery") }
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.DISCOVER,
                        onClick = { onNavigate(Routes.DISCOVER) },
                        icon = { Icon(Icons.Filled.AutoAwesome, contentDescription = "Discover") },
                        label = { Text("Discover") }
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.COLLECTIONS,
                        onClick = { onNavigate(Routes.COLLECTIONS) },
                        icon = { Icon(Icons.Filled.GridView, contentDescription = "Collections") },
                        label = { Text("Saved") }
                    )
                }
            }
        },
        content = content
    )
}
