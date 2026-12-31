# MIde project notes

## Build tooling
- Version catalog: `gradle/libs.versions.toml` is the single place for plugin and library versions; root `build.gradle.kts` (plugins with `apply false`) and `app/build.gradle.kts` reference them via `alias(libs.plugins.*)` / `libs.*` aliases (no hardcoded coordinates).
- Gradle wrapper: `gradle/wrapper/gradle-wrapper.properties` pins Gradle 8.7 (`gradle-8.7-bin.zip`); `gradlew` (Unix, chmod +x) and `gradlew.bat` (Windows) at the repo root are the wrapper entry points (they download/extract the wrapper jar into `gradle/wrapper/`).

## CI
- `.github/workflows/build-debug-apk.yml`: GitHub workflow that checks out code, sets up Gradle with `gradle/actions/setup-gradle@v4`, and builds the debug variant using the JDK + Android SDK tools preinstalled on the runner (`gradle :app:assembleDebug`), then uploads `app/build/outputs/apk/debug/app-debug.apk` as the `mide-debug-apk` artifact.
- Manifest fix (build-breaking): `app/src/main/AndroidManifest.xml` intent filter uses `<data android:scheme="${appAuthRedirectScheme}" ...>`, whose `appAuthRedirectScheme` manifest placeholder is now supplied in `app/build.gradle.kts` defaultConfig from the scheme of the `GITHUB_OAUTH_REDIRECT` redirect URI (`mide://oauth/github`); previously the build failed with AAPT "requires a placeholder substitution but no value for <appAuthRedirectScheme>".
