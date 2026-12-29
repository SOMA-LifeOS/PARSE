plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

private fun buildConfigString(value: String): String =
    "\"${value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")}\""

// The public project reference is the only account configuration in either APK.
// Legacy stores may read existing on-device values. Never package local credentials.
private val fallbackGeminiModel = "gemini-3.5-flash-lite"
val somaProject = providers.environmentVariable("PARSE_SOMA_PROJECT_REF")
    .orElse(providers.gradleProperty("PARSE_SOMA_PROJECT_REF")).orElse("").get().trim()
require(somaProject.isEmpty() || somaProject.matches(Regex("[a-z0-9]{20}"))) {
    "Invalid PARSE_SOMA_PROJECT_REF"
}

android {
    namespace = "com.pricetrace.receiptocr"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.pricetrace.receiptocr"
        minSdk = 24
        targetSdk = 37
        versionCode = 20
        versionName = "0.2.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "PARSE_SOMA_PROJECT_REF", buildConfigString(somaProject))
        buildConfigField("String", "DEFAULT_NUTRITION_SUPABASE_URL", buildConfigString(""))
        buildConfigField("String", "DEFAULT_NUTRITION_SUPABASE_PUBLISHABLE_KEY", buildConfigString(""))
        buildConfigField("String", "DEFAULT_PRICETRACE_SUPABASE_URL", buildConfigString(""))
        buildConfigField("String", "DEFAULT_PRICETRACE_SUPABASE_PUBLISHABLE_KEY", buildConfigString(""))
        buildConfigField("String", "DEFAULT_CASHOS_SUPABASE_URL", buildConfigString(""))
        buildConfigField("String", "DEFAULT_CASHOS_SUPABASE_PUBLISHABLE_KEY", buildConfigString(""))
        buildConfigField("String", "DEFAULT_EVIDENCE_SUPABASE_URL", buildConfigString(""))
        buildConfigField("String", "DEFAULT_EVIDENCE_SUPABASE_PUBLISHABLE_KEY", buildConfigString(""))
        buildConfigField("String", "DEFAULT_GEMINI_MODEL", buildConfigString(fallbackGeminiModel))
        buildConfigField("String", "DEFAULT_GEMINI_API_KEY", buildConfigString(""))
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    sourceSets["main"].kotlin.directories.add(rootProject.file("core/src/accountUi/kotlin").path)

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(project(":core"))
    implementation(project(":receipt-scanner"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.ext.junit.ktx)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
