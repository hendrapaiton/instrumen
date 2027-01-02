plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.ktlint) apply false
}

// Compose UI 1.5.4 menarik emoji2 1.4.0 yang mensyaratkan compileSdk 34;
// paksa versi SDK-33 (1.3.0) di SEMUA modul agar tetap compileSdk 33 (D11).
// Dulu hanya di modul app: gagal checkDebugAarMetadata pada
// connectedDebugAndroidTest modul library (:feature:*, dkk). Hapus paksaan
// ini bila compileSdk kelak dinaikkan.
subprojects {
    configurations.configureEach {
        resolutionStrategy {
            force("androidx.emoji2:emoji2:${libs.versions.emoji2.get()}")
            force("androidx.emoji2:emoji2-views-helper:${libs.versions.emoji2.get()}")
        }
    }

    // Workaround ktlint-gradle 11.6.1: plugin membaca direktif Java AGP dan
    // tidak mengenali src/main/kotlin pada modul Android (perbaikan upstream
    // PR #733 belum masuk versi pinned). Daftarkan ulang direktori Kotlin agar
    // ktlintCheck benar-benar memeriksa sumber Android, bukan NO-SOURCE.
    pluginManager.withPlugin("com.android.base") {
        extensions.configure<com.android.build.gradle.BaseExtension>("android") {
            sourceSets.findByName("main")?.java?.srcDir("src/main/kotlin")
            sourceSets.findByName("test")?.java?.srcDir("src/test/kotlin")
            sourceSets.findByName("androidTest")?.java?.srcDir("src/androidTest/kotlin")
        }
    }
}
