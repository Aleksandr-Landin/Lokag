plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.alexandr.iskrinka.app" // Новый namespace для безопасности
    compileSdk = 35

    defaultConfig {
        applicationId = "com.alexandr.iskrinka.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.2.0-RAG"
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
    // --- БАЗОВЫЕ ЗАВИСИМОСТИ COMPOSE ---
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended:1.7.6")
    
    // --- ДВИЖОК LLM (РАБОЧИЙ, ОСТАВЛЯЕМ) ---
    implementation("org.codeshipping:llama-kotlin-android:0.1.7")

    // =================================================================
    // 🚀 НОВЫЕ ЗАВИСИМОСТИ ДЛЯ RAG-ДВИЖКА
    // =================================================================
    // 1. PDFBox для Android: лёгкое извлечение текста из PDF
    implementation("com.tom-roush:pdfbox-android:3.0.0")
    
    // 2. Корутины: чтобы парсинг файлов и поиск не замораживали интерфейс
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")

    // 3. Работа с датой и временем
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
}
