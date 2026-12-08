// PDF Tech 2.0, portage Kotlin natif de la 1.13.7 Flutter (plan et décisions : dépôt de chantier
// `pdf_tech_kotlin_proto`, docs/00-PLAN-PORTAGE.md, docs/01-DECISIONS.md, docs/03-ARCHITECTURE.md).
// Dépôts de Read Files Tech (`settings.gradle.kts`, commit 3f474a8), relus le 2026-12-08 (D-016).
pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // JitPack (Tesseract4Android, D-006) entre avec l'OCR, en `exclusiveContent` et épinglé par SHA-256
        // dans gradle/verification-metadata.xml, comme dans Read Files Tech.
    }
}

rootProject.name = "PDF Tech"

// Deux modules (D-050, docs/03-ARCHITECTURE.md §2) : `:engine`, le moteur, qui tourne dans le processus
// `:pdf` sauf ses paquets publics `contract` et `client` ; `:app`, l'interface et les données de l'appli.
include(":app")
include(":engine")
