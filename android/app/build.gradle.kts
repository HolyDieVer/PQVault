plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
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
        versionCode = 7
        versionName = "0.6.0-prototype"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
            // This prototype keeps the existing development signer so local updates retain app data.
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
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-intents:3.6.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
}
