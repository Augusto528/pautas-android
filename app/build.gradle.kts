plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

android {
    namespace = "app.pautas"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "app.pautas"
        minSdk = 29
        targetSdk = 36
        // -Pversao e -PenderecoAtualizacao existem para o teste de atualização em tools/tablet.sh
        val version = providers.gradleProperty("versao").getOrElse("2.2.0")
        versionName = version
        versionCode = version.split('.').fold(0) { a, n -> a * 100 + n.toInt() }
        val updates = providers.gradleProperty("enderecoAtualizacao")
        buildConfigField("String", "UPDATE_URL", "\"${updates.getOrElse("https://api.github.com/repos/Augusto528/pautas-android/releases/latest")}\"")
        manifestPlaceholders["cleartext"] = updates.isPresent
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Chave de teste fixa (PAUTAS_KEYSTORE) para que uma versão nova instale por cima da anterior; sem ela, a de depuração.
    val keystore = System.getenv("PAUTAS_KEYSTORE")
    if (keystore != null) signingConfigs.create("test") { storeFile = file(keystore); storePassword = System.getenv("PAUTAS_KEYSTORE_PASSWORD"); keyAlias = "pautas"; keyPassword = storePassword }
    buildTypes { release { isMinifyEnabled = true; signingConfig = signingConfigs.getByName(if (keystore != null) "test" else "debug"); proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    androidResources { noCompress += "sf2" }
    testOptions { unitTests { isIncludeAndroidResources = true } }
    sourceSets["androidTest"].kotlin.directories.add("../core/src/fixtures/kotlin")
    sourceSets["test"].kotlin.directories.add("../core/src/fixtures/kotlin")
}

// Os testes locais usam a biblioteca nativa do Ink para JVM; a de Android só existe no aparelho.
configurations.configureEach {
    if (name.endsWith("UnitTestRuntimeClasspath")) exclude(group = "androidx.ink", module = "ink-nativeloader-android")
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.ink:ink-authoring:1.0.0")
    implementation("androidx.ink:ink-brush:1.0.0")
    implementation("androidx.ink:ink-strokes:1.0.0")
    implementation("androidx.input:input-motionprediction:1.0.1")
    implementation("com.google.android.gms:play-services-auth:22.0.0")     // só para o login da sincronização pelo Drive

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.ink:ink-nativeloader-jvm:1.0.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
