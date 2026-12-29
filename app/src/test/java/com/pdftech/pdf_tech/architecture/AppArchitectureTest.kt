package com.pdftech.pdf_tech.architecture

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.MainActivity
import com.pdftech.pdf_tech.architecture.faults.R05
import com.pdftech.pdf_tech.engine.client.Engine
import com.pdftech.pdf_tech.engine.client.IEngineService
import org.junit.jupiter.api.Test
import java.io.File

/** La structure de l'appli (docs/03-ARCHITECTURE.md §2 et §15 ; D-064), lue dans ses classes compilées et ses sources. */
class AppArchitectureTest {
    /** Sans ce que Hilt écrit, des sources Java quand l'appli n'en a aucune à elle, ni les classes des ressources. */
    private val files = ClassFile.compiledWith(MainActivity::class.java).filterNot { it.isFromJava || it.isResources }
    private val faults = ClassFile.besides(R05::class.java)
    private val architecture = Architecture(files, packages, rules + wire(), faults)
    private val sources = KotlinSource.allIn(SOURCES)

    @Test
    fun `the whole app is read, and nothing else`() {
        assertThat(files.size).isAtLeast(FEWEST_CLASSES)
        assertThat(files.filterNot { it.name.startsWith("$ROOT.") }.map { it.name }).isEmpty()
        assertThat(SOURCES.walk().filter { it.extension == "java" }.toList()).isEmpty()
    }

    /** Un autre dossier échapperait aux règles de source. */
    @Test
    fun `the sources live where the rules read them`() {
        assertThat(File("src").list()!!.toSet() - setOf("test", "androidTest")).containsExactly("main")
        assertThat(File("src/main").list()).asList().containsExactly("AndroidManifest.xml", "java", "res")
    }

    @Test
    fun `the app follows its rules`() = assertThat(architecture.breaches()).isEmpty()

    @Test
    fun `every line of the rules guards something`() = assertThat(architecture.deadLines()).isEmpty()

    /** R-22 : chaque attrape-tout a sa place et sa raison, écrites dans l'architecture. */
    @Test
    fun `wide catches live where the architecture says`() {
        assertThat(sources.wideCatches()).containsExactlyEntriesIn(WIDE_CATCHES)
        assertThat(sources.filterValues { "runCatching" in it.code }.keys).isEmpty()
    }

    /** R-23 : un code de plus dans le contrat ne doit pas compiler sans son texte. */
    @Test
    fun `the texts of the engine have no fallback`() {
        assertThat(sources.getValue("ui/common/EngineTexts.kt").fallbacks()).isEqualTo(0)
    }

    /** R-24 : un texte visible vient des ressources ; ce qui reste écrit dans les écrans ne se voit pas. */
    @Test
    fun `the screens hold no visible text`() {
        val written = sources
            .filterKeys { it.startsWith("ui/") || it == "MainActivity.kt" }
            .mapValues { (_, source) -> source.literals.toList() }
            .filterValues { it.isNotEmpty() }
        assertThat(written).containsExactlyEntriesIn(INVISIBLE_LITERALS)
    }

    /** R-03 : les interfaces du fil, publiques parce qu'AIDL les écrit ainsi ; lues, pour qu'une de plus soit gardée aussi. */
    private fun wire() = Rule(
        id = "R-03",
        classes = ClassFile.compiledWith(Engine::class.java, IEngineService::class.java)
            .filter { it.isFromJava }
            .map { it.outer }
            .distinct(),
    )

    private companion object {
        const val ROOT = "com.pdftech.pdf_tech"
        const val FEWEST_CLASSES = 150
        val SOURCES = File("src/main/java/com/pdftech/pdf_tech")

        const val CONTRACT = "engine.contract"
        const val CLIENT = "engine.client"
        const val ACCEPT = "$ROOT.$CONTRACT.Plan.accept"
        val data = setOf("data.files", "data.outputs", "data.work")
        val screen = data + setOf("core", "ui.common", "ui.theme", CONTRACT, CLIENT, PackageMap.R)

        val packages = PackageMap(
            ROOT,
            mapOf(
                "" to setOf("core", "data.settings", "startup", "ui.navigation", "ui.theme"),
                "core" to emptySet(),
                "di" to data + setOf("core", "startup", CONTRACT, CLIENT),
                "startup" to setOf("core", "data.legacy", "data.outputs", "data.recents", "data.settings", "data.work", CLIENT),
                "data.browse" to setOf("core", "data.files", "data.settings"),
                "data.files" to setOf("core", CONTRACT, CLIENT),
                "data.legacy" to setOf("core", "data.files", "data.outputs", "data.recents", "data.settings"),
                "data.outputs" to setOf("core", "data.files", "data.work", CONTRACT),
                "data.recents" to setOf("core", "data.files"),
                "data.settings" to setOf("core"),
                "data.work" to setOf("core", CONTRACT),
                "ui.theme" to setOf("core"),
                "ui.browse" to screen + setOf("data.browse", "data.recents"),
                "ui.common" to screen - "ui.common" + "data.recents",
                "ui.document" to screen + "data.recents",
                "ui.home" to screen + setOf("data.browse", "data.legacy", "data.recents", "data.settings"),
                "ui.legacy" to screen + "data.legacy",
                "ui.navigation" to setOf(
                    "core",
                    "data.browse",
                    "data.files",
                    "ui.browse",
                    "ui.common",
                    "ui.document",
                    "ui.home",
                    "ui.legacy",
                    "ui.theme",
                    "ui.tools.rotate",
                ),
                "ui.tools.rotate" to screen,
            ),
        )

        val rules = listOf(
            CommonRules.readers(),
            Rule(
                id = "R-05",
                inside = setOf("$ROOT.ui", "$ROOT.MainActivity"),
                classes = listOf(
                    "java.io.File",
                    "java.io.FileInputStream",
                    "java.io.FileOutputStream",
                    "java.nio.file.",
                    "kotlin.io.FilesKt",
                    "android.content.ContentResolver",
                    "android.os.ParcelFileDescriptor",
                    "android.provider.DocumentsContract",
                    "android.provider.MediaStore",
                ),
                members = listOf("*.getContentResolver", "*.openFileInput", "*.openFileOutput"),
            ),
            CommonRules.threads(
                outside = setOf("$ROOT.di"),
                exceptions = mapOf(
                    "$ROOT.core.CancellingKt" to
                        Exemption("la portée de l'appelant, pour relayer son annulation", CommonRules.NEW_SCOPE),
                ),
            ),
            Rule(
                id = "R-12",
                members = listOf(ACCEPT),
                exceptions = mapOf(
                    "$ROOT.ui.common.ToolRun" to Exemption("l'accord de l'utilisateur, donné une fois pour tous les outils", ACCEPT),
                ),
            ),
            Rule(
                id = "R-18",
                outside = setOf("$ROOT.data.outputs", "$ROOT.data.work"),
                classes = listOf("android.provider.MediaStore"),
                members = CommonRules.fileWriters + listOf(
                    "*.openOutputStream",
                    "*.openAssetFileDescriptor",
                    "android.content.ContentResolver.openFile",
                    "android.content.ContentResolver.insert",
                    "android.content.ContentResolver.update",
                    "android.content.ContentResolver.delete",
                    "android.os.Environment.getExternalStoragePublicDirectory",
                    "android.provider.DocumentsContract.createDocument",
                    "android.provider.DocumentsContract.deleteDocument",
                    "android.provider.DocumentsContract.renameDocument",
                    "android.provider.DocumentsContract.moveDocument",
                    "android.provider.DocumentsContract.copyDocument",
                    "android.provider.DocumentsContract.removeDocument",
                ),
                exceptions = listOf("PhoneDocuments", "OwnOutputsKt").associate { name ->
                    "$ROOT.data.browse.$name" to
                        Exemption("les PDF du téléphone, en lecture seule (D-069, D-070)", "android.provider.MediaStore")
                } + mapOf(
                    "$ROOT.data.files.Documents" to Exemption(
                        "un document de nos listes, en lecture seule (D-066, A1)",
                        "android.os.ParcelFileDescriptor.open",
                    ),
                    "$ROOT.data.legacy.LegacyCopies" to Exemption(
                        "les copies privées de la 1.x, déplacées du cache aux fichiers de l'appli",
                        "java.nio.file.Files.move",
                        "java.io.FileOutputStream.<init>",
                    ),
                ),
            ),
            Rule(
                id = "R-18",
                outside = setOf("$ROOT.data.files", "$ROOT.data.outputs", "$ROOT.data.work"),
                classes = listOf("android.content.ContentProviderClient", "android.provider.DocumentsContract"),
                members = listOf("*.openFileDescriptor"),
                exceptions = listOf("Place", "ProviderFolders").associate { name ->
                    "$ROOT.data.browse.$name" to
                        Exemption("un dossier confié, en lecture seule (D-069)", "android.provider.DocumentsContract")
                },
            ),
            // Rendue ailleurs, la permission d'un document serait perdue pour qui la tient encore (D-066, C3).
            Rule(
                id = "R-27",
                outside = setOf("$ROOT.data.files.DocumentAccess"),
                members = listOf("*.takePersistableUriPermission", "*.releasePersistableUriPermission"),
            ),
            // La borne de ce qui se prête est là, et nulle part ailleurs (D-069, 7).
            Rule(
                id = "R-28",
                outside = setOf("$ROOT.data.files.ProviderFilesKt"),
                classes = listOf("androidx.core.content.FileProvider"),
            ),
            CommonRules.logs(
                exceptions = mapOf(
                    "$ROOT.di.AppModule" to Exemption("un travail interrompu : la classe de l'erreur seulement", CommonRules.LOG),
                    "$ROOT.startup.StartupStepKt" to Exemption("une étape manquée : la classe de l'erreur seulement", CommonRules.LOG),
                ),
            ),
        )

        /** R-22 : par fichier, le nombre de `catch` larges ; la raison de chacun est à sa place, et dans l'architecture §7. */
        val WIDE_CATCHES = mapOf(
            "core/LoadOrFailure.kt" to 1,
            "data/browse/Browser.kt" to 1,
            "data/legacy/LegacyDocuments.kt" to 1,
            "data/outputs/MediaStoreTarget.kt" to 1,
            "ui/common/ToolRun.kt" to 1,
        )

        /** R-24 : des clés, des routes, et ce que dit une erreur de programmation. */
        val INVISIBLE_LITERALS = mapOf(
            "ui/browse/BrowseScreen.kt" to listOf("", ""),
            "ui/browse/BrowseViewModel.kt" to listOf("place", "un écran de fichiers sans lieu", ""),
            "ui/common/DocumentTool.kt" to listOf("document"),
            "ui/common/EngineTexts.kt" to listOf("CyclomaticComplexMethod"),
            "ui/common/PasswordEntry.kt" to listOf("", ""),
            "ui/common/SearchField.kt" to listOf(""),
            "ui/common/ToolRun.kt" to
                listOf("un accord demandé sans essai", "un accord demandé sans plan", "enregistrer avant d'exécuter"),
            "ui/document/DocumentViewModel.kt" to listOf("un écran de document sans document"),
            "ui/home/DocumentsTab.kt" to listOf("", "\$title \${it.recent.ref}"),
            "ui/home/ToolsTab.kt" to listOf(""),
            "ui/navigation/AppNavigation.kt" to listOf("home", "legacy", "document", "browse", "tool/\$name"),
            "ui/navigation/DocumentArgument.kt" to listOf("provider:", "local:"),
            "ui/navigation/PlaceArgument.kt" to listOf("phone", "volumes", "disk:", "tree:"),
            "ui/navigation/ReceivedDocuments.kt" to listOf("received"),
            "ui/navigation/TextArgument.kt" to listOf(
                "\$route?\$key={\$key}",
                "\$route?\$key=\${serializeAsValue(value)}",
                "un argument absent ne s'écrit pas dans une route",
            ),
            "ui/tools/rotate/RotateViewModel.kt" to listOf("rotation"),
        )
    }
}
