// Plugin versions are centralized in gradle/libs.versions.toml; the aliases below apply
// the catalog definitions with apply false so they stay pluginManagement scope.
plugins {
    alias(libs.plugins.androidApp) apply false
    alias(libs.plugins.kotlinAndroid) apply false
    alias(libs.plugins.kotlinCompose) apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.hiltAndroid) apply false
    alias(libs.plugins.ksp) apply false
}
