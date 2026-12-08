# AiMagic Admin for Android

AiMagic Admin is a native Android app for platform staff. It uses https://aimagicbackend.onrender.com and requires an existing AiMagic administrator or owner account.

- **Overview** shows infrastructure health, support counts, user statistics, and Gateway activity.
- **Users** supports search, limits, plan changes, account access, bulk changes, and owner role management.
- **Support** supports triage, conversations, private notes, attachments, and bulk status changes.
- **Usage** separates Gateway and legacy reporting. Owners can inspect legacy errors, trends, and CSV exports.
- **More** includes tools, app releases, appearance, and role-gated operations for provider keys, models, queues, platform settings, announcements, payments, and audit history.
- **More → Developer API** lets owners pause the beta, set or disable hourly account caps, grant Premium accounts beta access, and review or revoke developer keys.

The app uses the existing email OTP flow. When the backend advertises the dedicated mobile session, the app verifies against that slot. The published backend can still use the existing shared legacy slot until the backend changes are deployed. Gateway request history, legacy jobs, payment settings, and entitlement records retain their server-side scopes. Raw credential provisioning remains in the operator workflow.

## Install

Download the signed APK from [GitHub Releases](https://github.com/thecoatcard/AiMagic-Admin-Android/releases/latest) on Android 8.0 or newer. Allow installation from the selected file source if prompted. Open the app and sign in with a staff email. The app does not need a provider key or a web BFF secret.

Open **More → App updates** to check GitHub, see the installed and previous versions, and download an update. The app checks periodically on launch. Android asks for installation permission and confirmation. The previous version is recorded once the updater has observed an installation before the upgrade.

The Users directory, user profiles, Support and Usage retain recent results in memory for the signed-in session. Visible results sync while the app is open. Temporary network errors preserve previously loaded data. Saves refresh the affected section and keep unsent support replies in place.

The [Stitch project](https://stitch.withgoogle.com/projects/6451360320545433329) contains the four redesign concepts. The Android screens use the supported AiMagic roles, plans, ticket states and Gateway metrics.

Appearance follows the AiMagic Frontend palettes, Inter and Outfit typography, and spatial motion. The palette snapshot in `app/src/main/assets/frontend-palettes.json` comes from `AiMagicFrontend/src/app/globals.css` and `AiMagicFrontend/src/lib/theme.tsx`. Android supplies native layouts, touch feedback, and reduced-motion behavior. The bundled fonts include their OFL licenses next to the font files.

## Build and test

Use JDK 17, Android SDK platform 35, and Android build tools 35.0.0.

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
.\gradlew.bat :app:connectedDebugAndroidTest
```

The debug application has a separate package ID. Its instrumented test uses an in-process fixture for staff sign-in, navigation, permissions, support notes, queue pause, payment settings, and announcement publishing. It also checks production health and verifies unauthenticated denial from the phone. Fixture mutations stay inside the test process.

Use `build-release.ps1` to verify, sign, and optionally install a release. The script expects a PKCS12 keystore named `release.p12` with alias `aimagic-admin`, plus a matching `release-password.txt` under the supplied signing directory. Store both securely outside the project. App updates require the original signing key.

## Publish an update

1. Advance `versionName` and `versionCode` in `app/build.gradle.kts`. Keep the version name in `MAJOR.MINOR.PATCH` format and increase the version code.
2. Run `build-release.ps1` with the original signing key.
3. Publish a stable GitHub release with tag `vMAJOR.MINOR.PATCH` and attach `dist/AiMagic-Admin-MAJOR.MINOR.PATCH.apk`. Add release notes, then mark the release as latest.
4. Verify GitHub reports a SHA-256 asset digest. The app verifies that digest, the app package, the version, and its signing certificate before opening Android’s installer.
