import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val signingProps =
    Properties().apply {
        val homeProps = File(System.getProperty("user.home"), ".ssh/puremail-signing.properties")
        val localProps = rootProject.file("local.properties")
        listOf(localProps, homeProps).forEach { propsFile ->
            if (propsFile.isFile) {
                propsFile.inputStream().use { load(it) }
            }
        }
    }

fun signingProp(
    primary: String,
    fallback: String,
): String? =
    providers.environmentVariable(primary).orNull?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable(fallback).orNull?.takeIf { it.isNotBlank() }
        ?: signingProps.getProperty(primary)?.takeIf { it.isNotBlank() }
        ?: signingProps.getProperty(fallback)?.takeIf { it.isNotBlank() }

val releaseKeystorePath = signingProp("PUREMAIL_KEYSTORE_FILE", "OPENMAILBOX_KEYSTORE_FILE")
val releaseStorePassword = signingProp("PUREMAIL_KEYSTORE_PASSWORD", "OPENMAILBOX_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp("PUREMAIL_KEY_ALIAS", "OPENMAILBOX_KEY_ALIAS")
val releaseKeyPassword = signingProp("PUREMAIL_KEY_PASSWORD", "OPENMAILBOX_KEY_PASSWORD")
val releaseKeystoreFile =
    releaseKeystorePath?.let { path ->
        val f = File(path)
        if (f.isAbsolute) f else rootProject.file(path)
    }
val isReleaseSigningConfigured =
    releaseKeystoreFile?.isFile == true &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

val resolvedVersionName =
    providers.gradleProperty("puremailVersionName").orNull?.let { raw ->
        raw.trim().ifEmpty {
            throw GradleException("Gradle property 'puremailVersionName' must not be blank.")
        }
    } ?: "0.0.1-beta.1"

val resolvedVersionCode =
    providers.gradleProperty("puremailVersionCode").orNull?.let { raw ->
        val parsed = raw.trim().toIntOrNull()
        if (parsed == null || parsed <= 0 || parsed >= 2_100_000_000) {
            throw GradleException(
                "Gradle property 'puremailVersionCode' must be a positive integer below 2100000000, got '$raw'.",
            )
        }
        parsed
    } ?: 1

android {
    namespace = "top.xihale.puremail"
    compileSdk = 37

    defaultConfig {
        applicationId = "top.xihale.puremail"
        minSdk = 26
        targetSdk = 37
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.clear()
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (isReleaseSigningConfigured) {
            create("release") {
                storeFile = releaseKeystoreFile!!
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
            isProfileable = true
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
            excludes +=
                setOf(
                    "META-INF/AL2.0",
                    "META-INF/LGPL2.1",
                    "META-INF/*.kotlin_module",
                    "META-INF/versions/**",
                    "META-INF/androidx/**/LICENSE.txt",
                    "DebugProbesKt.bin",
                    "kotlin-tooling-metadata.json",
                )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkTestSources = true
        // Dependency updates are managed by Dependabot; version-freshness checks would cause non-deterministic CI failures.
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

tasks
    .matching { task ->
        val name = task.name
        (name.startsWith("assemble") || name.startsWith("bundle") || name.startsWith("package")) &&
            name.contains("Release", ignoreCase = true)
    }.configureEach {
        val configured = isReleaseSigningConfigured
        doFirst {
            if (!configured) {
                throw GradleException(
                    "Release signing is not configured. Set PUREMAIL_KEYSTORE_FILE (existing file), " +
                        "PUREMAIL_KEYSTORE_PASSWORD, PUREMAIL_KEY_ALIAS, and PUREMAIL_KEY_PASSWORD " +
                        "in environment variables, ~/.ssh/puremail-signing.properties, or local.properties.",
                )
            }
        }
    }

kotlin {
    compilerOptions {
        // Avoid excessive GC/thread contention from -Xbackend-threads=0 on high-core hosts.
        freeCompilerArgs.add("-Xbackend-threads=4")
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(
        layout.projectDirectory.file("compose_compiler_config.conf"),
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
    implementation(libs.androidx.compose.material.icons.core)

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
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
