# MIde project notes

## CI
- `.github/workflows/build-debug-apk.yml`: GitHub workflow that checks out code, sets up Gradle with `gradle/actions/setup-gradle@v4`, and builds the debug variant using the JDK + Android SDK tools preinstalled on the runner (`gradle :app:assembleDebug`), then uploads `app/build/outputs/apk/debug/app-debug.apk` as the `mide-debug-apk` artifact.
