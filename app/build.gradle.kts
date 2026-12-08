plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val stageLicenseAssets = tasks.register<Sync>("stageLicenseAssets") {
    into(layout.buildDirectory.dir("generated/license-assets/licenses"))
    from(rootProject.files("LICENSE", "NOTICE"))
}

android {
    namespace = "org.classicmac.app"
    compileSdk = 37
    ndkVersion = providers.gradleProperty("classicMac.ndkVersion").get()

    defaultConfig {
        applicationId = "org.classicmac.app"
        minSdk = 26
        targetSdk = 37
        ndk { abiFilters += providers.gradleProperty("classicMac.abis").get().split(",") }
        versionCode = 5
        versionName = "1.3.0"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets.getByName("main").assets.directories.add(rootProject.file("catalog").path)
    sourceSets.getByName("main").assets.directories.add(
        layout.buildDirectory.dir("generated/license-assets").get().asFile.path,
    )

    // QEMU (tools/qemu/build-android.sh) is an optional prebuilt executable plus firmware.
    // It is launched from nativeLibraryDir, so native libraries must be extracted on install.
    packaging { jniLibs { useLegacyPackaging = true } }
    rootProject.file("qemu-out/jniLibs").takeIf { it.isDirectory }?.let {
        sourceSets.getByName("main").jniLibs.directories.add(it.path)
    }
    rootProject.file("qemu-out/assets").takeIf { it.isDirectory }?.let {
        sourceSets.getByName("main").assets.directories.add(it.path)
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.named("preBuild") { dependsOn(stageLicenseAssets) }

dependencies {
    implementation(project(":core-native"))
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.work:work-runtime-ktx:2.11.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("androidx.compose.material:material-icons-extended")
}
