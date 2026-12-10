plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.alexandr.iskrinka.app" // Оставь свой, если он отличается!
    compileSdk = 35 // Свежая версия для конца 2026 года

    defaultConfig {
        applicationId = "com.alexandr.iskrinka.app" // Оставь свой, если он отличается!
        minSdk = 26
        targetSdk = 35
        versionCode = 3 // Поднимаем версию для нового RAG-функционала
        versionName = "1.2.0-RAG"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    
    kotlinOptions {
        jvmTarget = "17"
    }
    
    buildFeatures {
        compose = true
    }
}

dependencies {
    // --- БАЗОВЫЕ ЗАВИСИМОСТИ COMPOSE И ANDROID (Свежие версии) ---
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3:1.3.1")
    
    // Навигация и Хранилище
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    // --- ДВИЖОК LLM ---
    // Оставь ту версию, которая у тебя уже стабильно работала, например:
    // implementation("com.github.tada-yama:llama-kotlin-android:0.1.8") 

    // =================================================================
    // 🚀 НОВЫЕ ЗАВИСИМОСТИ ДЛЯ RAG-ДВИЖКА (ШАГ 1)
    // =================================================================
    
    // 1. PDFBox для Android: лёгкая библиотека для извлечения текста из PDF
    implementation("com.tom-roush:pdfbox-android:3.0.0")
    
    // 2. Корутины: критически важны, чтобы парсинг файлов и поиск 
    //    происходили в фоновом потоке (Dispatchers.IO) и не морозили UI.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")

    // 3. Работа с датой и временем (для логирования и версионирования баз)
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")

    // --- ТЕСТОВЫЕ ЗАВИСИМОСТИ ---
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
