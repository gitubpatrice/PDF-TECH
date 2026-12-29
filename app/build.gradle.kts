import com.android.build.api.variant.FilterConfiguration
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Module `:app` : l'interface et les données de l'appli, dans le processus principal (D-050).
// Bâti sur `app/build.gradle.kts` de Read Files Tech (commit 3f474a8), relu le 2026-12-08 (D-016).

plugins {
    alias(libs.plugins.android.application)
    // Pas de `org.jetbrains.kotlin.android` : AGP 9 compile Kotlin lui-même.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

// -------------------------------------------------------------------------------------------------
// Version : `version.properties` est la source unique, lue sans valeur de repli (voir son en-tête).
// -------------------------------------------------------------------------------------------------
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    require(f.exists()) { "version.properties introuvable à la racine du projet." }
    f.inputStream().use { load(it) }
}
val appVersionCode: Int = requireNotNull(versionProps.getProperty("versionCode")?.trim()?.toIntOrNull()) {
    "versionCode absent de version.properties, ou pas un entier."
}
val appVersionName: String = requireNotNull(versionProps.getProperty("versionName")?.trim()?.ifBlank { null }) {
    "versionName absent de version.properties, ou vide."
}

// -------------------------------------------------------------------------------------------------
// Prendre la place de l'appli installée : SUR DEMANDE, jamais par défaut (D-010)
//
// Sous l'applicationId réel, une simple installation de cette build écraserait PDF Tech 1.x : même paquet,
// même bac à sable, mêmes données. Tant que le portage n'est pas prouvé, elle ne doit pas le pouvoir. Par
// défaut, le paquet porte donc le suffixe `.next` : un autre bac à sable, d'où cette build NE PEUT PAS voir
// les documents, réglages et récents de l'utilisateur. L'isolement est une propriété du système, pas une
// discipline à tenir. Le manifeste de la 1.13.7 n'a aucun <activity-alias> : le suffixe n'en casse aucun
// (relu le 2026-12-08).
//
// La bascule (phase 9, une fois la parité vérifiée sur appareil) :
//     ./gradlew assembleRelease -Ppdftech.replaceFlutter=true
// ⚠️ Irréversible pour l'utilisateur : cette build s'installe PAR-DESSUS PDF Tech et ouvre ses vraies données.
//
// Lu sur la LIGNE DE COMMANDE seulement (`-P`), jamais dans un gradle.properties : `providers.gradleProperty`
// lit aussi ~/.gradle/gradle.properties et les variables ORG_GRADLE_PROJECT_*, et une ligne oubliée là ferait
// de chaque build de la machine une build qui remplace l'appli (revue de sécurité du socle de RFT, B3).
// -------------------------------------------------------------------------------------------------
val replaceFlutter: Boolean = gradle.startParameter.projectProperties["pdftech.replaceFlutter"] == "true"

val baseApplicationId = "com.pdftech.pdf_tech"
val effectiveApplicationId = if (replaceFlutter) baseApplicationId else "$baseApplicationId.next"

if (replaceFlutter) {
    logger.lifecycle(
        """
        ⚠️  BUILD QUI PREND LA PLACE DE L'APPLI INSTALLÉE — applicationId = $baseApplicationId
            Cet APK s'installe PAR-DESSUS PDF Tech 1.x et ouvre les vraies données de l'utilisateur.
        """.trimIndent(),
    )
}

// -------------------------------------------------------------------------------------------------
// Signature : keystore.properties à la racine, jamais commité (.gitignore, D-012). Absent, la release ISOLÉE
// se rabat sur la clé de debug : c'est ainsi que la CI exerce R8 sans la vraie clé. Une release qui prend la
// place de l'appli Flutter ne le fait jamais (garde plus bas) : signée de la clé publique de debug, elle ne
// mettrait personne à jour, et qui l'installerait resterait bloqué avec elle.
// -------------------------------------------------------------------------------------------------
val keystoreFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) }
}
val signingKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
if (keystoreFile.exists()) {
    // Chaque clé nommée : un fichier partiel échouerait sinon tard, sur un chemin ou un mot de passe nul.
    signingKeys.forEach { key ->
        require(!keystoreProps.getProperty(key).isNullOrBlank()) { "keystore.properties n'a pas de $key." }
    }
}
val hasReleaseKey = keystoreFile.exists()

// -------------------------------------------------------------------------------------------------
// Langues : les dossiers traduits SONT la liste (D-009, docs/03-ARCHITECTURE.md §10, R-24)
//
// L'anglais est dans values/, la langue de repli ; chaque values-XX/ qui porte un strings.xml est une langue
// livrée. Les deux gestes qui livrent une langue lisent cette seule liste, pour qu'un nouveau dossier ne
// puisse être oublié dans aucun : `localeFilters` (une langue absente là est RETIRÉE de l'APK sans erreur,
// avec les traductions AndroidX des quatre-vingts autres), et le choix de langue par appli d'Android 13+,
// dont AGP écrit la liste depuis les mêmes ressources (`generateLocaleConfig`, res/resources.properties nomme
// la langue de values/). Un dossier `values-…` qui porte un strings.xml sans être une langue reconnue arrête
// la build : il serait sinon ignoré sans un mot. tools/check-translations.py vérifie les traductions,
// tools/check-release-apks.py les langues que l'APK contient au bout du compte.
// -------------------------------------------------------------------------------------------------
// `car` est le mode d'interface voiture, trois lettres comme une langue (exclusion reprise de RFT).
val languageFolder = Regex("values-((?!car$)[a-z]{2,3}(?:-r[A-Z]{2})?)")
val shippedLanguages: List<String> = listOf("en") + file("src/main/res").listFiles().orEmpty()
    .filter { it.name.startsWith("values-") && File(it, "strings.xml").isFile }
    .map { folder ->
        requireNotNull(languageFolder.matchEntire(folder.name)?.groupValues?.get(1)) {
            "${folder.name}/strings.xml : un dossier de textes qui n'est pas une langue (attendu values-xx ou values-xx-rYY)."
        }
    }
    .sorted()

android {
    // AGP glisse dans le bloc de signature de l'APK une liste CHIFFRÉE de nos dépendances, pour la console de
    // Google Play. PDF Tech n'est pas sur Play : un blob illisible n'a pas sa place dans un binaire qu'on veut
    // vérifiable (mesuré sur Agenda Tech : 9 085 octets).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // Le `namespace` (paquet du code et de la classe R) est celui de l'appli publiée et ne suit JAMAIS
    // l'applicationId : les noms relatifs du manifeste s'y résolvent, et le lanceur retient ces noms complets
    // (D-014).
    namespace = "com.pdftech.pdf_tech"
    // compileSdk 37, comme App Manager Tech et Read Files Tech : les AndroidX bâtis pour AGP 9 l'exigent.
    compileSdk = 37

    defaultConfig {
        // ⚠️ PAS l'applicationId réel par défaut : voir le bloc plus haut.
        applicationId = effectiveApplicationId
        // D-002 : Android 7 (API 24-25) garde la 1.13.7.
        minSdk = 26
        targetSdk = 36

        versionCode = appVersionCode
        versionName = appVersionName

        // Deux applis côte à côte dans le lanceur doivent se distinguer d'un coup d'œil. Un placeholder du
        // manifeste et PAS un `resValue` : `app_name` est traduit, et une chaîne générée dans values/ perd
        // contre values-fr/ sur un téléphone en français, le renommage ne ferait rien sans le dire (mesuré
        // sur SMS Tech, 2026-09-07).
        manifestPlaceholders["appLabel"] = if (replaceFlutter) "PDF Tech" else "PDF Tech (Kotlin)"
        // Permet à un test d'énoncer la règle d'isolement (applicationId = base + ".next" sauf bascule) au lieu
        // de constater seulement la variante sur laquelle il tourne.
        buildConfigField("boolean", "REPLACES_FLUTTER_APP", replaceFlutter.toString())
        buildConfigField("String", "FLUTTER_APPLICATION_ID", "\"$baseApplicationId\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Le corpus de PDF d'essai, comme pour les tests du moteur (engine/build.gradle.kts) : une seule copie.
    sourceSets {
        getByName("androidTest").assets.directories.add(rootProject.layout.projectDirectory.dir("corpus").asFile.path)
        // La borne de temps des tests instrumentés, la même pour les deux modules (TestTimeLimit).
        val sharedAndroidTest = rootProject.layout.projectDirectory.dir("src/sharedAndroidTest").asFile
        getByName("androidTest").kotlin.directories.add("$sharedAndroidTest/java")
        getByName("androidTest").resources.directories.add("$sharedAndroidTest/resources")
        // Le test d'architecture (D-064) : son lecteur de classes et sa mécanique, les mêmes que pour le moteur.
        getByName("test").kotlin.directories.add(rootProject.layout.projectDirectory.dir("src/sharedTest/java").asFile.path)
    }

    signingConfigs {
        create("release") {
            if (hasReleaseKey) {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Pas d'applicationIdSuffix en debug : c'est le suffixe `.next` ci-dessus qui tient une build de debug
        // loin de la vraie appli.
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Les mêmes ABI que la 1.13.7, chacune avec son rang dans le versionCode (plus bas).
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    // L'APK universel porte les ABI des APK séparés, et aucune autre : androidx.graphics.path (Compose) livre aussi
    // du x86 32 bits, qu'aucun APK séparé ne couvre et que la 1.13.7 ne livrait pas (vu dans l'APK le 2026-12-08 ;
    // même règle que Read Files Tech pour Tesseract).
    packaging {
        resources {
            // bcprov, bcpkix et bcutil 1.86 portent chacun le MÊME `META-INF/LICENSE.md` : un seul est gardé (Read
            // Files Tech, `app/build.gradle.kts:219-220`, commit 3f474a8).
            pickFirsts += "META-INF/LICENSE.md"
        }
        jniLibs {
            excludes += "lib/x86/**"
        }
    }

    androidResources {
        // Les CMaps CJK prédéfinies de PdfBox-Android, retirées (D-004, Patrice, 2026-12-04 : −1,26 Mo d'APK). Liste
        // de Read Files Tech (`app/build.gradle.kts:229-240`, commit 3f474a8, D-016). Gardées : Identity-H/V, celles
        // des polices CID EMBARQUÉES d'Edge, de Word et de LibreOffice. Leur prix, mesuré par le prototype : le texte
        // d'un PDF CJK dont la police n'est pas embarquée (`UniJIS-UCS2-H`) est perdu pour l'extraction ; son rendu,
        // celui de PdfRenderer, reste entier. Des FICHIERS seulement (`<file>`) : les motifs ignorent la casse, et un
        // `Uni*` nu retirait aussi le dossier `unicode/` de FontBox (son Scripts.txt, 167 Ko), vu par Read Files Tech.
        ignoreAssetsPatterns += listOf(
            "83pv-*", "90ms-*", "90msp-*", "90pv-*", "Add-*", "Ext-*", "Adobe-*", "B5pc-*", "CNS-*", "ETen*",
            "EUC-*", "GB-*", "GBK-*", "GBK2K-*", "GBKp-*", "GBpc-*", "HKscs-*", "KSC-*", "KSCms-*", "KSCpc-*",
            "Uni*", "H", "V",
        ).map { "<file>$it" }
        localeFilters += shippedLanguages
        generateLocaleConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.useJUnitPlatform() }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// -------------------------------------------------------------------------------------------------
// versionCode par APK = base × 10 + rang de l'ABI (D-013), le schéma de Notes Tech et de Read Files Tech.
// `version.properties` reste la source unique : le rang ne s'applique qu'aux SORTIES.
// -------------------------------------------------------------------------------------------------
val abiRanks = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 3)
// Un rang tient en un chiffre (le rang 10 de la base N vaudrait le rang 0 de la base N + 1), et chacun diffère.
require(abiRanks.values.all { it in 1..9 }) { "Les rangs d'ABI tiennent en un chiffre : $abiRanks" }
require(abiRanks.values.toSet().size == abiRanks.size) { "Les rangs d'ABI sont distincts : $abiRanks" }
val universalRank = 0
require(universalRank !in abiRanks.values) { "Le rang de l'universel diffère de chaque rang d'ABI" }

// ⚠️ Un PLANCHER, pas une preuve : le code le plus haut publié par la ligne Flutter au moment de l'écrire (1.13.7,
// APK x86_64, D-013). Même l'APK universel du portage (rang 0, le plus bas) doit passer au-dessus, sinon qui a
// installé cet APK reçoit INSTALL_FAILED_VERSION_DOWNGRADE.
val highestFlutterCodePublished = 15307
require(appVersionCode * 10 + universalRank > highestFlutterCodePublished) {
    "La base de versionCode $appVersionCode donne ${appVersionCode * 10}, pas au-dessus de $highestFlutterCodePublished " +
        "(PDF Tech 1.13.7, x86_64) : la mise à jour serait refusée sur les téléphones qui l'ont installée."
}

// Une release qui prend la place de l'appli Flutter doit être signée de la vraie clé : refusée sinon, avant
// tout empaquetage (revue de sécurité du socle de RFT, B1). Chaque tâche qui écrit un artefact de release
// signé, relevée par `:app:tasks --all` sous AGP 9.4.1 par RFT : un AAB (`bundleRelease`) passe par
// packageReleaseBundle et signReleaseBundle, jamais par packageRelease.
val releasePackagingTasks = setOf("packageRelease", "packageReleaseBundle", "signReleaseBundle", "packageReleaseUniversalApk")
gradle.taskGraph.whenReady {
    val packagesARelease = allTasks.any { it.project == project && it.name in releasePackagingTasks }
    if (replaceFlutter && packagesARelease && !hasReleaseKey) {
        throw GradleException(
            "Une release avec -Ppdftech.replaceFlutter=true exige keystore.properties : signée de la clé de debug, " +
                "elle ne s'installerait par-dessus le PDF Tech de personne et ne pourrait jamais être mise à jour.",
        )
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .find { it.filterType == FilterConfiguration.FilterType.ABI }
                ?.identifier
            // Une sortie SANS filtre d'ABI est l'APK universel. Une ABI sans rang doit faire ÉCHOUER la
            // configuration, jamais livrer un APK dont personne n'a choisi le code.
            val rank = if (abi == null) universalRank else abiRanks[abi] ?: error("Sortie d'ABI sans rang : $abi")
            output.versionCode.set(appVersionCode * 10 + rank)
        }
    }
}

dependencies {
    implementation(project(":engine"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.tink.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    // R8 n'en garde que les icônes employées.
    implementation(libs.compose.material.icons.extended)

    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    implementation(libs.hilt.lifecycle.viewmodel.compose)

    debugImplementation(libs.compose.ui.tooling)
    // L'activité vide où un test pose un écran seul.
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.truth)
    testImplementation(libs.org.json)
    // Pour les classes fautives du test d'architecture (D-064) : `:app` lui-même ne voit pas PdfBox (R-01).
    testCompileOnly(libs.pdfbox.android)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.security.crypto)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.coroutines.test)
    androidTestImplementation(libs.truth)
}
