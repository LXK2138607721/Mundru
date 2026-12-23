plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.lumina.cleaner"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lumina.cleaner"
        minSdk = 28
        targetSdk = 35
        versionCode = 10
        versionName = "1.8.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "PERFORMANCE_PROFILE", "false")
        val cardMode = providers.gradleProperty("deckCardGraph").orNull
        buildConfigField("boolean", "DECK_CARD_COMPARE", (cardMode == "compare").toString())
        buildConfigField("boolean", "DECK_CARD_GRAPH", (cardMode == "on").toString())
        val graphMode = providers.gradleProperty("deckGlassGraph").orNull
        require(cardMode !in listOf("compare", "on") || graphMode !in listOf("compare", "on")) {
            "Run the deck and glass experiments separately."
        }
        buildConfigField("boolean", "DECK_GLASS_COMPARE", (graphMode == "compare").toString())
        buildConfigField("boolean", "DECK_GLASS_GRAPH", (graphMode == "on").toString())
        buildConfigField("boolean", "TRACE_DECK_RENDERING", "false")
        buildConfigField("boolean", "PAPER_CURL_ENABLED", providers.gradleProperty("paperCurlTrial").isPresent.toString())
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Release signing and its rotation proof are applied outside the repository.
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
        create("performance") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            buildConfigField("boolean", "PERFORMANCE_PROFILE", "true")
            if (providers.gradleProperty("traceDeckRendering").isPresent) {
                // Keep the release renderer, disabling the existing performance mode switches.
                buildConfigField("boolean", "PERFORMANCE_PROFILE", "false")
                buildConfigField("boolean", "TRACE_DECK_RENDERING", "true")
            }
            if (providers.gradleProperty("captureArtProfile").isPresent) {
                isMinifyEnabled = false
                isShrinkResources = false
                buildConfigField("boolean", "PERFORMANCE_PROFILE", "false")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
}

androidComponents {
    onVariants { variant ->
        if (variant.buildType == "release" ||
            (variant.buildType == "performance" && providers.gradleProperty("traceDeckRendering").isPresent)
        ) {
            variant.sources.baselineProfiles?.addStaticSourceDirectory("src/main/baselineProfiles")
        }
    }
}

composeCompiler {
    if (providers.gradleProperty("composeMetrics").isPresent) {
        metricsDestination.set(layout.buildDirectory.dir("reports/compose/metrics"))
        reportsDestination.set(layout.buildDirectory.dir("reports/compose"))
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.profileinstaller)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.animation)
    implementation(libs.androidx.foundation)
    implementation(libs.androidx.material.icons.extended)

    // Room Database
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Coil
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.mockito)
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation(libs.androidx.ui.tooling)
}
