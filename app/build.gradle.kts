import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Version: one source of truth, gradle/version.properties. versionCode = major*10000 + minor*100 + patch
// (so 0.1.0 -> 100, 1.2.3 -> 10203); a local or CI override is allowed with -Puveditor.versionCode=<n>.
val appVersionName: String = Properties().apply {
    rootProject.file("gradle/version.properties").inputStream().use { load(it) }
}.getProperty("versionName").trim()
val appVersionCode: Int = providers.gradleProperty("uveditor.versionCode").orNull?.toInt() ?: run {
    val parts = appVersionName.substringBefore('-').split('.').map { it.toInt() }
    require(parts.size == 3 && parts[1] in 0..99 && parts[2] in 0..99) {
        "versionName must be MAJOR.MINOR.PATCH with minor and patch below 100"
    }
    parts[0] * 10_000 + parts[1] * 100 + parts[2]
}

// Release signing is optional and never committed: values come from `keystore.properties` at the repository
// root (ignored by version control) or from UVEDITOR_* environment variables. Without them the release is unsigned.
val signingProps: Map<String, String> = run {
    val file = rootProject.file("keystore.properties")
    val fromFile = Properties().apply { if (file.exists()) file.inputStream().use { load(it) } }
    fun value(key: String, env: String): String? = (fromFile.getProperty(key) ?: System.getenv(env))?.takeIf { it.isNotBlank() }
    listOfNotNull(
        value("storeFile", "UVEDITOR_KEYSTORE_FILE")?.let { "storeFile" to it },
        value("storePassword", "UVEDITOR_KEYSTORE_PASSWORD")?.let { "storePassword" to it },
        value("keyAlias", "UVEDITOR_KEY_ALIAS")?.let { "keyAlias" to it },
        value("keyPassword", "UVEDITOR_KEY_PASSWORD")?.let { "keyPassword" to it },
    ).toMap()
}
val hasReleaseSigning = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all { it in signingProps }

// The About screen shows these documents; they are copied into the APK's assets at build time so the app
// carries exactly what the repository says (no network, no second copy to keep in sync).
abstract class CopyLegalAssets : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val notices: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val privacy: RegularFileProperty
    /** The privacy statement in the other languages (`PRIVACY.<language>.md`); About shows the one for the language in use. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val privacyTranslations: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val licence: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = outputDir.get().asFile.resolve("legal").apply { deleteRecursively(); mkdirs() }
        notices.get().asFile.copyTo(dir.resolve("THIRD_PARTY_NOTICES.md"))
        privacy.get().asFile.copyTo(dir.resolve("PRIVACY.md"))
        privacyTranslations.files.forEach { it.copyTo(dir.resolve(it.name)) }
        licence.get().asFile.copyTo(dir.resolve("LICENSE.txt"))
    }
}

// The Android framework jar Robolectric runs the screenshot tests against (test-only, never in the app).
val robolectricAndroidAll = configurations.create("robolectricAndroidAll") { isCanBeConsumed = false }
val robolectricAndroidAllDir = layout.buildDirectory.dir("robolectric-android-all")
val syncRobolectricAndroidAll = tasks.register<Sync>("syncRobolectricAndroidAll") {
    from(robolectricAndroidAll)
    into(robolectricAndroidAllDir)
}

val copyLegalAssets =tasks.register<CopyLegalAssets>("copyLegalAssets") {
    notices.set(rootProject.file("THIRD_PARTY_NOTICES.md"))
    privacy.set(rootProject.file("docs/PRIVACY.md"))
    privacyTranslations.from(rootProject.fileTree("docs") { include("PRIVACY.*.md") })
    licence.set(rootProject.file("LICENSE"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyLegalAssets, CopyLegalAssets::outputDir)
    }
}

android {
    namespace = "com.alforjadigital.ultimatevideoeditor"
    // Compose 1.13 (BOM 2026.11) is built against API 37.1 and refuses an older compileSdk.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.alforjadigital.ultimatevideoeditor"
        // Debug-only helper for shared test devices: -PappIdSuffix=.mine installs next to the normal app.
        (findProperty("appIdSuffix") as String?)?.let { applicationIdSuffix = it }
        minSdk = 31
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++20"
                // The hub footer and About show the engine version: it follows the app version (gradle/version.properties).
                arguments += listOf("-DANDROID_STL=c++_shared", "-DUV_ENGINE_VERSION=$appVersionName")
                // Optional software-decoding fallback: a directory with include/ and lib/ (libavformat.a,
                // libavcodec.a, libswscale.a, libswresample.a, libavutil.a) built by scripts/build-ffmpeg-android.sh.
                // Off by default, so default builds and CI never need FFmpeg. See docs/ffmpeg-fallback.md.
                providers.gradleProperty("uveditor.ffmpeg").orNull?.let { arguments += "-DUV_FFMPEG_DIR=$it" }
            }
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(signingProps.getValue("storeFile"))
                storePassword = signingProps.getValue("storePassword")
                keyAlias = signingProps.getValue("keyAlias")
                keyPassword = signingProps.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // `-Puveditor.appIdSuffix=name` installs this build next to others on the same device (separate
            // data), so several people or agents can test at once without replacing each other's app.
            providers.gradleProperty("uveditor.appIdSuffix").orNull?.let { applicationIdSuffix = ".$it" }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        prefab = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Numbers, dates and sizes are formatted with the language in use; the tests assert on English text, so the JVM
            // must not pick up the language of the machine that runs them.
            it.systemProperty("user.language", "en")
            it.systemProperty("user.country", "US")
            // Screenshot goldens (src/test/screenshots) are verified by default; -Puveditor.recordScreenshots rewrites them.
            // Robolectric's file-descriptor shadow reaches into the JDK on 17+.
            it.jvmArgs("--add-opens=java.base/jdk.internal.access=ALL-UNNAMED")
            val record = providers.gradleProperty("uveditor.recordScreenshots").isPresent
            it.systemProperty(if (record) "roborazzi.test.record" else "roborazzi.test.verify", "true")
            // Robolectric must never fetch its Android jar by itself while the tests run: Gradle resolves it (and caches it) as a
            // test-only dependency and Robolectric is told to stay offline and read it from this folder.
            it.dependsOn(syncRobolectricAndroidAll)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricAndroidAllDir.get().asFile.absolutePath)
            // ArchitectureGuardTest reads these as text and the screenshot goldens are compared by the tests; declare them so Gradle
            // re-runs the tests when one changes.
            it.inputs.files(fileTree("src/test/arch"), fileTree("src/main/cpp"), fileTree("src/androidTest"), fileTree("src/test/screenshots"))
                .withPropertyName("architectureGuardSources").withPathSensitivity(PathSensitivity.RELATIVE)
        }
    }

    bundle {
        // The in-app language picker must be able to show a language the phone is not set to, so an app bundle keeps every language in
        // the base install instead of splitting them off by device language.
        language {
            enableSplit = false
        }
    }

    lint {
        // Translations are bundled and checked by the build: a string missing in a language, left over after its source went away, or
        // with other format arguments than the source would show a wrong or empty text, or crash, on a device.
        error += listOf(
            "MissingTranslation",
            "ExtraTranslation",
            "StringFormatInvalid",
            "StringFormatMatches",
            "StringFormatCount",
            "MissingQuantity",
        )
    }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    // Fold posture only (half-open hinge); already shipped as a dependency of Compose, no new notice. Local, no network.
    implementation(libs.androidx.window)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.oboe)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    robolectricAndroidAll(libs.robolectric.android.all)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
