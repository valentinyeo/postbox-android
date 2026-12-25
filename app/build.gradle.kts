import java.util.Properties
import org.gradle.api.tasks.Sync

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val releaseVersionCode = providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 1
val releaseVersionName = providers.gradleProperty("versionName").orNull ?: "0.1.0-m1"
val signingProperties = rootProject.file("keystore.properties")
val signing = Properties().apply {
    if (signingProperties.isFile) signingProperties.inputStream().use(::load)
}

android {
    namespace = "dev.postbox.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.postbox.android"
        minSdk = 26
        targetSdk = 36
        versionCode = releaseVersionCode
        versionName = releaseVersionName
        buildConfigField(
            "String",
            "UPDATE_MANIFEST_URL",
            "\"https://github.com/valentinyeo/postbox-android/releases/download/android-latest/postbox-android-update.json\"",
        )
    }

    if (signingProperties.isFile) {
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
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
                "proguard-rules.pro",
            )
            if (signingProperties.isFile) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/INDEX.LIST",
        )
    }

    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.maxHeapSize = "2g"
        }
    }
}

val robolectricDepsDir = layout.buildDirectory.dir("robolectric-deps")
val postboxReportsDir = layout.buildDirectory.dir("reports/postbox-m1")

configurations {
    create("robolectricAndroidAll34") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
    create("robolectricAndroidAll35") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
}

val syncRobolectricAndroidAll = tasks.register<Sync>("syncRobolectricAndroidAll") {
    from(configurations.named("robolectricAndroidAll34"))
    from(configurations.named("robolectricAndroidAll35"))
    into(robolectricDepsDir)
}

tasks.withType<Test>().configureEach {
    dependsOn(syncRobolectricAndroidAll)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricDepsDir.get().asFile.absolutePath)
    systemProperty("postbox.reports", postboxReportsDir.get().asFile.absolutePath)
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons)
    implementation(libs.androidx.work.runtime)
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    add("robolectricAndroidAll34", libs.robolectric.androidall.sdk34)
    add("robolectricAndroidAll35", libs.robolectric.androidall.sdk35)
}
