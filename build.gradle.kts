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
    alias(libs.plugins.hilt)                apply false
    alias(libs.plugins.ksp)                 apply false
    alias(libs.plugins.detekt)
}

// Une seule famille BouncyCastle (Read Files Tech, `app/build.gradle.kts:348-363`, commit 3f474a8, D-016).
// PdfBox-Android 2.0.27.0 tire la famille `jdk15to18` en 1.72 (10 avis OSV) : elle est remplacée en entier par
// `jdk18on` à la version du catalogue, plutôt qu'exclue — exclue, PdfBox ne peut même plus construire le
// gestionnaire qui refuse en mots un fichier chiffré par certificat (`NoClassDefFoundError` sur
// `org.bouncycastle.cms.CMSException`, mesuré par Read Files Tech). Posée ici, pour toutes les configurations de
// tous les modules (docs/03-ARCHITECTURE.md §13) : dans `:engine` seul, elle ne toucherait pas le classpath de
// `:app`, d'où sort l'APK, et l'ancienne famille y reviendrait en silence.
allprojects {
    configurations.configureEach {
        resolutionStrategy.dependencySubstitution {
            substitute(module("org.bouncycastle:bcprov-jdk15to18")).using(module(rootProject.libs.bcprov.get().toString()))
                .because("même famille que bcprov-jdk18on ; la 1.72 a 10 avis OSV")
            substitute(module("org.bouncycastle:bcpkix-jdk15to18")).using(module(rootProject.libs.bcpkix.get().toString()))
                .because("même famille que bcprov-jdk18on")
            substitute(module("org.bouncycastle:bcutil-jdk15to18")).using(module(rootProject.libs.bcutil.get().toString()))
                .because("même famille que bcprov-jdk18on")
        }
    }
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
