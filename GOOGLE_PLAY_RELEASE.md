# Lookbook Google Play release checklist

The Android package is com.lookbook.app. The public API base is https://lookbook-eight-indol.vercel.app/.
Use a staging backend and disposable test accounts for deletion and provider tests. Never send production keys, ID tokens, passwords or signing files in chat.

## 1. Verify the local checkout

Use a regular PowerShell window on the development PC. No administrator rights, Git ACL changes or directory sharing are needed.
Install Android SDK Platform 36 and build tools in Android Studio's SDK Manager. Use JDK 17.
If the SDK is in a custom directory, set sdk.dir in LookbookNative/local.properties to the correct path using forward slashes.
Keep all other local settings intact. Use app/google-services.json for the correct Firebase package.

~~~powershell
Set-Location 'C:\Users\Nikhil\Desktop\open code'
git status --short
git diff --check
Set-Location LookbookBackend
.\.venv\Scripts\python.exe -m pytest -q -rs
Set-Location ..\LookbookNative
.\gradlew.bat testDebugUnitTest testReleaseUnitTest lintRelease bundleRelease
.\gradlew.bat connectedDebugAndroidTest
~~~

If Windows locks lint jars in app/build, skip clean and run the following from LookbookNative. The alternate build uses build/isolated-app and leaves the default build directory untouched.

~~~powershell
.\gradlew.bat --no-daemon "-PisolatedBuild=true" testDebugUnitTest testReleaseUnitTest lintRelease assembleDebug bundleRelease
~~~

Run connectedDebugAndroidTest with a connected emulator or a test phone. A build without signing configuration may be unsigned. Do not upload it.
If pytest cannot start, create a separate Python 3.12 environment, install LookbookBackend/requirements.txt and run python -m pytest -q -rs.
Check the lint report and run a release build on physical devices before rollout.

## 2. Review and push a branch

Run from the repository root. Check the existing origin points to your repository. The following includes earlier pending Lookbook edits and leaves unrelated root photo deletions unstaged.

~~~powershell
git branch --show-current
git remote get-url origin
git switch -c release/lookbook-play-1
git add -- .gitignore GOOGLE_PLAY_RELEASE.md LookbookBackend/app LookbookBackend/scripts LookbookBackend/sql/release_checks.sql LookbookBackend/tests LookbookBackend/vercel.json LookbookNative/tools/AccessoryFixtures.java LookbookNative/app/src LookbookNative/build.gradle LookbookNative/app/build.gradle LookbookNative/app/proguard-rules.pro
git diff --cached --check
git diff --cached --stat
git diff --cached --name-only
git ls-files --error-unmatch LookbookBackend/app/ml/artifacts/garment_classifier.npz LookbookBackend/app/ml/lite.py LookbookBackend/app/ml/numpy_model.py LookbookBackend/tests/cifar_samples.py
~~~

Review the staged changes in your editor. Stop if you see credentials, personal photos, signing files or unrelated changes. Unstage specific files using git restore --staged -- followed by the filename. After review run the following.

~~~powershell
git commit -m "Harden Lookbook authentication, privacy, media handling and wardrobe sync"
git push -u origin release/lookbook-play-1
~~~

Open a pull request into main. Check whether Vercel deploys branch previews automatically before pushing. Never connect a public preview to live user data.

## 3. Backend and privacy gates

- Verify Vercel's root is LookbookBackend. Confirm packaging includes the NPZ, metadata JSON and lightweight model. Use APP_ENV=production and SUPPORT_EMAIL=nikhilkondapalli31@gmail.com. Set IMAGEKIT_URL_ENDPOINT to the exact CDN root used by uploads. Set credentials in the hosting dashboard only.
- Run the read-only LookbookBackend/sql/release_checks.sql in the Supabase SQL editor. Verify Supabase migrations 001 and 002, RLS, service-role isolation and cascading deletes. Inspect existing installations before applying any migration. Test two accounts against staging. Confirm a user cannot access the other account's previews, items or history.
- Confirm Firebase email/password and Google sign-in, password reset, token revocation checks and Admin permissions for account deletion. Test deletion with recent and stale logins. Check the ImageKit folder, cached delivery URLs, Supabase rows and Firebase account afterward. Exercise media and database failures and retry. Check inaccessible orphaned media and external backups before promising deletion times.
- Add shared edge request and body-size limits. The in-process API budget is per instance. Verify the host's payload limits for multipart uploads and base64 cutouts. Preview expiry is enforced on reads with opportunistic cleanup. Do not depend on serverless temporary files for durable storage.
- Verify https://lookbook-eight-indol.vercel.app/privacy and https://lookbook-eight-indol.vercel.app/delete-account in a signed-out browser after deployment. Confirm the mailbox is monitored. Publish the correct developer name, processor retention terms, privacy disclosures and deletion response times before submission. Test an external request end to end.
- Verify no optional AI calls occur with sharing disabled. Enable one provider on staging and test opt-in, opt-out, redaction and failure handling. Confirm your actual provider settings and data retention. Check generated client URLs are HTTPS.
- Test retries after interrupted uploads, concurrent item creation, sign-out during upload, low storage, background/foreground, process death, duplicate saves, offline-to-online sync and mixed wardrobes. The current offline retry runs only while Lookbook is open. Repeated uploads can leave extra CDN files. Check and clean these before release.

## 4. Sign, test and publish

- Check versionCode exceeds every earlier Play upload. In Android Studio use Build > Generate Signed Bundle / APK > Android App Bundle > app > release. Reuse the existing upload key if the package has been published. Otherwise create and back up a private upload key outside the repository. Enable Play App Signing.
- Add the Play app-signing SHA-1 and SHA-256 fingerprints to Firebase. Refresh the local Google services configuration if needed. Verify Google sign-in on the Play-installed build.
- Upload the signed AAB to Internal testing. Review bundle warnings, native library 16 KB compatibility and pre-launch reports. Test Android 8, a low-memory phone, current Android, large fonts, TalkBack, camera cancellation, rotation and image quality. Validate the minified build with real Retrofit and Gson responses.
- Prepare a 512 x 512 store icon, 1024 x 500 feature graphic, authentic phone screenshots, support email, privacy link, deletion link and reviewer access. Complete Data safety, content rating, audience, ads and app access declarations. Confirm any testing requirement shown by your Play Console.
- Merge only after checks pass. Recheck the production URLs and health status. Release to eligible testers first. Monitor login failures, crashes, ANRs, API errors and cloud costs. Pause distribution on regressions.

## Initial release notes

Organize your wardrobe with photos, review detected clothing and accessories, explore outfit combinations and track what you wear. Manage optional AI sharing and account privacy from your profile.
