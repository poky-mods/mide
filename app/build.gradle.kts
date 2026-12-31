plugins {
    alias(libs.plugins.androidApp)
    alias(libs.plugins.kotlinAndroid)
    alias(libs.plugins.kotlinCompose)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.hiltAndroid)
    alias(libs.plugins.ksp)
}

android {
    namespace = "dev.mide.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.mide.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GITHUB_CLIENT_ID", "\"${project.findProperty("MIDE_GITHUB_CLIENT_ID") ?: ""}\"")
        buildConfigField("String", "GITHUB_OAUTH_REDIRECT", "\"mide://oauth/github\"")

        // Scheme of the OAuth Custom Tab redirect URI ("mide://oauth/github"); must equal the
        // appAuthRedirectScheme manifest placeholder used by the intent filter below.
        val oauthRedirect = (project.findProperty("MIDE_GITHUB_OAUTH_REDIRECT") as String? ?: "mide://oauth/github")
        manifestPlaceholders["appAuthRedirectScheme"] = oauthRedirect.substring(0, oauthRedirect.indexOf(':'))
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Compose
    implementation(platform(libs.composeBom))
    implementation(libs.composeUi)
    implementation(libs.composeUiGraphics)
    implementation(libs.composeUiToolingPreview)
    implementation(libs.composeMaterial3)
    implementation(libs.composeMaterialIconsExtended)
    implementation(libs.activityCompose)
    implementation(libs.coreKtx)
    implementation(libs.lifecycleRuntimeCompose)
    implementation(libs.lifecycleViewModelCompose)
    implementation(libs.navigationCompose)

    // Native code editor (Sora Editor) + TextMate grammars + LSP bridge
    implementation(platform(libs.editorBom))
    implementation(libs.editor)
    implementation(libs.languageTextmate)
    implementation(libs.editorLsp)

    // DI & persistence
    implementation(libs.hiltAndroid)
    ksp(libs.hiltAndroidCompiler)
    implementation(libs.hiltNavigationCompose)
    implementation(libs.roomRuntime)
    implementation(libs.roomKtx)
    ksp(libs.roomCompiler)
    implementation(libs.datastorePreferences)
    implementation(libs.documentfile)
    implementation(libs.workRuntimeKtx)
    implementation(libs.biometric)
    coreLibraryDesugaring(libs.desugarJdkLibs)

    // Git & GitHub
    implementation(libs.jgit)
    implementation(libs.appauth)

    // HTTP / SSE / JSON
    implementation(libs.ktorClientCore)
    implementation(libs.ktorClientOkhttp)
    implementation(libs.ktorClientContentNegotiation)
    implementation(libs.ktorSerializationKotlinxJson)
    implementation(libs.kotlinxSerializationJson)
    implementation(libs.kotlinxCoroutinesAndroid)

    debugImplementation(libs.composeUiTooling)
}
