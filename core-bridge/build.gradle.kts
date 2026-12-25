import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

plugins {
    alias(libs.plugins.android.library)
}

abstract class VerifyNativeCoreTask : DefaultTask() {
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val nativeLibrary: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bindingsFile: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val coreSourceFiles: ConfigurableFileCollection

    @get:Input
    abstract val requireNativeCore: Property<Boolean>

    @get:Input
    abstract val variantLabel: Property<String>

    @TaskAction
    fun verify() {
        val soFile = nativeLibrary.orNull?.asFile
        if (soFile == null || !soFile.isFile) {
            if (requireNativeCore.get()) {
                throw GradleException(
                    "Missing native core library for ${variantLabel.get()} build: " +
                        "core-bridge/src/main/jniLibs/arm64-v8a/libmail_ffi.so. " +
                        "Run './tools/build-core-android.sh --release' before building.",
                )
            }
            logger.warn(
                "Skipping native core verification for ${variantLabel.get()}: " +
                    "core-bridge/src/main/jniLibs/arm64-v8a/libmail_ffi.so is not present.",
            )
            return
        }

        val soMtime = soFile.lastModified()
        val bindings = bindingsFile.get().asFile
        val newerSources = mutableListOf<String>()
        if (bindings.isFile && bindings.lastModified() > soMtime) {
            newerSources += "core-bridge/src/main/java/uniffi/mail_ffi/mail_ffi.kt"
        }
        coreSourceFiles.files
            .asSequence()
            .filter { it.isFile && it.lastModified() > soMtime }
            .sortedBy { it.path }
            .forEach { newerSources += it.name }

        if (newerSources.isNotEmpty()) {
            val preview = newerSources.take(10).joinToString(", ")
            val extra = if (newerSources.size > 10) " (+${newerSources.size - 10} more)" else ""
            throw GradleException(
                "Native core library (libmail_ffi.so) is older than Rust/UniFFI sources: " +
                    "$preview$extra. Run './tools/build-core-android.sh' to rebuild the core.",
            )
        }

        if (bindings.isFile) {
            verifyExportedSymbols(soFile, bindings)
        }
    }

    private fun verifyExportedSymbols(
        soFile: File,
        bindings: File,
    ) {
        val nmBinary = findNmBinary() ?: return
        val expectedSymbols =
            Regex("""uniffi_mail_ffi_(?:fn|checksum)_[A-Za-z0-9_]+""")
                .findAll(bindings.readText())
                .map { it.value }
                .toSortedSet()
        if (expectedSymbols.isEmpty()) return

        val process =
            ProcessBuilder(nmBinary, "-D", "--defined-only", soFile.absolutePath)
                .redirectErrorStream(true)
                .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            logger.warn("Skipping UniFFI symbol check because '$nmBinary' exited with code $exitCode.")
            return
        }

        val definedSymbols =
            output
                .lineSequence()
                .mapNotNull { line -> line.trim().split(Regex("\\s+")).lastOrNull() }
                .filter { it.startsWith("uniffi_mail_ffi_") }
                .toSet()

        val missing = expectedSymbols - definedSymbols
        if (missing.isNotEmpty()) {
            val preview = missing.take(10).joinToString(", ")
            val extra = if (missing.size > 10) " (+${missing.size - 10} more)" else ""
            throw GradleException(
                "Native core library (libmail_ffi.so) is missing UniFFI symbols declared in mail_ffi.kt: " +
                    "$preview$extra. Run './tools/build-core-android.sh' to rebuild the core.",
            )
        }
    }

    private fun findNmBinary(): String? {
        val candidates = mutableListOf("llvm-nm", "nm")
        val ndkHome = System.getenv("ANDROID_NDK_HOME")
        if (!ndkHome.isNullOrBlank()) {
            val prebuiltDir = File(ndkHome, "toolchains/llvm/prebuilt")
            prebuiltDir.listFiles()?.forEach { hostDir ->
                val bin = File(hostDir, "bin/llvm-nm")
                if (bin.canExecute()) {
                    candidates.add(0, bin.absolutePath)
                }
            }
        }
        return candidates.firstOrNull { candidate ->
            try {
                ProcessBuilder(candidate, "--version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                    .waitFor() == 0
            } catch (_: Exception) {
                false
            }
        }
    }
}

kotlin {
    compilerOptions {
        // UniFFI-generated bindings contain UNUSED_EXPRESSION and
        // DUPLICATE_BRANCH_CONDITION_IN_WHEN warnings that cannot be fixed by hand
        // because the Kotlin bindings are regenerated by tools/build-core-android.sh.
        freeCompilerArgs.addAll(
            "-Xwarning-level=UNUSED_EXPRESSION:disabled",
            "-Xwarning-level=DUPLICATE_BRANCH_CONDITION_IN_WHEN:disabled",
        )
    }
}

android {
    namespace = "top.xihale.puremail.core"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        ndk {
            abiFilters.clear()
            abiFilters += "arm64-v8a"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkTestSources = true
        // Dependency updates are managed by Dependabot; version-freshness checks would cause non-deterministic CI failures.
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.jna) {
        artifact {
            type = "aar"
        }
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}

val nativeCoreSo = layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/libmail_ffi.so")
val uniFfiBindingsFile = layout.projectDirectory.file("src/main/java/uniffi/mail_ffi/mail_ffi.kt")
val rustCoreDir = rootProject.layout.projectDirectory.dir("core")
val rustCoreSources =
    files(
        rustCoreDir.file("Cargo.toml"),
        rustCoreDir.file("Cargo.lock"),
        rustCoreDir.file("rust-toolchain.toml"),
        rustCoreDir.dir("crates").asFileTree.matching {
            include("**/*.rs", "**/Cargo.toml")
        },
    )

fun registerVerifyNativeCoreTask(
    variant: String,
    requireCore: Boolean,
) = tasks.register<VerifyNativeCoreTask>("verify${variant}NativeCore") {
    group = "verification"
    description = "Verifies libmail_ffi.so freshness and UniFFI symbol compatibility for $variant."
    nativeLibrary.set(nativeCoreSo)
    bindingsFile.set(uniFfiBindingsFile)
    coreSourceFiles.from(rustCoreSources)
    requireNativeCore.set(requireCore)
    variantLabel.set(variant.lowercase())
    outputs.upToDateWhen { false }
}

val verifyDebugNativeCore = registerVerifyNativeCoreTask("Debug", requireCore = false)
val verifyReleaseNativeCore = registerVerifyNativeCoreTask("Release", requireCore = true)

tasks
    .matching { task ->
        task.name.startsWith("merge") && task.name.endsWith("JniLibFolders")
    }.configureEach {
        val verifyTask =
            when {
                name.contains("Debug", ignoreCase = true) -> verifyDebugNativeCore
                else -> verifyReleaseNativeCore
            }
        dependsOn(verifyTask)
    }
