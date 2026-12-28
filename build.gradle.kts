// Build racine de PDF Tech. Aucun numéro de version ici : tous vivent dans gradle/libs.versions.toml.
// Recopié de Read Files Tech (`build.gradle.kts`, commit 3f474a8) le 2026-12-08 (D-016).

import io.gitlab.arturbosch.detekt.Detekt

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

// Une fonction `@Test` qui rend une valeur (`= assertThat(…).containsAtLeast(…)`) n'est pas jouée : JUnit 6 n'en fait
// qu'un avertissement, et la suite reste verte. Ici, c'est un échec (vu le 2026-12-28 : deux tests sur six).
allprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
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

// Les règles de detekt, chacune vue échouer (R-26 ; D-064, C) : les fichiers fautifs, avec la même configuration.
// Signaler y est le bon résultat : c'est tools/check-detekt-faults.py, sur le rapport, qui juge.
tasks.register<Detekt>("detektFaults") {
    description = "Analyse les fichiers fautifs de config/detekt/fautes"
    setSource(files("config/detekt/fautes"))
    config.setFrom(files("config/detekt/detekt.yml"))
    buildUponDefaultConfig = true
    ignoreFailures = true
    // Le rapport se juge : jamais celui d'une analyse passée.
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    reports {
        listOf(html, sarif, md, txt).forEach { it.required = false }
        xml.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/detekt/faults.xml")
    }
}
