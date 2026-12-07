plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

dependencyLocking { lockAllConfigurations() }

android {
    namespace = "org.pqvault.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "org.pqvault.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "0.6.4-biometric-fix-prototype"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Prototype signer; different build hosts may use different development keys.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    packaging { jniLibs.useLegacyPackaging = false }
}

tasks.withType<Test>().configureEach {
    jvmArgs("-Djava.library.path=${rootProject.projectDir.parentFile}/target/debug")
    systemProperty("pqvault.projectRoot", rootProject.projectDir.parentFile.absolutePath)
}

// Give the CLI scanner the actual Kotlin classpath without adding a Gradle plugin.
tasks.register("writeSonarLibraries") {
    group = "verification"
    description = "Writes the Kotlin dependency JAR classpath for the CLI SonarQube scanner."
    dependsOn("compileDebugKotlin")
    doLast {
        val jars = tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileDebugKotlin")
            .get().libraries.filter { it.isFile && it.extension == "jar" }.files
        check(jars.isNotEmpty()) { "No Kotlin dependency JARs found for SonarQube" }
        val report = layout.buildDirectory.file("sonar/libraries.properties").get().asFile
        report.parentFile.mkdirs()
        report.writeText("sonar.java.libraries=${jars.joinToString(",") { it.absolutePath }}\n")
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso.intents)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.junit)
}
