package com.pdftech.pdf_tech.engine.service

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.pdftech.pdf_tech.engine.client.EngineJobs
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.EngineSessions
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Passwords
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.ModificationKind
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.document.WorkingLimit
import com.pdftech.pdf_tech.engine.document.disguisedOutOfMemory
import com.pdftech.pdf_tech.engine.job.DocumentTool
import com.pdftech.pdf_tech.engine.job.DocumentWork
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.ModifyScope
import com.pdftech.pdf_tech.engine.job.Phase
import com.pdftech.pdf_tech.engine.job.StepProgress
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.MORE_THAN_ANY_DISK
import com.pdftech.pdf_tech.engine.write.Revision
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import com.pdftech.pdf_tech.engine.write.fillDisk
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Ce que fait la sonde, l'outil de Pivoter : il se lit dans un fichier que le test dépose dans l'espace de travail de la
 * demande ([workspaceIn]), comme l'appli y dépose les gros paramètres. La sonde ne tourne qu'à `run`, sur un document
 * que la vraie tâche a copié, ouvert et jugé, et ne reçoit que ce que reçoit un outil sur un document : de quoi
 * s'annuler et dire où elle en est (D-057). Ce qu'elle a vu, elle l'écrit dans l'espace ([ProbeTools.SEEN]), que le
 * test relit ; la vraie tâche enregistre ensuite le document selon la garde.
 */
internal enum class Probe {
    /** Ne modifie rien : la tâche enregistre le document tel quel. */
    DONE {
        override fun act(scope: ModifyScope, workspace: File) = Unit
    },
    BUG {
        override fun act(scope: ModifyScope, workspace: File): Unit = error("sonde")
    },
    PROGRESS {
        override fun act(scope: ModifyScope, workspace: File) = pages(scope, stepMillis = 5)
    },

    /** Comme [PROGRESS], en trois secondes environ, et en lisant l'annulation : une tâche longue et saine. */
    SLOW {
        override fun act(scope: ModifyScope, workspace: File) = pages(scope, stepMillis = 75)
    },
    BAD_PROGRESS {
        override fun act(scope: ModifyScope, workspace: File) {
            scope.progress(2, 4)
            scope.progress(1, 4)
        }
    },

    /** Dépasse son total : l'étape, elle, se borne à sa part ; c'est l'adaptateur qui tient l'outil à son contrat. */
    PROGRESS_BEYOND_ITS_TOTAL {
        override fun act(scope: ModifyScope, workspace: File) {
            scope.progress(4, 4)
            scope.progress(5, 4)
        }
    },

    /** Change de total en cours de route. */
    PROGRESS_WITH_TWO_TOTALS {
        override fun act(scope: ModifyScope, workspace: File) {
            scope.progress(1, 4)
            scope.progress(2, 5)
        }
    },

    /** Note ce que `scratch/` contient pendant que le document est ouvert, hors ce que la sonde y laisse. */
    LOOKS_IN_SCRATCH {
        override fun act(scope: ModifyScope, workspace: File) =
            seen(workspace, File(workspace, Workspace.SCRATCH).list().orEmpty().filter { it != LEFTOVER })
    },

    /** Note ce que désignent les descripteurs ouverts de `:probe` pendant la modification. */
    LISTS_DESCRIPTORS {
        override fun act(scope: ModifyScope, workspace: File) =
            seen(workspace, File("/proc/self/fd").listFiles().orEmpty().mapNotNull(::linkTarget))
    },

    /** S'arrête au premier `checkpoint()` qui suit l'annulation. */
    PATIENT {
        override fun act(scope: ModifyScope, workspace: File) {
            sayInTheTool(scope)
            waitForCancel(scope)
        }
    },

    /** Ne lit jamais l'annulation : un appel natif bloqué. */
    STUCK {
        override fun act(scope: ModifyScope, workspace: File) {
            sayInTheTool(scope)
            Thread.sleep(LONG_MILLIS)
        }
    },

    /** Annulée, elle dure encore un peu, moins que la grâce, puis s'arrête : un appel long qui rend la main. */
    LINGERS_WHEN_CANCELLED {
        override fun act(scope: ModifyScope, workspace: File) {
            sayInTheTool(scope)
            try {
                waitForCancel(scope)
            } catch (cancelled: JobCancelledException) {
                Thread.sleep(LINGER_MILLIS)
                throw cancelled
            }
        }
    },

    /** Annulée, elle manque de mémoire au lieu de s'arrêter. */
    OOM_WHEN_CANCELLED {
        override fun act(scope: ModifyScope, workspace: File) {
            sayInTheTool(scope)
            try {
                waitForCancel(scope)
            } catch (expected: JobCancelledException) {
                exhaustMemory()
            }
        }
    },
    DIE {
        override fun act(scope: ModifyScope, workspace: File) {
            Process.killProcess(Process.myPid())
            error("toujours vivant")
        }
    },
    OOM {
        override fun act(scope: ModifyScope, workspace: File) = exhaustMemory()
    },

    /** Lève le manque de mémoire qu'Android déguise dans `String.getBytes`, sous sa forme seule (D-061, E5). */
    DISGUISED_OOM {
        override fun act(scope: ModifyScope, workspace: File): Unit = throw disguisedOutOfMemory()
    },

    /**
     * Encode en ISO-8859-1, comme `COSWriter` écrit chaque objet, une chaîne que le tas épuisé ne laisse pas encoder :
     * le vrai manque, sous la forme que lui donne l'appareil, qu'elle note avant de le lever (D-061, E5).
     */
    OOM_IN_GET_BYTES {
        override fun act(scope: ModifyScope, workspace: File) {
            val thrown = encodedOnAnExhaustedHeap()
            seen(workspace, listOf(thrown.javaClass.name))
            throw thrown
        }
    },

    /** Déborde la pile, comme `COSWriter` qui descend un document trop profond (D-061, E4, T3). */
    OVERFLOWS_THE_STACK {
        override fun act(scope: ModifyScope, workspace: File) {
            descend()
        }
    },

    /** Note le nombre de binders du service créés dans ce processus. */
    BINDERS {
        override fun act(scope: ModifyScope, workspace: File) = seen(workspace, listOf("${ProbeService.binders.get()}"))
    },

    /**
     * Lit un nom que rien d'autre n'emploie ([LEFT_NAME]), comme PdfBox lit ceux d'un document, et note que sa table
     * des noms le garde : la tâche suivante ne doit plus l'y trouver (D-060, F4).
     */
    LEAVES_A_NAME {
        override fun act(scope: ModifyScope, workspace: File) {
            COSName.getPDFName(LEFT_NAME)
            seen(workspace, listOf(whetherPdfBoxKeeps(LEFT_NAME)))
        }
    },

    /** Note si la table des noms de PdfBox garde encore celui de [LEAVES_A_NAME]. */
    LOOKS_FOR_THE_NAME {
        override fun act(scope: ModifyScope, workspace: File) = seen(workspace, listOf(whetherPdfBoxKeeps(LEFT_NAME)))
    },

    /**
     * Met derrière elle, en tête de la voie, un travail de session qui manque de mémoire ([PriorityTask]), puis au bout
     * une tâche qui note si le processus est alors épuisé. Aucun fil de session n'attend ce travail : rien d'autre que
     * lui n'épuise le processus (D-062, B.5.2).
     */
    STARVES_A_SESSION_TASK {
        override fun act(scope: ModifyScope, workspace: File) {
            PriorityTask<Unit> { throw OutOfMemoryError("travail de session affamé") }.submit()
            EngineRuntime.toolThread.execute {
                seen(workspace, listOf(if (EngineRuntime.isExhausted) "épuisé" else "pas épuisé"))
            }
        }
    },

    /**
     * Écrit des milliers de champs aux noms longs : sur un document dont une signature verrouille tous les champs
     * (`limites/verrous-multiples.pdf`), la garde les refuse tous, et ce refus pèse plus que n'en porte un appel
     * `oneway`. La sonde ne tourne jamais.
     */
    HUGE {
        override val modification = Modification(
            setOf(ModificationKind.ROTATE, ModificationKind.FILL),
            fields = List(HUGE_FIELDS) { "%0${LONGEST_NAME}d".format(it) }.toSet(),
        )

        override fun act(scope: ModifyScope, workspace: File): Unit = error("une garde qui refuse ne fait pas tourner l'outil")
    },

    /** Annonce une révision plus grande que tout disque : `check` dit la place qui manque. La sonde ne tourne jamais. */
    HUGE_REVISION {
        override val addedBytes = MORE_THAN_ANY_DISK

        override fun act(scope: ModifyScope, workspace: File): Unit = error("une sortie qui ne tient pas ne fait pas tourner l'outil")
    },

    // Les plafonds (R-13, D-060, décision 3) : ceux de Pivoter, un seul resserré ([tightened]) ; la sonde ne tourne que
    // si le document passe.

    /** Une entrée de 1 Kio au plus : tout document du corpus la dépasse. */
    TOO_BIG {
        override val limits = tightened(inputBytes = KIB, encryptedInputBytes = KIB)

        override fun act(scope: ModifyScope, workspace: File): Unit = error("un document trop grand ne fait pas tourner l'outil")
    },

    /** Un chiffré de 16 Kio au plus, tout autre document comme Pivoter : 28 085 octets en clair passent, 29 781 chiffrés non. */
    TOO_BIG_IF_ENCRYPTED {
        override val limits = tightened(encryptedInputBytes = 16 * KIB)

        override fun act(scope: ModifyScope, workspace: File) = Unit
    },

    /** Un objet au plus : tout document en a davantage. */
    TOO_MANY_OBJECTS {
        override val limits = tightened(objects = 1)

        override fun act(scope: ModifyScope, workspace: File): Unit = error("un document trop grand ne fait pas tourner l'outil")
    },

    /** Une page au plus : les documents signés ou certifiés du corpus en ont deux. */
    TOO_MANY_PAGES {
        override val limits = tightened(pages = 1)

        override fun act(scope: ModifyScope, workspace: File): Unit = error("un document trop grand ne fait pas tourner l'outil")
    },

    /** Une révision d'un octet au plus, et qui en annonce plus que tout disque n'en tient : le plafond vient avant la place. */
    TOO_LARGE_A_REVISION {
        override val limits = tightened(revisionBytes = 1)
        override val addedBytes = MORE_THAN_ANY_DISK

        override fun act(scope: ModifyScope, workspace: File): Unit = error("une révision trop grande ne fait pas tourner l'outil")
    },

    /**
     * Une mémoire de travail d'un octet par octet du document, plus 1 Mio ([SMALL_WORKING]), et une page de 4 Kio par
     * flux (D-060, décision 4) : un document du corpus y tient, des milliers de petits flux aussi, une bombe de
     * décompression non. La sonde ne fait rien.
     */
    SMALL_WORKING_MEMORY {
        override val limits = tightened(working = SMALL_WORKING)

        override fun act(scope: ModifyScope, workspace: File) = Unit
    },

    /**
     * La même mémoire de travail, que la sonde dépasse pendant l'enregistrement ([outgrowSilently]) : un outil qui crée
     * plus que le plafond du document est refusé, même si l'erreur a été avalée, et rien ne sort.
     */
    CREATES_BEYOND_ITS_WORKING_MEMORY {
        override val limits = tightened(working = SMALL_WORKING)

        override fun act(scope: ModifyScope, workspace: File) = Unit

        override fun change(document: PDDocument) = outgrowSilently(document)
    },

    /**
     * La même mémoire de travail, que la sonde dépasse dès le plan, pendant que la tâche mesure sa révision
     * ([outgrowSilently]) : le plan relève le manque avalé, et refuse ; l'outil ne tourne pas.
     */
    REVISES_BEYOND_ITS_WORKING_MEMORY {
        override val limits = tightened(working = SMALL_WORKING)

        override fun act(scope: ModifyScope, workspace: File): Unit = error("un plan refusé ne fait pas tourner l'outil")

        override fun revise(document: PDDocument) = outgrowSilently(document)
    },

    /**
     * Lève l'erreur d'une écriture sur un disque plein, enveloppée comme PdfBox enveloppe parfois la sienne : la
     * vraie `ErrnoException` d'`IoBridge`, sur tout appareil, sans rien remplir.
     */
    DISK_FULL {
        override fun act(scope: ModifyScope, workspace: File): Unit =
            throw IOException("écriture", IOException(ErrnoException("write", OsConstants.ENOSPC)))
    },

    /**
     * Remplit le disque, dans `scratch/`, jusqu'à ce qu'il refuse le plus petit bloc : l'enregistrement qui suit
     * échoue pour de bon, et le ménage de `scratch/` à la fin de l'étape rend la place. Émulateurs seulement.
     */
    FILLS_DISK {
        override fun act(scope: ModifyScope, workspace: File) = fillDisk(File(workspace, "${Workspace.SCRATCH}/$FILLER"))
    },

    /**
     * Ajoute au document un flux de données aléatoires, que rien ne compresse, bien plus grand que la révision qu'elle
     * annonce : la sortie dépasse ce que la tâche a compté pour elle (R-20, D-059).
     */
    OUTGROWS_ITS_COUNT {
        override fun act(scope: ModifyScope, workspace: File) = Unit

        override fun change(document: PDDocument) {
            val stream = document.document.createCOSStream()
            stream.createRawOutputStream().use { it.write(Random.nextBytes(UNCOUNTED_BYTES)) }
            document.documentCatalog.cosObject.setItem(COSName.getPDFName("NonCompte"), stream)
        }
    },
    ;

    /** Ce que la garde juge de la demande : Pivoter, comme le vrai répartiteur le dit. */
    open val modification: Modification = Modification(setOf(ModificationKind.ROTATE))

    /**
     * Ce que la sonde annonce ajouter au plus au document (R-20) : ce qu'écrirait Pivoter sur un petit document. Elle
     * n'annonce aucun objet changé, et n'en change aucun, sauf celle qui le dit.
     */
    open val addedBytes: Long = REVISION_BYTES

    /** Les plafonds de l'outil : ceux de Pivoter, sauf pour celle qui le dit. */
    open val limits: ToolLimits = Limits.ROTATE

    abstract fun act(scope: ModifyScope, workspace: File)

    /** Ce que la sonde change au document, après [act] : rien, sauf pour celle qui le dit. */
    open fun change(document: PDDocument) = Unit

    /** Ce que la sonde fait du document quand la tâche lui demande sa révision : rien, sauf pour celle qui le dit. */
    open fun revise(document: PDDocument) = Unit

    /**
     * Un espace de travail neuf, créé sous le cache de [context] comme l'appli le crée (R-21), où la sonde lira ce
     * qu'elle doit faire.
     */
    fun workspaceIn(context: Context): WorkspaceRef {
        val workspace = WorkspaceRef("sonde-${UUID.randomUUID()}")
        val directory = workspace.directoryIn(context)
        check(directory.mkdirs()) { "espace de travail non créé" }
        File(directory, ProbeTools.BEHAVIOUR).writeText(name)
        return workspace
    }

    /** Pivoter, sur [workspace], que [workspaceIn] a préparé pour cette sonde. */
    fun request(workspace: WorkspaceRef, input: InputRef = InputRef(0), passwords: Passwords = Passwords()): RotatePages =
        RotatePages(input, workspace, Rotation.QUARTER, passwords)
}

/**
 * Le répartiteur de la sonde : Pivoter, copié, jugé et enregistré par la vraie tâche sur un document, la sonde à la
 * place de l'outil. Il lit la sonde dans l'espace de travail de la demande, sous [root], comme le vrai répartiteur y
 * lira les gros paramètres d'un outil ; un espace que l'appli n'a pas créé n'en a pas, et la sonde est alors [Probe.DONE]
 * (la tâche doit refuser l'espace, pas le répartiteur).
 *
 * Deux sondes à la fois dans ce processus, c'est deux voies « outil » : la sonde le refuse, et la tâche finit en
 * `Failed(Internal)`. Chaque fois qu'elle tourne, elle laisse [RAN] dans l'espace (un refus ne doit pas l'y trouver),
 * et [LEFTOVER] dans `scratch/`, comme un outil qui y laisserait un fichier : la fin de l'étape doit le retirer, quelle
 * qu'en soit l'issue.
 */
internal class ProbeTools(private val root: File) : ToolDispatcher {
    override fun route(request: ToolRequest<*>): DocumentWork = when (request) {
        is RotatePages -> {
            val workspace = File(root, request.workspace.name)
            val behaviour = File(workspace, BEHAVIOUR).takeIf(File::isFile)?.readText()?.let(Probe::valueOf)
            val probe = behaviour ?: Probe.DONE
            val tool = object : DocumentTool {
                override fun modify(document: PDDocument, scope: ModifyScope) = act(probe, document, scope, workspace)

                override fun revision(document: PDDocument, checkpoint: () -> Unit): Revision {
                    probe.revise(document)
                    return Revision(emptyList(), probe.addedBytes)
                }
            }
            DocumentWork(request, probe.modification, tool, probe.limits)
        }
    }

    private fun act(probe: Probe, document: PDDocument, scope: ModifyScope, workspace: File) {
        check(busy.compareAndSet(false, true)) { "deux outils à la fois" }
        try {
            File(workspace, RAN).createNewFile()
            File(workspace, "${Workspace.SCRATCH}/$LEFTOVER").writeBytes(ByteArray(LEFTOVER_BYTES))
            probe.act(scope, workspace)
            probe.change(document)
        } finally {
            busy.set(false)
        }
    }

    companion object {
        const val PAGES = 40

        /** Le fichier de l'espace de travail qui dit ce que fait la sonde. */
        const val BEHAVIOUR = "sonde"

        /** La marque que la sonde a tourné. */
        const val RAN = "sonde-a-tourne"

        /** Ce que la sonde a vu, une ligne par chose. */
        const val SEEN = "sonde-a-vu"

        /** Une voie pour tout le processus : partagée par les binders, comme la voie elle-même. */
        private val busy = AtomicBoolean(false)
    }
}

/** Ce que la sonde laisse dans `scratch/`. */
private const val LEFTOVER = "reste"

/** Le fichier dont [Probe.FILLS_DISK] remplit le disque, dans `scratch/`. */
internal const val FILLER = "remplissage"
private const val REVISION_BYTES = 64L * 1024

/** Ce que [Probe.OUTGROWS_ITS_COUNT] ajoute au document : soixante-quatre fois la révision qu'elle annonce. */
private const val UNCOUNTED_BYTES = 4 * 1024 * 1024
private const val LEFTOVER_BYTES = 4_096
private const val LONG_MILLIS = 60_000L

/** Moins que la grâce des tests, assez pour qu'une tâche se lance derrière. */
private const val LINGER_MILLIS = 700L
private const val HUGE_FIELDS = 8_000
private const val LONGEST_NAME = 128

private const val KIB = 1024L
private const val MIB = 1024 * KIB

/** La mémoire de travail de [Probe.SMALL_WORKING_MEMORY] : un octet par octet du document, plus 1 Mio. */
internal val SMALL_WORKING = WorkingLimit(perInputByte = 1, baseBytes = MIB)

/** Ce que crée [outgrowSilently] : plusieurs fois [SMALL_WORKING] d'un document du corpus. */
private const val BEYOND_SMALL_WORKING_BYTES = 4 * 1024 * 1024

/**
 * Crée dans [document] un flux de [BEYOND_SMALL_WORKING_BYTES] octets, au-delà de [SMALL_WORKING], et avale l'erreur du
 * tampon qui ne tient pas, comme PdfBox tolérant avale celle d'un flux d'objets : la tâche doit la relever.
 */
private fun outgrowSilently(document: PDDocument) {
    try {
        document.document.createCOSStream().createRawOutputStream().use { it.write(ByteArray(BEYOND_SMALL_WORKING_BYTES)) }
    } catch (expected: IOException) {
        // Avalée : c'est ce que la sonde éprouve.
    }
}

/** Les plafonds de Pivoter ([Limits.ROTATE]), sauf ceux que la sonde resserre. */
// LongParameterList : un paramètre par plafond de `ToolLimits`, chacun à sa valeur de production par défaut.
@Suppress("LongParameterList")
internal fun tightened(
    inputBytes: Long = Limits.ROTATE.inputBytes.ceiling,
    encryptedInputBytes: Long = Limits.ROTATE.encryptedInputBytes.ceiling,
    objects: Long = Limits.ROTATE.objects.ceiling,
    pages: Long = Limits.ROTATE.pages.ceiling,
    revisionBytes: Long = Limits.ROTATE.revisionBytes.ceiling,
    working: WorkingLimit = Limits.ROTATE.working,
) = ToolLimits(inputBytes, encryptedInputBytes, objects, pages, revisionBytes, working)

private fun seen(workspace: File, lines: List<String>) = File(workspace, ProbeTools.SEEN).writeText(lines.joinToString("\n"))

/**
 * Le nom que [Probe.LEAVES_A_NAME] et [ProbeEncryption.NAMING] laissent à PdfBox : aucun document du corpus ne
 * l'emploie.
 */
internal const val LEFT_NAME = "PdfTechNomLaisseParUneTache"

/** « gardé » si la table des noms de PdfBox (`COSName.nameMap`, statique et privée) garde [name], « oublié » sinon. */
internal fun whetherPdfBoxKeeps(name: String): String {
    val names = COSName::class.java.getDeclaredField("nameMap").apply { isAccessible = true }.get(null) as Map<*, *>
    return if (name in names.keys) "gardé" else "oublié"
}

/** Ce que désigne le lien [link] de `/proc/self/fd` ; nul s'il s'est fermé entre-temps. */
private fun linkTarget(link: File): String? = try {
    Os.readlink(link.path)
} catch (expected: ErrnoException) {
    null
}

/**
 * Dit que la sonde est dans l'outil : la moitié de son unité, une progression au-delà du début de la modification
 * ([isInTheTool]). Zéro se rapporterait à ce début, que l'étape a pu déjà envoyer (D-060, décision 8).
 */
private fun sayInTheTool(scope: ModifyScope) = scope.progress(1, 2)

/** Où commence la modification dans la progression d'un `run` (D-060, décision 8). */
private val MODIFYING = StepProgress.ofRun { _, _ -> }.startOf(Phase.MODIFY)

/**
 * Une progression entrée dans la modification : la tâche est dans l'outil, et le client peut l'y annuler. Celles d'avant
 * (copie, ouverture, mesures) n'y vont pas.
 */
internal fun JobEvent<*>.isInTheTool(): Boolean = this is JobEvent.Progress && done > MODIFYING

private fun pages(scope: ModifyScope, stepMillis: Long) {
    for (page in 0..ProbeTools.PAGES) {
        scope.checkpoint()
        scope.progress(page, ProbeTools.PAGES)
        Thread.sleep(stepMillis)
    }
}

/** Lit l'annulation jusqu'à ce qu'elle vienne (`JobCancelledException`), ou une minute. */
private fun waitForCancel(scope: ModifyScope) {
    val until = System.nanoTime() + LONG_MILLIS * 1_000_000
    while (System.nanoTime() < until) {
        scope.checkpoint()
        Thread.sleep(10)
    }
}

private fun exhaustMemory(): Nothing {
    val hoard = ArrayList<ByteArray>()
    while (true) hoard += ByteArray(16 * 1024 * 1024)
}

/**
 * Ce que lève l'encodage en ISO-8859-1 d'une chaîne de [ENCODED_CHARS] caractères, le tas rempli par blocs de
 * [HOARD_BLOCK_BYTES] jusqu'au manque, puis [FREED_BLOCKS] rendus : la chaîne ne peut pas s'encoder. Un encodage qui
 * tient rend une `IllegalStateException`, que le test voit. Le tas est rendu au retour.
 */
// TooGenericExceptionCaught : ce que lève l'encodage, quel qu'il soit, est ce que la sonde éprouve.
@Suppress("TooGenericExceptionCaught")
private fun encodedOnAnExhaustedHeap(): Throwable {
    val text = "a".repeat(ENCODED_CHARS)
    val hoard = ArrayList<ByteArray>()
    try {
        while (true) hoard += ByteArray(HOARD_BLOCK_BYTES)
    } catch (expected: OutOfMemoryError) {
        repeat(FREED_BLOCKS) { hoard.removeAt(hoard.lastIndex) }
    }
    val thrown = try {
        text.toByteArray(Charsets.ISO_8859_1)
        null
    } catch (thrown: Throwable) {
        thrown
    }
    // Le tas reste rempli jusqu'ici : `hoard`, lu après l'encodage, n'est pas rendu pendant.
    return thrown ?: IllegalStateException("l'encodage a tenu, ${hoard.size} blocs tenus")
}

/** La chaîne de [Probe.OOM_IN_GET_BYTES] : 16 Mio à encoder, bien plus que les blocs rendus. */
private const val ENCODED_CHARS = 16 * 1024 * 1024
private const val HOARD_BLOCK_BYTES = 1024 * 1024
private const val FREED_BLOCKS = 2

/** Une descente sans fond : l'addition qui suit l'appel interdit d'en faire une boucle. */
private fun descend(): Int = descend() + 1

/**
 * Le service de la sonde, dans le processus `:probe` : le vrai binder, un délai de grâce court ([graceMillis]). Un
 * binder par instance du `Service`, comme `PdfService` de Read Files Tech : Android en recrée une à chaque liaison qui
 * suit une déliaison. PdfBox n'y garde rien en mémoire : chaque document ouvert déborde dans le `scratch/` de sa
 * demande, ce que les tests regardent, sans un document de plus de 32 Mio.
 *
 * Ses sessions rendent par [raster], [ProbeRaster] ici, et s'analysent par [ProbeAnalysis] ; une ouverture y attend une
 * place au plus [PLACE_WAIT_MILLIS] : assez pour qu'une session fermée pendant un rendu lent la rende, assez peu pour
 * qu'un test voie vite un refus. Un tube y est copié jusqu'à [SESSION_INPUT_BYTES] : un document court du corpus passe,
 * un long est refusé.
 */
open class ProbeService(private val graceMillis: Long = GRACE_MILLIS) : Service() {
    /** L'ouvreur des documents des sessions. */
    internal open val raster: RasterOpener get() = ProbeRaster

    private val binder by lazy {
        binders.incrementAndGet()
        val root = WorkspaceRef.rootIn(this)
        val space = DiskSpace.of(this)
        EngineBinder(
            ProbeTools(root),
            Workspaces(root, space, mainMemoryBytes = 0),
            SessionRules(
                raster,
                Tools.ofThisProcess().sessionLimits.let { SessionLimits(INPUT_LIMITS, it.analysis, it.pageCharacters, it.overlay) },
                PLACE_WAIT_MILLIS,
                ProbeAnalysis,
                ProbeEncryption,
            ),
            graceMillis,
        )
    }

    /** Les ressources de PdfBox, que la vraie tâche emploie dans ce processus, comme le fera le service de `:pdf`. */
    override fun onCreate() {
        super.onCreate()
        PdfBoxSetup.init(applicationContext)
    }

    override fun onBind(intent: Intent): IBinder = binder

    internal companion object {
        const val GRACE_MILLIS = 1_000L
        const val PLACE_WAIT_MILLIS = 5_000L
        const val SESSION_INPUT_BYTES = 64L * 1024
        val binders = AtomicInteger()

        /** Les plafonds de l'entrée d'une session de la sonde : ceux de Pivoter, la taille resserrée. */
        private val INPUT_LIMITS = tightened(inputBytes = SESSION_INPUT_BYTES, encryptedInputBytes = SESSION_INPUT_BYTES)
    }
}

/**
 * La sonde dont `:probe` ne s'arrête jamais de lui-même, ni orphelin ni épuisé : seul le client l'arrête. Un test y voit
 * ce que fait le client, que le service cacherait au bout de son délai de grâce (D-061, E4, T1). Même processus que
 * [ProbeService] ; une heure de grâce, plus que tout test.
 */
class PatientProbeService : ProbeService(graceMillis = 3_600_000L)

/**
 * La sonde dont l'ouverture d'un document arrête `:probe` pendant que PdfRenderer l'ouvre ([FatalOpener]), comme un
 * PDF qui le ferait planter (D-062, B.3). Même processus que [ProbeService].
 */
class FatalOpeningProbeService : ProbeService() {
    override val raster: RasterOpener get() = FatalOpener
}

/**
 * La sonde dont l'ouverture d'un document dure [ProbeRaster.SLOW_MILLIS] de plus, sous sa marque ([SlowOpener]) : un
 * test y arrête `:probe` pendant que PdfRenderer ouvre (D-062, B.3). Même processus que [ProbeService].
 */
class SlowOpeningProbeService : ProbeService() {
    override val raster: RasterOpener get() = SlowOpener
}

/**
 * La sonde dont l'ouverture d'un document de plusieurs pages ne rend pas la main, sous sa marque ([StuckOpener]) : le
 * rendu d'une session d'une page y attend le verrou, jusqu'à son échéance (D-062, B.3). Même processus que
 * [ProbeService].
 */
class StuckOpeningProbeService : ProbeService() {
    override val raster: RasterOpener get() = StuckOpener
}

/**
 * La sonde patiente dont l'ouverture d'un document laisse `:probe` épuisé ([ExhaustedOpener]), comme si un autre travail l'avait
 * épuisé pendant ce temps (D-062, C.2). Même processus que [ProbeService].
 */
class ExhaustedOpeningProbeService : ProbeService(graceMillis = 3_600_000L) {
    override val raster: RasterOpener get() = ExhaustedOpener
}

/**
 * Un second client, dans le processus `:orphan`, sur l'espace ([WORKSPACE]) et le document ([INPUT]) que le test a
 * préparés : lié, il fait le plan de la tâche que nomme son intention ([PROBE]), l'exécute, et laisse une marque dès
 * qu'elle tourne ; sans tâche nommée, il ouvre une session et laisse la marque une fois ouverte (D-062, B8). Le test le
 * tue alors, et regarde ce que devient `:probe`.
 *
 * Une fois seulement : Android relance un service lié qu'on a tué, et un second orphelin occuperait la voie « outil »
 * ou une place de session de `:probe` pour les tests suivants (vu sur l'API 26). Relancé, il trouve la marque, et ne
 * fait rien.
 */
class OrphanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent): IBinder {
        if (startedMarker(this).exists()) return Binder()
        val workspace = WorkspaceRef(checkNotNull(intent.getStringExtra(WORKSPACE)))
        val document = File(checkNotNull(intent.getStringExtra(INPUT)))
        val process = EngineProcess(this, ComponentName(this, ProbeService::class.java))
        val inputs = InputOpener { _, _ ->
            InputOpening.Opened(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY))
        }
        val probe = intent.getStringExtra(PROBE)?.let(Probe::valueOf)
        scope.launch {
            if (probe == null) holdASession(process, workspace, inputs) else runATask(probe, process, workspace, inputs)
        }
        return Binder()
    }

    private suspend fun runATask(probe: Probe, process: EngineProcess, workspace: WorkspaceRef, inputs: InputOpener) {
        val jobs = EngineJobs(process, Dispatchers.IO, scope)
        val plan = jobs.check(probe.request(workspace), inputs) as Outcome.Done
        // La collecte ne se quitte pas (elle annulerait la tâche) : elle dure jusqu'à ce qu'on tue ce processus.
        jobs.run(plan.value.accept(emptySet()), inputs).collect { event ->
            if (event.isInTheTool()) startedMarker(this).createNewFile()
        }
    }

    /** La session ne se ferme pas : elle dure jusqu'à ce qu'on tue ce processus. */
    private suspend fun holdASession(process: EngineProcess, workspace: WorkspaceRef, inputs: InputOpener) {
        val opened = EngineSessions(this, process, Dispatchers.IO, scope).open(InputRef(0), null, workspace, analysis = false, inputs)
        if (opened is Outcome.Done) startedMarker(this).createNewFile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    internal companion object {
        const val PROBE = "probe"
        const val WORKSPACE = "workspace"
        const val INPUT = "input"

        fun startedMarker(context: Context) = File(context.cacheDir, "orphan-started")
    }
}
