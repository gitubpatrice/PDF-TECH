package com.pdftech.pdf_tech.architecture

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.architecture.faults.R13
import com.pdftech.pdf_tech.engine.client.Engine
import com.pdftech.pdf_tech.engine.client.IEngineService
import org.junit.jupiter.api.Test
import java.io.File

/** La structure du moteur (docs/03-ARCHITECTURE.md §2 et §15 ; D-064), lue dans ses classes compilées et ses sources. */
class EngineArchitectureTest {
    private val files = ClassFile.compiledWith(Engine::class.java, IEngineService::class.java)
    private val faults = ClassFile.besides(R13::class.java)
    private val architecture = Architecture(files, packages, rules, faults)
    private val sources = KotlinSource.allIn(File("src/main/java/com/pdftech/pdf_tech/engine"))

    /** Un autre dossier échapperait aux règles de source ; et le moteur n'a pas de texte à traduire, donc pas de `res` (R-23). */
    @Test
    fun `the sources live where the rules read them`() {
        assertThat(File("src").list()!!.toSet() - setOf("test", "androidTest", "sharedTest")).containsExactly("main")
        assertThat(File("src/main").list()).asList().containsExactly("AndroidManifest.xml", "aidl", "java")
    }

    @Test
    fun `the whole engine is read, and nothing else`() {
        assertThat(files.size).isAtLeast(FEWEST_CLASSES)
        assertThat(files.filterNot { it.name.startsWith("$ROOT.") }.map { it.name }).isEmpty()
    }

    @Test
    fun `the engine follows its rules`() = assertThat(architecture.breaches()).isEmpty()

    @Test
    fun `every line of the rules guards something`() = assertThat(architecture.deadLines()).isEmpty()

    /** R-07 : une demande sans outil ne doit pas compiler. */
    @Test
    fun `the dispatch has no fallback`() {
        assertThat(sources.getValue("service/Tools.kt").fallbacks()).isEqualTo(0)
    }

    /** R-22 : chaque attrape-tout a sa place et sa raison, écrites dans l'architecture. */
    @Test
    fun `wide catches live where the architecture says`() {
        assertThat(sources.wideCatches()).containsExactlyEntriesIn(WIDE_CATCHES)
        assertThat(sources.filterValues { "runCatching" in it.code }.keys).isEmpty()
    }

    private companion object {
        const val ROOT = "com.pdftech.pdf_tech.engine"
        const val FEWEST_CLASSES = 400

        val packages = PackageMap(
            ROOT,
            mapOf(
                "contract" to emptySet(),
                "client" to setOf("contract"),
                "document" to setOf("contract"),
                "text" to setOf("contract", "document"),
                "raster" to setOf("contract", "document"),
                "write" to setOf("contract", "document"),
                "job" to setOf("contract", "document", "write"),
                "overlay" to setOf("contract", "document", "job"),
                "pages" to setOf("contract", "job", "document", "text", "raster", "write"),
                "service" to setOf("contract", "client", "document", "text", "raster", "write", "job", "overlay", "pages"),
            ),
        )

        const val DOCUMENT = "com.tom_roush.pdfbox.pdmodel.PDDocument"
        const val STRUCTURE = "com.tom_roush.pdfbox.cos.COSDocument"
        const val NAMES = "com.tom_roush.pdfbox.cos.COSName"

        // Les interdits qu'une exception nomme aussi.
        const val LIMIT = "$ROOT.document.Limit.<init>"
        const val NEW_DOCUMENT = "$DOCUMENT.<init>"
        const val SAVE = "$DOCUMENT.save"
        const val IS_ENCRYPTED = "$STRUCTURE.isEncrypted"
        const val PERMISSIONS = "$NAMES.PERMS"
        const val ENCRYPTION = "$NAMES.ENCRYPT"

        val rules = listOf(
            CommonRules.readers(inside = setOf("$ROOT.contract", "$ROOT.client")),
            CommonRules.threads(outside = setOf("$ROOT.service")),
            Rule(
                id = "R-13",
                members = listOf(LIMIT),
                exceptions = mapOf(
                    "$ROOT.document.ToolLimits" to Exemption("les plafonds eux-mêmes", LIMIT),
                    "$ROOT.document.WorkingLimit" to
                        Exemption("le plafond de la place de travail, calculé pour chaque document", LIMIT),
                ),
            ),
            Rule(
                id = "R-14",
                outside = setOf("$ROOT.document"),
                members = listOf(
                    "$DOCUMENT.load",
                    NEW_DOCUMENT,
                    "com.tom_roush.pdfbox.pdfparser.PDFParser.<init>",
                    "com.tom_roush.pdfbox.multipdf.Splitter.<init>",
                    "com.tom_roush.pdfbox.multipdf.PDFMergerUtility.<init>",
                    "com.tom_roush.pdfbox.multipdf.Overlay.<init>",
                    "com.tom_roush.pdfbox.multipdf.PageExtractor.<init>",
                ),
                exceptions = mapOf(
                    "$ROOT.overlay.OverlayBuilder" to Exemption("le calque est un document neuf d'une page", NEW_DOCUMENT),
                ),
            ),
            Rule(
                id = "R-15",
                outside = setOf("$ROOT.document"),
                classes = listOf(
                    "com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.",
                    "com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField",
                ),
                members = listOf(
                    PERMISSIONS,
                    "$NAMES.SIG",
                    "$NAMES.SIG_FLAGS",
                    "$NAMES.BYTERANGE",
                    "$NAMES.DOCMDP",
                    ENCRYPTION,
                    "com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm.isSignaturesExist",
                    "$DOCUMENT.getSignatureDictionaries",
                    "$DOCUMENT.getSignatureFields",
                    "$DOCUMENT.getLastSignatureDictionary",
                    "$DOCUMENT.isEncrypted",
                    "$DOCUMENT.getEncryption",
                    "$DOCUMENT.getCurrentAccessPermission",
                    IS_ENCRYPTED,
                    "$STRUCTURE.getEncryptionDictionary",
                ),
                strings = listOf("UR3", "DocMDP", "FieldMDP", "Perms", "ByteRange", "SigFlags", "Encrypt"),
                exceptions = mapOf(
                    "$ROOT.write.SavePlan" to
                        Exemption("retire les droits d'usage d'Adobe quand les termes les disent perdus", PERMISSIONS, "« UR3 »"),
                    "$ROOT.write.IncrementalWriter" to
                        Exemption("un document chiffré garde un premier élément de /ID, même vide", IS_ENCRYPTED),
                    "$ROOT.write.WrittenSize" to Exemption("ce que le trailer désigne s'écrit, donc se mesure", ENCRYPTION),
                ),
            ),
            Rule(
                id = "R-17",
                outside = setOf("$ROOT.write"),
                members = CommonRules.fileWriters + listOf(
                    SAVE,
                    "$DOCUMENT.saveIncremental",
                    "com.tom_roush.pdfbox.pdfwriter.COSWriter.<init>",
                    "com.tom_roush.pdfbox.multipdf.PDFMergerUtility.setDestinationFileName",
                ),
                exceptions = mapOf(
                    "$ROOT.job.InputCopy" to Exemption(
                        "la copie de l'entrée, dans l'espace de la demande",
                        CommonRules.RANDOM_ACCESS,
                        CommonRules.RENAME,
                        CommonRules.DESCRIPTOR,
                    ),
                    "$ROOT.client.RenderMark" to
                        Exemption("la marque d'un rendu, dans l'espace de la session", CommonRules.RANDOM_ACCESS),
                    "$ROOT.document.Reencryption" to Exemption("un essai de rechiffrement, en mémoire", SAVE),
                ),
            ),
            CommonRules.logs(),
        )

        /** R-22 : par fichier, le nombre de `catch` larges ; la raison de chacun est à sa place, et dans l'architecture §7. */
        val WIDE_CATCHES = mapOf(
            "client/InputOpener.kt" to 1,
            "client/SessionCalls.kt" to 1,
            "client/SessionWire.kt" to 2,
            "document/DocumentOpener.kt" to 2,
            "overlay/ContentNames.kt" to 1,
            "raster/PageRaster.kt" to 1,
            "service/Ends.kt" to 1,
            "service/PageOverlays.kt" to 1,
            "service/PriorityTask.kt" to 1,
            "service/RewrittenCopy.kt" to 1,
            "service/ServedSession.kt" to 1,
        )
    }
}
