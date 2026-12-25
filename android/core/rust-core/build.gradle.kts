import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

/**
 * Builds libopenhikes_ffi.so for the requested ABIs and generates the UniFFI Kotlin bindings by
 * running native/scripts/build-android.{ps1,sh}.
 *
 * AGP assigns [jniLibsDir] and [kotlinDir] (see `addGeneratedSourceDirectory` below), so the
 * libraries and bindings reach the APK and the Kotlin compiler through the task graph and are
 * never copied by hand. Both directories are emptied first, so a library built for an ABI that
 * is no longer requested cannot survive in the APK.
 */
abstract class BuildRustAndroid @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {

    /** Everything that can change the compiled library or its bindings (not the `target` cache). */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val rustSources: ConfigurableFileCollection

    /** `release` or `debug`. */
    @get:Input
    abstract val buildType: Property<String>

    /** ABI names, e.g. `arm64-v8a`. */
    @get:Input
    abstract val abis: ListProperty<String>

    /** Optional rustup toolchain override (`cargo +<toolchain>`); empty uses native/rust-toolchain.toml. */
    @get:Input
    abstract val toolchain: Property<String>

    @get:Input
    abstract val apiLevel: Property<Int>

    /** NDK version, so a different NDK rebuilds; its location is not an input. */
    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val ndkDirectory: DirectoryProperty

    @get:Internal
    abstract val nativeDirectory: DirectoryProperty

    /** `<dir>/<abi>/libopenhikes_ffi.so`. */
    @get:OutputDirectory
    abstract val jniLibsDir: DirectoryProperty

    /** `<dir>/app/openhikes/core/rust/ffi/openhikes_ffi.kt`. */
    @get:OutputDirectory
    abstract val kotlinDir: DirectoryProperty

    @TaskAction
    fun build() {
        val jniLibs = jniLibsDir.get().asFile
        val kotlin = kotlinDir.get().asFile
        // The scripts write <out>/jniLibs and <out>/kotlin; use a scratch root and move the results.
        val scratch = temporaryDir.resolve("out")
        listOf(jniLibs, kotlin, scratch).forEach { it.deleteRecursively() }
        scratch.mkdirs()

        val abiList = abis.get()
        require(abiList.isNotEmpty()) { "openhikes.rust.abis must name at least one ABI" }
        val native = nativeDirectory.get().asFile
        val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val cargoBin = File(System.getProperty("user.home"), ".cargo/bin")

        execOperations.exec {
            workingDir = native
            // cargo is often not on the PATH of a daemon started from an IDE.
            if (cargoBin.isDirectory) {
                val path = System.getenv("PATH").orEmpty()
                environment("PATH", cargoBin.absolutePath + File.pathSeparator + path)
            }
            val tc = toolchain.getOrElse("")
            if (isWindows) {
                val args = mutableListOf(
                    "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", "scripts/build-android.ps1",
                    "-NdkHome", ndkDirectory.get().asFile.absolutePath,
                    "-OutDir", scratch.absolutePath,
                    "-BuildType", buildType.get(),
                    "-Abis", abiList.joinToString(","),
                    "-ApiLevel", apiLevel.get().toString(),
                )
                if (tc.isNotEmpty()) args += listOf("-Toolchain", tc)
                commandLine(args)
            } else {
                environment("ANDROID_NDK_HOME", ndkDirectory.get().asFile.absolutePath)
                environment("OUT_DIR", scratch.absolutePath)
                environment("BUILD_TYPE", buildType.get())
                environment("ABIS", abiList.joinToString(" "))
                environment("API_LEVEL", apiLevel.get().toString())
                if (tc.isNotEmpty()) environment("TOOLCHAIN", tc)
                commandLine("bash", "scripts/build-android.sh")
            }
        }

        scratch.resolve("jniLibs").copyRecursively(jniLibs, overwrite = true)
        scratch.resolve("kotlin").copyRecursively(kotlin, overwrite = true)
        val missing = abiList.filter { !jniLibs.resolve("$it/libopenhikes_ffi.so").isFile }
        check(missing.isEmpty()) { "libopenhikes_ffi.so was not produced for: $missing" }
    }
}

android {
    namespace = "app.openhikes.core.rust"
    compileSdk = 35
    // Must match native/scripts/build-android.* (EXPECTED_NDK) and the NDK the Rust build links with.
    ndkVersion = "26.1.10909125"

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        // The first test class to touch the UniFFI bindings fixes, for the whole JVM, whether the native
        // library loaded. One JVM per class keeps RustGpxExporterTest's host library (jna.library.path)
        // independent of the classes that run without it.
        unitTests.all { it.setForkEvery(1) }
    }

    // GPX fixtures shared with the Rust tests: the instrumentation tests read them as assets.
    sourceSets.getByName("androidTest").assets.srcDir("native/fixtures")
}

// Gradle properties (-P... or gradle.properties) or environment:
//   openhikes.rust.toolchain  / OPENHIKES_RUST_TOOLCHAIN   rustup toolchain, e.g. stable-x86_64-pc-windows-gnu
//   openhikes.rust.abis       / OPENHIKES_RUST_ABIS        comma list (default: all four)
//   openhikes.rust.profile    / OPENHIKES_RUST_PROFILE     release | debug (default: debug variant -> debug, else release)
fun setting(property: String, env: String): Provider<String> =
    providers.gradleProperty(property).orElse(providers.environmentVariable(env))

val rustToolchain = setting("openhikes.rust.toolchain", "OPENHIKES_RUST_TOOLCHAIN")
val rustAbis = setting("openhikes.rust.abis", "OPENHIKES_RUST_ABIS")
    .map { value -> value.split(',', ' ').filter { it.isNotBlank() } }
    .orElse(listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86"))
val rustProfile = setting("openhikes.rust.profile", "OPENHIKES_RUST_PROFILE")

androidComponents {
    onVariants { variant ->
        val task = tasks.register<BuildRustAndroid>("buildRust${variant.name.replaceFirstChar { it.uppercase() }}") {
            group = "build"
            description = "Builds libopenhikes_ffi.so and the UniFFI bindings for the ${variant.name} variant."
            nativeDirectory.set(layout.projectDirectory.dir("native"))
            rustSources.from(
                fileTree(layout.projectDirectory.dir("native")) {
                    include("Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "scripts/**")
                    include("core/**", "ffi/**", "uniffi-bindgen/**")
                    exclude("**/target/**")
                },
            )
            buildType.set(rustProfile.orElse(if (variant.buildType == "debug") "debug" else "release"))
            abis.set(rustAbis)
            toolchain.set(rustToolchain.orElse(""))
            apiLevel.set(26)
            ndkVersion.set(android.ndkVersion)
            // <sdk>/ndk/<ndkVersion>. (sdkComponents.ndkDirectory is not used: it resolves empty here.)
            ndkDirectory.set(androidComponents.sdkComponents.sdkDirectory.map { it.dir("ndk/${android.ndkVersion}") })
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(task, BuildRustAndroid::jniLibsDir)
        variant.sources.java?.addGeneratedSourceDirectory(task, BuildRustAndroid::kotlinDir)
    }
}

dependencies {
    implementation(project(":core:model"))
    // RustGpxParser implements GpxParser and returns ImportedGpx, so both are part of this module's API.
    api(project(":core:gpx"))
    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlinx.coroutines.core)

    // UniFFI's Kotlin bindings call the library through JNA. The Android build needs the aar
    // (it carries libjnidispatch.so); host-JVM unit tests need the plain jar.
    implementation("${libs.jna.get()}@aar")
    testImplementation(libs.jna)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.truth)
}
