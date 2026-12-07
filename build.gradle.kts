// LiteRT-LM (Gemma 4) Java 25 sınıf dosyaları içeriyor; AGP 8.7'nin D8'i bunu tanımıyor → daha yeni D8/R8 kullan
buildscript {
    repositories {
        // R8 sürümlerinin resmî deposu
        maven { url = uri("https://storage.googleapis.com/r8-releases/raw") }
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.android.tools:r8:9.1.29")
    }
}

plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.28" apply false
}
