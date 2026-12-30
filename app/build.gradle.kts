plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose") // Kotlin 2.0 Compose 编译器插件
}

android {
    namespace = "com.pinyinstar"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pinyinstar"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0" // V3 引擎（ReviewQueue/HabitTracker/PinyinMapProgress/LearnerProfile）
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    // 若后续把真人音节 / 模型文件打入 assets，取消注释以避免 aapt 二次压缩：
    // androidResources {
    //     noCompress += listOf("mp3", "wav", "ogg", "litertlm", "gguf", "onnx")
    // }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // ---- 必需依赖（全离线、无网络 SDK / 无广告追踪） ----
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.compose.ui:ui:1.7.5")
    implementation("androidx.compose.material3:material3:1.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // ---- 可选依赖：按需启用（默认全部注释，保证最小 APK 与低端机可运行） ----
    // 1) MediaPipe Tasks Audio：Kokoro-82M 离线 TTS 的 .litertlm 推理（AAR 约 20MB，
    //    模型 kokoro_int8_gpu_fp16.litertlm / kokoro_int8_fp16.litertlm 各约 295MB）。
    //    KokoroTts.kt 通过反射探测本 AAR，未引入时自动降级到 audio-cmn 真人音节包 + 系统中文 TTS。
    //    启用方式：在 Wi-Fi 下通过家长中心下载 kokoro_gpu（或 kokoro_cpu），并取消下面注释后重新构建。
    // implementation("com.google.mediapipe:tasks-audio:0.10.22")

    // 2) MediaPipe Tasks Text：端侧 LLM 的备选 Task 封装（如后续改用 LiteRT-LM .litertlm 而非
    //    llama.cpp/JNI 运行 Qwen3-0.6B）。AAR 约 10MB，需搭配约 380MB 模型。
    //    当前 LlmQuestionEnhancer 默认 NoopLlmBackend，仅 >=6GB 内存设备启用 JniLlmBackend。
    // implementation("com.google.mediapipe:tasks-text:0.10.22")

    // 3) ONNX Runtime Android：ASR 的备选推理运行时（sherpa-onnx 官方 Android AAR
    //    com.k2fsa.sherpa.onnx:sherpa-onnx-android 自带 ORT，二者择一即可）。
    //    AsrJudge.kt 通过反射探测 sherpa-onnx 类，未引入时降级为 NoopBackend，
    //    跟读题自动标记 LOW_CONFIDENCE 且不惩罚掌握度。
    //    启用方式：下载 sherpa_onnx_asr_zh_int8（约 80MB ZIP）并取消下面注释。
    // implementation("ai.onnxruntime:onnxruntime-android:1.19.2")
    // implementation("com.k2fsa.sherpa.onnx:sherpa-onnx-android:1.3.6")
}
