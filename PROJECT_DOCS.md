# LOOKBOOK - AI Fashion & Wardrobe App
## Project Documentation

---

## 📱 Project Overview
**App Name:** LOOKBOOK  
**Type:** AI-powered fashion & wardrobe management  
**Current State:** Single-page HTML application (SPA) with 7 views  
**Target Platforms:** iOS, Android (via Capacitor)  
**Tech Stack:** HTML, Tailwind CSS, Vanilla JS (ES6 modules)

---

## 🏗 Current Architecture (app.html)

### Pages/Views (7 total)
| Page ID | Route | Description |
|---------|-------|-------------|
| `onboarding` | `/` | Hero landing page with "Get Started" CTA |
| `wardrobe` | `/wardrobe` | My Wardrobe gallery with filter chips (All/Tops/Bottoms/Outerwear) |
| `collections` | `/collections` | AI item-tagging review (category, color, material) |
| `discover` | `/discover` | AI outfit recommendations with weather context |
| `outfit-detail` | `/outfit-detail` | Detailed outfit view with "Log as Worn" action |
| `login` | `/login` | Email/password authentication |
| `build-wardrobe` | `/build-wardrobe` | Style preference onboarding (3 aesthetics) |

### Navigation
- **Desktop:** Sticky header with 4 nav links + theme toggle + profile button
- **Mobile:** Fixed bottom nav bar (4 icons: Home, Wardrobe, Discover, Collections)
- **Routing:** Client-side SPA via `showPage(pageId)` function

### Key Features Implemented
- Dark/Light mode toggle (persisted via localStorage)
- Responsive design (mobile-first, breakpoints at md/lg)
- Tailwind CSS with custom design system (colors, fonts)
- Google Fonts: Playfair Display (display), Inter (body)
- Material Symbols Outlined icons
- Smooth page transitions (opacity 0.25s)

### External Dependencies (CDN)
- Tailwind CSS + Forms + Container Queries plugins
- Google Fonts (Inter, Playfair Display, Material Symbols)
- All images hosted on Googleusercontent (aida-public)

---

## 🎯 Mobile Conversion Plan: Capacitor Approach

### Phase 1: Project Setup
- [x] Initialize Capacitor project (`npm init @capacitor/app lookbook`)
- [x] Install dependencies: `@capacitor/core`, `@capacitor/cli`, `@capacitor/ios`, `@capacitor/android`
- [x] Add platforms: `npx cap add ios`, `npx cap add android`
- [x] Configure `capacitor.config.json` (appId: com.lookbook.app, appName: lookbook, webDir: www)

### Phase 2: Code Migration
- [x] Move `app.html` → `www/index.html`
- [x] Extract inline `<style>` → `www/styles/main.css`
- [x] Extract inline `<script>` → `www/js/app.js` (ES6 modules)
- [x] Download/localize all CDN assets:
  - [x] Tailwind CSS (build locally via PostCSS v4 + @tailwindcss/postcss)
  - [x] Google Fonts (self-host via `@font-face` - Inter, Playfair Display)
  - [x] Material Symbols Outlined (self-host via `@font-face`)
- [x] Replace external image URLs with local assets

### Phase 3: Capacitor Plugins (Native Features)
| Feature | Plugin | Purpose | Status |
|---------|--------|---------|--------|
| Camera/Gallery | `@capacitor/camera` | Add wardrobe items via photo | ✅ Installed & synced |
| File System | `@capacitor/filesystem` | Store wardrobe images locally | ✅ Installed & synced |
| Preferences | `@capacitor/preferences` | Persist theme, auth, user prefs | ✅ Installed & synced |
| Push Notifications | `@capacitor/push-notifications` | Daily outfit reminders | ✅ Installed & synced |
| Local Notifications | `@capacitor/local-notifications` | Weather-based outfit alerts | ✅ Installed & synced |
| Haptics | `@capacitor/haptics` | Feedback on interactions | ✅ Installed & synced |
| Status Bar | `@capacitor/status-bar` | Theme-aware status bar | ✅ Installed & synced |
| Splash Screen | `@capacitor/splash-screen` | Branded launch screen | ✅ Installed & synced |

### Phase 4: Platform Configuration
- **iOS:** `Info.plist` permissions (camera, photos), signing, icons ✅
- **Android:** `AndroidManifest.xml` permissions, adaptive icons, keystore ✅
- **Shared:** App icons, splash screens, deep linking ✅

### Phase 5: Build & Test
- [x] `npx cap sync` - copy web assets to native projects
- [ ] `npx cap open ios` - test in Xcode simulator/device
- [ ] `npx cap open android` - test in Android Studio emulator/device
- [ ] Fix platform-specific issues (safe areas, keyboard handling, etc.)

### Phase 6: App Store Preparation
- [ ] App Store Connect / Play Console setup
- [ ] Privacy policy, App Store screenshots, metadata
- [ ] TestFlight / Internal Testing
- [ ] Production build & submission

---

## 📦 File Structure (Current)
```
lookbook/
├── capacitor.config.json
├── package.json
├── tailwind.config.js
├── postcss.config.js
├── www/
│   ├── index.html
│   ├── styles/
│   │   ├── main.css
│   │   └── tailwind.css
│   ├── js/
│   │   ├── app.js
│   │   ├── native.js
│   │   └── api.js
│   ├── assets/
│   │   ├── fonts/
│   │   │   ├── fonts.css
│   │   │   ├── material-symbols.css
│   │   │   ├── Inter-{Regular,Medium,SemiBold}.ttf
│   │   │   ├── PlayfairDisplay-{Regular,Medium,SemiBold,Italic}.ttf
│   │   │   └── MaterialSymbolsOutlined.ttf
│   │   └── images/
│   │       ├── hero-bg.jpg
│   │       ├── crisp-linen-shirt.jpg
│   │       ├── tailored-trousers.jpg
│   │       ├── chunky-knit-sweater.jpg
│   │       ├── classic-trench.jpg
│   │       └── sage-green-blazer.jpg
├── ios/
│   └── App/
└── android/
    └── app/
```

---

## 🔄 Development Workflow
1. Edit files in `www/`
2. Run `npx cap sync` to propagate to native projects
3. Test in `npx cap run ios --target="iPhone 15"` or `npx cap run android`
4. For native code changes: open Xcode/Android Studio via `npx cap open ios/android`

---

## 📝 Notes & Decisions
- **No framework rewrite** - Keep vanilla JS to minimize changes
- **Tailwind CLI** - Build CSS locally instead of CDN
- **Offline-first** - Cache assets via Service Worker (PWA capabilities)
- **Image strategy** - Download wardrobe images to local filesystem on first load
- **Auth** - Start with localStorage mock, integrate Firebase/Auth0 later

---

## 🐛 Known Issues / TODOs
- [ ] Mobile bottom nav doesn't highlight active state correctly
- [ ] No keyboard handling for forms (login, build-wardrobe)
- [ ] Images not optimized (large file sizes)
- [ ] No loading states for page transitions
- [ ] Accessibility: missing ARIA labels, focus management
- [ ] Form validation only HTML5, no custom error messages
- [x] iOS/Android permissions not configured (camera, photos, notifications)
- [x] App icons & splash screens not customized

---

## 📅 Progress Log

### 2026-09-29 - Project Initiated
- Analyzed existing `app.html` (570+ lines)
- Identified 7-page SPA structure
- Documented current architecture
- Selected Capacitor as mobile wrapper
- Created this documentation file

### 2026-09-29 - Phase 1 & 2 Complete
- Initialized Capacitor project in `lookbook/` directory
- Installed @capacitor/core, @capacitor/cli, @capacitor/ios, @capacitor/android
- Added iOS platform (`npx cap add ios`) - Xcode project created
- Added Android platform (`npx cap add android`) - Gradle project created
- Configured `capacitor.config.json` (appId: com.lookbook.app, webDir: www)
- Copied `app.html` → `www/index.html`
- Extracted inline CSS → `www/styles/main.css`
- Extracted inline JS → `www/js/app.js`
- Updated `index.html` to reference external CSS/JS
- Ran `npx cap sync` - assets copied to both native projects
- Verified file structure matches target

### 2026-09-29 - Phase 2 CDN Localization Complete
- Installed Tailwind CSS v4, @tailwindcss/postcss, @tailwindcss/forms, @tailwindcss/container-queries
- Created `tailwind.config.js` and `postcss.config.js` for local Tailwind build
- Built Tailwind CSS locally: `npm run build:css` → `www/styles/main.css`
- Removed Tailwind CDN script and inline tailwind-config from `index.html`
- Downloaded Google Fonts CSS and font files (Inter 400/500/600, Playfair Display 400/500/600 italic/normal)
- Created local `www/assets/fonts/fonts.css` with `@font-face` for self-hosted fonts
- Downloaded Material Symbols Outlined variable font
- Created local `www/assets/fonts/material-symbols.css` with `@font-face`
- Updated `index.html` to reference local font CSS files
- Mapped custom font classes to Tailwind v4 built-ins:
  - `font-display-lg` → `font-serif` (Playfair Display)
  - `font-body-lg`, `font-body-md`, `font-label-md` → `font-sans` (Inter)
- Added custom `font-serif` utility in Tailwind layer
- Ran `npx cap sync` - all assets (fonts, CSS, JS) copied to iOS/Android projects

### 2026-09-29 - Phase 2 Image Localization Complete
- Downloaded 6 unique wardrobe images from Googleusercontent to `www/assets/images/`:
  - hero-bg.jpg (onboarding hero background)
  - crisp-linen-shirt.jpg (used 4x across pages)
  - tailored-trousers.jpg (used 3x across pages)
  - chunky-knit-sweater.jpg
  - classic-trench.jpg
  - sage-green-blazer.jpg
- Updated all 10 `<img>` src attributes in `index.html` to reference local paths
- Ran `npx cap sync` - images copied to iOS/Android native projects
- **Zero external CDN dependencies remain** - fully offline-capable

### 2026-09-29 - Phase 3 Capacitor Plugins Complete
- Installed 8 native plugins:
  - @capacitor/camera - photo capture & gallery picker
  - @capacitor/filesystem - local image storage (wardrobe)
  - @capacitor/preferences - persistent key-value (theme, auth, prefs)
  - @capacitor/push-notifications - remote outfit reminders
  - @capacitor/local-notifications - offline weather alerts
  - @capacitor/haptics - tactile feedback
  - @capacitor/status-bar - theme-aware status bar
  - @capacitor/splash-screen - branded launch
- Created `www/js/native.js` - unified wrapper for all plugins with fallbacks
- Created `www/js/api.js` - wardrobe/outfit data layer with mock data
- Updated `www/js/app.js` to use ES modules, integrate API & Native
- Changed `index.html` script to `type="module"` for ES imports
- Ran `npx cap sync` - all plugins & JS modules copied to iOS/Android

### 2026-09-29 - Phase 4 Platform Configuration Complete
**iOS:**
- Updated `Info.plist`: Camera, Photo Library, Push Notifications permissions
- Set `CFBundleDisplayName` to "LOOKBOOK"
- Generated 18 app icon sizes (20x20 through 1024x1024) from wardrobe image
- Generated 12 splash screen sizes for all iPhone/iPad models from hero image
- Updated `Assets.xcassets/AppIcon.appiconset/Contents.json` and `Splash.imageset/Contents.json`

**Android:**
- Updated `AndroidManifest.xml`: Camera, Storage, Notifications, Vibrate, Boot permissions
- Added FileProvider for camera images
- Added deep linking support (`lookbook://` scheme)
- Created notification channel config
- Generated adaptive icons for all densities (mdpi through xxxhdpi)
- Created notification icons
- Updated `styles.xml` with MaterialComponents theme + SplashScreen API
- Created `colors.xml` with brand colors
- Updated `strings.xml` with "LOOKBOOK" app name

**Shared:**
- Updated `capacitor.config.json` with plugin configs (SplashScreen, StatusBar, Camera, PushNotifications, LocalNotifications)
- Ran `npx cap sync` - all platform configs propagated

---
*Update this file after every significant change.*