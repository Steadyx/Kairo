import io.gitlab.arturbosch.detekt.Detekt
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.ksp)
}

private data class ReleaseSigningProperties(
    val storeFile: File,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String
)

private val releaseSigningPropertiesFile = rootProject.file("keystore.properties")
private val releaseSigningProperties = Properties().apply {
    if (releaseSigningPropertiesFile.isFile) {
        releaseSigningPropertiesFile.inputStream().use { input ->
            load(input)
        }
    }
}

private fun releaseSigningProperty(
    propertyName: String,
    environmentName: String
): String? {
    return (
        releaseSigningProperties.getProperty(propertyName)
            ?: providers.environmentVariable(environmentName).orNull
    )?.trim()?.takeIf { it.isNotEmpty() }
}

private fun releaseSigningStoreFile(path: String): File {
    return File(path).takeIf { it.isAbsolute } ?: rootProject.file(path)
}

private val releaseSigning = releaseSigningProperty(
    propertyName = "storeFile",
    environmentName = "KAIRO_RELEASE_STORE_FILE"
)?.let { storeFile ->
    val storePassword = releaseSigningProperty(
        propertyName = "storePassword",
        environmentName = "KAIRO_RELEASE_STORE_PASSWORD"
    )
    val keyAlias = releaseSigningProperty(
        propertyName = "keyAlias",
        environmentName = "KAIRO_RELEASE_KEY_ALIAS"
    )
    val keyPassword = releaseSigningProperty(
        propertyName = "keyPassword",
        environmentName = "KAIRO_RELEASE_KEY_PASSWORD"
    )

    if (storePassword == null || keyAlias == null || keyPassword == null) {
        null
    } else {
        ReleaseSigningProperties(
            storeFile = releaseSigningStoreFile(storeFile),
            storePassword = storePassword,
            keyAlias = keyAlias,
            keyPassword = keyPassword
        )
    }
}

private val releaseBuildRequested = gradle.startParameter.taskNames.any { taskName ->
    val name = taskName.substringAfterLast(':')
    name.contains("Release", ignoreCase = true) && !name.contains("FdroidRelease", ignoreCase = true)
}

if (releaseBuildRequested && releaseSigning == null) {
    throw GradleException(
        "Release signing is not configured. Run ./scripts/setup-release-signing.sh " +
            "or create keystore.properties from keystore.properties.example."
    )
}

if (releaseBuildRequested && releaseSigning?.storeFile?.isFile == false) {
    throw GradleException(
        "Release keystore does not exist at ${releaseSigning.storeFile}. " +
            "Update storeFile in keystore.properties or rerun ./scripts/setup-release-signing.sh."
    )
}

android {
    namespace = "com.kairo.reader"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "com.kairo.reader"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 18
        versionName = "1.5.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            releaseSigning?.let { signing ->
                storeFile = signing.storeFile
                storePassword = signing.storePassword
                keyAlias = signing.keyAlias
                keyPassword = signing.keyPassword
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            isDefault = true
            signingConfig = signingConfigs.getByName("release")
            buildConfigField("boolean", "HAS_IN_APP_UPDATES", "true")
        }
        create("fdroid") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_IN_APP_UPDATES", "false")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    // The in-app picker must work offline even when the device uses another language.
    bundle.language.enableSplit = false
    packaging {
        jniLibs {
            // Kairo uses single-process DataStore, so its multi-process shared counter is unused.
            excludes += "**/libdatastore_shared_counter.so"
        }
    }
    lint {
        // AGP stays within the installed Android Studio support range; keep updates visible in lint.
        informational += "AndroidGradlePluginVersion"
        // New library releases are maintenance advice, not a defect in the pinned build.
        // Keep them visible without forcing unplanned runtime upgrades to pass CI.
        informational += "GradleDependency"
        informational += "NewerVersionAvailable"
        warningsAsErrors = true
        error += "AutoboxingStateCreation"
        abortOnError = true
    }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

fun registerChangelogValidation(flavor: String) {
    val validation = tasks.register<JavaExec>("validate${flavor}Changelog") {
        group = "verification"
        description = "Requires published changelog notes for the $flavor release version"

        // Use this distribution's test classpath so F-Droid never resolves Play Core.
        val debugUnitTest = provider { tasks.named<Test>("test${flavor}DebugUnitTest").get() }
        dependsOn("compile${flavor}DebugUnitTestKotlin")
        classpath = files(
            debugUnitTest.map { it.testClassesDirs },
            debugUnitTest.map { it.classpath }
        )
        mainClass.set("com.kairo.reader.ui.updates.ReleaseNotesValidationKt")
        args(requireNotNull(android.defaultConfig.versionName), requireNotNull(android.defaultConfig.versionCode).toString())
    }
    tasks.matching { it.name == "pre${flavor}ReleaseBuild" }.configureEach {
        dependsOn(validation)
    }
}

registerChangelogValidation("Play")
registerChangelogValidation("Fdroid")

tasks.register("validateChangelog") {
    group = "verification"
    description = "Validates release notes for both distributions"
    dependsOn("validatePlayChangelog", "validateFdroidChangelog")
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(files("$rootDir/detekt.yml"))
    autoCorrect = false

    // Big speed win on multicore machines
    parallel = true
}

tasks.withType<Detekt>().configureEach {
    exclude("**/build/**", "**/generated/**")
}


ktlint {
    filter {
        exclude("**/build/**")
        exclude("**/*.gradle.kts")
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.compose.material)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.jsoup)
    add("playImplementation", libs.play.app.update)
    add("playImplementation", libs.play.app.update.ktx)
    implementation(libs.pdfbox.android) {
        // Kairo rejects encrypted PDFs; public-key cryptography providers are unnecessary here.
        exclude(group = "org.bouncycastle")
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
