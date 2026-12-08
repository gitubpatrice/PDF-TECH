// Build racine de PDF Tech. Aucun numéro de version ici : tous vivent dans gradle/libs.versions.toml.
// Recopié de Read Files Tech (`build.gradle.kts`, commit 3f474a8) le 2026-12-08 (D-016).

// La version du compilateur Kotlin, comme vrai plafond (mécanisme d'App Manager Tech, où il a été mesuré).
// Sous AGP 9, le plugin Gradle de Kotlin est une dépendance d'AGP lui-même, et Gradle garde la version la
// PLUS HAUTE demandée : un AGP futur pourrait monter le compilateur au-delà de ce que CodeQL accepte sans
// qu'aucun fichier de ce dépôt change. `strictly` le tient à la version du catalogue : Gradle ramène toute
// demande plus haute à celle-ci, et un AGP qui exigerait vraiment un KGP plus récent casse bruyamment.
buildscript {
    dependencies {
        constraints {
            classpath("org.jetbrains.kotlin:kotlin-gradle-plugin") {
                version { strictly(libs.versions.kotlin.get()) }
                because("CodeQL 2.27 refuse Kotlin 2.4.20 et au-delà ; le compilateur doit être celui du catalogue")
            }
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library)     apply false
    alias(libs.plugins.kotlin.compose)      apply false
    alias(libs.plugins.kotlin.parcelize)    apply false
    alias(libs.plugins.detekt)
}

// detekt, bloquant, sans liste d'exceptions tolérées (baseline) : config/detekt/detekt.yml.
allprojects {
    apply(plugin = rootProject.libs.plugins.detekt.get().pluginId)

    detekt {
        config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
        buildUponDefaultConfig = true
        // Tous les jeux de sources sous src/ : une liste fixe de dossiers laisserait le suivant (src/debug,
        // src/main/kotlin) hors de toute analyse (trou trouvé sur App Manager Tech).
        source.setFrom(files("src"))
        autoCorrect = false
        parallel = true
    }

    dependencies {
        add("detektPlugins", rootProject.libs.detekt.formatting)
    }
}
