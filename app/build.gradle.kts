import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "top.xihale.puremail"
    compileSdk = 37

    defaultConfig {
        applicationId = "top.xihale.puremail"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.clear()
            abiFilters += "arm64-v8a"
        }
    }

    val releaseKeystorePath = System.getenv("PUREMAIL_KEYSTORE_FILE")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("OPENMAILBOX_KEYSTORE_FILE")
    val releaseStorePassword = System.getenv("PUREMAIL_KEYSTORE_PASSWORD")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("OPENMAILBOX_KEYSTORE_PASSWORD")
    val releaseKeyAlias = System.getenv("PUREMAIL_KEY_ALIAS")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("OPENMAILBOX_KEY_ALIAS")
    val releaseKeyPassword = System.getenv("PUREMAIL_KEY_PASSWORD")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("OPENMAILBOX_KEY_PASSWORD")
    val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() &&
        file(releaseKeystorePath).exists() &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    experimentalProperties["android.experimental.r8.dex-startup-optimization"] = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        localeFilters += listOf("en", "zh")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/*.kotlin_module",
                "META-INF/versions/**",
                "META-INF/androidx/**/LICENSE.txt",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

val releaseKeystoreFileEnv = providers.environmentVariable("PUREMAIL_KEYSTORE_FILE")
    .orElse(providers.environmentVariable("OPENMAILBOX_KEYSTORE_FILE"))
val releaseStorePasswordEnv = providers.environmentVariable("PUREMAIL_KEYSTORE_PASSWORD")
    .orElse(providers.environmentVariable("OPENMAILBOX_KEYSTORE_PASSWORD"))
val releaseKeyAliasEnv = providers.environmentVariable("PUREMAIL_KEY_ALIAS")
    .orElse(providers.environmentVariable("OPENMAILBOX_KEY_ALIAS"))
val releaseKeyPasswordEnv = providers.environmentVariable("PUREMAIL_KEY_PASSWORD")
    .orElse(providers.environmentVariable("OPENMAILBOX_KEY_PASSWORD"))
val isReleaseSigningConfigured = releaseKeystoreFileEnv.orNull
    ?.takeIf { it.isNotBlank() }
    ?.let { File(it).exists() } == true &&
    !releaseStorePasswordEnv.orNull.isNullOrBlank() &&
    !releaseKeyAliasEnv.orNull.isNullOrBlank() &&
    !releaseKeyPasswordEnv.orNull.isNullOrBlank()

tasks.matching { task ->
    val name = task.name
    (name.startsWith("assemble") || name.startsWith("bundle") || name.startsWith("package")) &&
        name.contains("Release", ignoreCase = true)
}.configureEach {
    val configured = isReleaseSigningConfigured
    doFirst {
        if (!configured) {
            throw GradleException(
                "Release signing is not configured. Set PUREMAIL_KEYSTORE_FILE (existing file), " +
                    "PUREMAIL_KEYSTORE_PASSWORD, PUREMAIL_KEY_ALIAS, and PUREMAIL_KEY_PASSWORD."
            )
        }
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xbackend-threads=0")
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(
        layout.projectDirectory.file("compose_compiler_config.conf")
    )
}

dependencies {
    implementation(project(":core-bridge"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.biometric)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
