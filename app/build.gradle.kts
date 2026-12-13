plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.alexandr.iskrinka.app"
    compileSdk = 36
    
    // Фиксируем версию NDK (должна совпадать с той, что ставится в build.yml)
    ndkVersion = "26.1.10909125" 

    defaultConfig {
        applicationId = "com.alexandr.iskrinka.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "1.4.0-LMStudio"

        // Оставляем только 64-битную архитектуру для движка
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17 -fexceptions -frtti"
                
                // ✅ ПРАВИЛЬНЫЕ И БЕЗОПАСНЫЕ ФЛАГИ ДЛЯ СБОРКИ
                arguments += "-DGGML_NATIVE=OFF"          // Обязательно для кросс-компиляции
                arguments += "-DGGML_CPU_KLEIDIAI=ON"     // Оставляем, это рекомендация для Android
                arguments += "-DGGML_OPENMP=OFF"
                arguments += "-DGGML_LLAMAFILE=OFF"
                arguments += "-DLLAMA_OPENSSL=OFF"
                arguments += "-DLLAMA_BUILD_TESTS=OFF"    // Отключаем тесты для ускорения
            }
        }
    }

    // Указываем путь к нашему CMakeLists.txt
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

    // Сетевой клиент для связи с LM Studio
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
}
