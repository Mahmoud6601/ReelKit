import java.util.Properties
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.process.CommandLineArgumentProvider

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

fun loadRootProperties(name: String): Properties = Properties().apply {
    val file = rootProject.file(name)
    if (file.isFile) file.inputStream().use(::load)
}

val keystoreProps = loadRootProperties("keystore.properties")
val admobProps = loadRootProperties("admob.properties")
val releaseStoreFile = keystoreProps.getProperty("storeFile")?.let { rootProject.file(it) }
val hasReleaseKeystore = releaseStoreFile?.isFile == true &&
    !keystoreProps.getProperty("storePassword").isNullOrBlank() &&
    !keystoreProps.getProperty("keyAlias").isNullOrBlank() &&
    !keystoreProps.getProperty("keyPassword").isNullOrBlank()

val reelkitVersionCode = providers.gradleProperty("REELKIT_VERSION_CODE").orNull?.toIntOrNull()?.coerceAtLeast(1) ?: 1
val reelkitVersionName = providers.gradleProperty("REELKIT_VERSION_NAME").orNull?.takeIf { it.isNotBlank() } ?: "1.0.0"
val allowCiUnsignedRelease = providers.gradleProperty("allowCiUnsignedRelease").orNull?.toBooleanStrictOrNull() ?: false

val verifyReleaseConfig by tasks.registering {
    onlyIf { !allowCiUnsignedRelease }
    doLast {
        if (!hasReleaseKeystore) {
            throw GradleException("Release build blocked: keystore.properties is missing or incomplete. Pass -PallowCiUnsignedRelease=true only for CI R8 checks.")
        }
        for (key in listOf("ADMOB_APP_ID", "ADMOB_BANNER_ID", "ADMOB_INTERSTITIAL_ID", "ADMOB_REWARDED_ID")) {
            val value = admobProps.getProperty(key)?.trim().orEmpty()
            if (value.isBlank() || value.startsWith("ca-app-pub-3940256099942544")) {
                throw GradleException("Release build blocked: admob.properties key $key is missing or still uses a Google test AdMob ID. Pass -PallowCiUnsignedRelease=true only for CI R8 checks.")
            }
        }
    }
}

tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    dependsOn(verifyReleaseConfig)
}

val testAdMobAppId = "ca-app-pub-3940256099942544~3347511713"
val testAdMobBannerId = "ca-app-pub-3940256099942544/6300978111"
val testAdMobInterstitialId = "ca-app-pub-3940256099942544/1033173712"
val testAdMobRewardedId = "ca-app-pub-3940256099942544/5224354917"

val robolectricSdk28 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
val robolectricSdk35 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdk")
val syncRobolectricSdk by tasks.registering(Sync::class) {
    from(robolectricSdk28, robolectricSdk35)
    into(robolectricSdkDir)
}

class RobolectricSdkArguments(
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val robolectricSdkDir: Provider<Directory>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf(
        "-Drobolectric.offline=true",
        "-Drobolectric.dependency.dir=${robolectricSdkDir.get().asFile.absolutePath}",
    )
}

android {
    namespace = "com.reelkit.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.reelkit.app"
        minSdk = 26
        targetSdk = 36
        versionCode = reelkitVersionCode
        versionName = reelkitVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        } else {
            logger.warn("WARNING: keystore.properties is missing or incomplete — release builds will not be signed.")
        }
    }

    buildTypes {
        debug {
            manifestPlaceholders["admobAppId"] = testAdMobAppId
            buildConfigField("String", "ADMOB_BANNER_ID", "\"$testAdMobBannerId\"")
            buildConfigField("String", "ADMOB_INTERSTITIAL_ID", "\"$testAdMobInterstitialId\"")
            buildConfigField("String", "ADMOB_REWARDED_ID", "\"$testAdMobRewardedId\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseKeystore) signingConfigs.getByName("release") else null
            manifestPlaceholders["admobAppId"] = admobProps.getProperty("ADMOB_APP_ID")?.takeIf { it.isNotBlank() } ?: testAdMobAppId
            val bannerId = admobProps.getProperty("ADMOB_BANNER_ID")?.takeIf { it.isNotBlank() } ?: testAdMobBannerId
            val interstitialId = admobProps.getProperty("ADMOB_INTERSTITIAL_ID")?.takeIf { it.isNotBlank() } ?: testAdMobInterstitialId
            val rewardedId = admobProps.getProperty("ADMOB_REWARDED_ID")?.takeIf { it.isNotBlank() } ?: testAdMobRewardedId
            buildConfigField("String", "ADMOB_BANNER_ID", "\"$bannerId\"")
            buildConfigField("String", "ADMOB_INTERSTITIAL_ID", "\"$interstitialId\"")
            buildConfigField("String", "ADMOB_REWARDED_ID", "\"$rewardedId\"")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.all { testTask ->
            testTask.dependsOn(syncRobolectricSdk)
            testTask.jvmArgumentProviders.add(RobolectricSdkArguments(robolectricSdkDir))
        }
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(libs.coil.gif)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    implementation(libs.media3.transformer)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    testImplementation(libs.room.testing)
    implementation(libs.datastore.preferences)
    implementation(libs.biometric)
    implementation(libs.documentfile)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.play.services.ads)
    implementation(libs.user.messaging.platform)
    implementation(libs.jump3r)
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.14.1")
    robolectricSdk28("org.robolectric:android-all-instrumented:9-robolectric-4913185-2-i7")
    robolectricSdk35("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
}
