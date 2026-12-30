# MIde project notes

## CI
- `.github/workflows/build-debug-apk.yml`: GitHub workflow that checks out code, sets up Gradle with `gradle/actions/setup-gradle@v4`, and builds the debug variant using the JDK + Android SDK tools preinstalled on the runner (`gradle :app:assembleDebug`), then uploads `app/build/outputs/apk/debug/app-debug.apk` as the `mide-debug-apk` artifact.
- Manifest fix (build-breaking): `app/src/main/AndroidManifest.xml` intent filter uses `<data android:scheme="${appAuthRedirectScheme}" ...>`, whose `appAuthRedirectScheme` manifest placeholder is now supplied in `app/build.gradle.kts` defaultConfig from the scheme of the `GITHUB_OAUTH_REDIRECT` redirect URI (`mide://oauth/github`); previously the build failed with AAPT "requires a placeholder substitution but no value for <appAuthRedirectScheme>".
