// AGP 8.13's bundled R8 can't parse Kotlin 2.4 metadata (needed intact for LiteRT-LM's kotlin-reflect @Tool
// discovery), so pin a newer standalone R8 from Google Maven.
buildscript {
    repositories { google() }
    dependencies { classpath("com.android.tools:r8:9.5.34") }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
