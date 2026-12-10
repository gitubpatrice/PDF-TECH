import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Module `:engine` : le moteur (D-050, docs/03-ARCHITECTURE.md §2). Il tourne dans le processus `:pdf`, sauf ses
// paquets publics `contract` et `client`, les seuls que `:app` voit (R-03). Le reste est `internal`, et
// `explicitApi()` oblige à écrire `public` : rien ne devient visible de `:app` par oubli.
// PdfBox-Android, BouncyCastle et Tesseract4Android y entreront en `implementation`, invisibles de `:app`.

plugins {
    alias(libs.plugins.android.library)
    // Ce qui traverse la frontière est `Parcelable` (§4) ; prouvé sous le Kotlin intégré d'AGP 9 le 2026-12-08.
    alias(libs.plugins.kotlin.parcelize)
}

android {
    namespace = "com.pdftech.pdf_tech.engine"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Les règles R8 du moteur (PdfBox, le service) suivent le moteur dans l'APK de `:app`.
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        // Les interfaces de la frontière avec `:pdf` (paquet `client`, §3).
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Le corpus de PDF d'essai (corpus/, produit SANS PdfBox par tools/make_corpus.py, D-054) devient l'asset des
    // tests instrumentés : une seule copie, celle du dépôt. Il n'entre dans aucun APK livré.
    sourceSets {
        getByName("androidTest").assets.directories.add(rootProject.layout.projectDirectory.dir("corpus").asFile.path)
        // Ce que les tests JVM et instrumentés partagent : des PDF écrits octet par octet, sans PdfBox.
        for (tests in listOf("test", "androidTest")) getByName(tests).kotlin.directories.add("src/sharedTest/java")
    }

    // L'APK de test du moteur embarque BouncyCastle : même règle que l'APK de l'appli (app/build.gradle.kts).
    packaging {
        resources {
            pickFirsts += "META-INF/LICENSE.md"
        }
    }

    testOptions {
        unitTests {
            all { it.useJUnitPlatform() }
        }
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // `api` : le client rend des `Flow` à `:app`.
    api(libs.coroutines.core)
    // `implementation` : invisible de `:app` (R-01, R-03). Sa famille BouncyCastle est remplacée dans le build racine.
    implementation(libs.pdfbox.android)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.truth)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.truth)
}
