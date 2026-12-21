# LOOKBOOK Native — Android Studio Preview Edition

Native Kotlin + Jetpack Compose version of your LOOKBOOK app.
Open **this folder** in Android Studio to get Compose `@Preview` panels.

## Open in Android Studio

1. Android Studio > **File > Open** > select `LookbookNative` folder
2. Let Gradle sync (uses Gradle 8.14.3 + AGP 8.13.0 — same as your Capacitor project, SDK already at `C:\Users\Nikhil\AppData\Local\Android\Sdk`)
3. Open any screen file, e.g. `app/src/main/java/com/lookbook/app/ui/screens/WardrobeScreen.kt`
4. Click **Split / Design** view on the right → see `WardrobePreviewLight` + `WardrobePreviewDark`
5. Or open `MainActivity.kt` → `LookbookAppPreviewLight` for the full app

## Run on emulator (no preview needed)

- Select `app` run config > **Run** (Pixel 6 / API 34+ recommended)

## Screens (all 7 from app.html, each with Light + Dark @Preview)

| Route | File | Original page |
|---|---|---|
| `onboarding` | `ui/screens/OnboardingScreen.kt` | Hero + Get Started |
| `wardrobe` | `ui/screens/WardrobeScreen.kt` | Gallery + filter chips |
| `collections` | `ui/screens/CollectionsScreen.kt` | AI tagging review |
| `discover` | `ui/screens/DiscoverScreen.kt` | Recommendations |
| `outfit_detail` | `ui/screens/OutfitDetailScreen.kt` | Detail + Log as Worn |
| `login` | `ui/screens/LoginScreen.kt` | Email/password |
| `build_wardrobe` | `ui/screens/BuildWardrobeScreen.kt` | Style onboarding |

Navigation lives in `MainActivity.kt` (`NavHost`) with bottom bar in `ui/components/AppScaffold.kt`.
Theme in `ui/theme/Theme.kt` (primary #486730 etc. from your Tailwind config).
Sample data in `data/WardrobeData.kt`.

## Swap placeholders for real photos

Screens currently use tinted `CardCream` boxes + Material icons so previews work offline.
To use your real wardrobe photos (from `lookbook/www/assets/images/`):

1. Copy jpgs into `app/src/main/res/drawable/` (lowercase + underscores, e.g. `crisp_linen_shirt.jpg`)
2. In `WardrobeScreen.kt`, replace the `Icon(...)` inside the Card with:
```kotlin
Image(
  painter = painterResource(R.drawable.crisp_linen_shirt),
  contentDescription = item.name,
  modifier = Modifier.fillMaxSize(),
  contentScale = ContentScale.Crop
)
```

## Your old project still works

- Web app: `lookbook/www/` (Capacitor)
- Openable native wrapper: `lookbook/android/` (WebView, run in emulator)
- **New:** `LookbookNative/` (pure Compose, `@Preview` support) ← you are here
