plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.alexandr.iskrinka.app"
    compileSdk = 36
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "com.alexandr.iskrinka.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 9
        versionName = "1.5.3-SPIRVFix"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17 -fexceptions -frtti -O3"

                arguments += "-DGGML_NATIVE=OFF"
                arguments += "-DGGML_CPU_KLEIDIAI=ON"
                arguments += "-DGGML_OPENMP=OFF"
                arguments += "-DGGML_LLAMAFILE=OFF"
                arguments += "-DLLAMA_OPENSSL=OFF"
                arguments += "-DLLAMA_BUILD_TESTS=OFF"
                arguments += "-DCMAKE_BUILD_TYPE=Release"

                // Включаем поддержку GPU (Vulkan)
                arguments += "-DGGML_VULKAN=ON"

                // Пути к Vulkan-Headers (C++ обертки)
                arguments += "-DVulkan_INCLUDE_DIR=${project.rootDir}/vulkan-headers/include"
                
                // Пути к SPIRV-Headers (заголовки SPIR-V)
                arguments += "-DSPIRV-Headers_DIR=${project.rootDir}/spirv-headers"
                arguments += "-DSPIRV-Headers_INCLUDE_DIR=${project.rootDir}/spirv-headers/include"
                arguments += "-DSPIRV-Headers_INCLUDE_DIRS=${project.rootDir}/spirv-headers/include"

                // Разрешаем поиск пакетов и заголовков в системных путях
                arguments += "-DCMAKE_FIND_ROOT_PATH_MODE_INCLUDE=BOTH"
                arguments += "-DCMAKE_FIND_ROOT_PATH_MODE_PACKAGE=BOTH"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs = freeCompilerArgs + "-Xskip-metadata-version-check"
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended:1.7.6")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
}
