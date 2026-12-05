plugins {
    id("com.android.library")
}

android {
    namespace = "org.classicmac.core"
    compileSdk = 37
    ndkVersion = providers.gradleProperty("classicMac.ndkVersion").get()

    defaultConfig {
        minSdk = 26
        externalNativeBuild {
            cmake {
                 arguments += "-DANDROID_STL=c++_static"
            }
         }
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += providers.gradleProperty("classicMac.abis").get().split(",") }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
