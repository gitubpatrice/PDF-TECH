package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Refusal

/** Un plafond (R-13) : au-delà de [ceiling], le document est refusé, `TooLarge(kind, ceiling)`. */
internal class Limit(val kind: LimitKind, val ceiling: Long) {
    init {
        require(ceiling > 0) { "un plafond nul : $kind" }
    }

    /** Le refus d'un document qui dépasse ce plafond. */
    val exceeded: Refusal.TooLarge get() = Refusal.TooLarge(kind, ceiling)

    /** [exceeded], si [value] dépasse le plafond ; nul sinon. */
    fun refusal(value: Long): Refusal.TooLarge? = exceeded.takeIf { value > ceiling }
}

/**
 * Le plafond de la mémoire de travail de PdfBox pour un document, relatif à sa taille (R-13, D-060, décision 4) :
 * [perInputByte] octets par octet du fichier, plus [baseBytes], plus une page de `ScratchFile` par flux que l'analyse
 * copie (`COSStream.createRawOutputStream` donne à chacun un tampon d'au moins une page, bytecode de PdfBox-Android
 * 2.0.27 relu par `javap`). Un formulaire fait de milliers de petites apparences tient ainsi ; une bombe de
 * décompression, un flux de quelques Ko qui se décode en gigaoctets, non.
 */
internal class WorkingLimit(val perInputByte: Long, val baseBytes: Long) {
    init {
        require(perInputByte > 0 && baseBytes > 0) { "un plafond de mémoire de travail nul" }
    }

    /**
     * Le plafond d'un document de [inputBytes] octets, dont la passe d'avant PdfBox a compté [filed] entrées de type 1
     * (nul : elle ne les a pas comptées). Ses flux sont au plus ces entrées, un flux n'entrant pas dans un flux
     * d'objets, et au plus un par [MIN_STREAM_BYTES] octets du fichier, à peu près le plus court qui s'écrive : une
     * table qui déclare des entrées sans les écrire n'achète rien.
     */
    fun of(inputBytes: Long, filed: Long?): Limit {
        val streams = minOf(filed ?: Long.MAX_VALUE, inputBytes / MIN_STREAM_BYTES)
        val relative = perInputByte timesSaturated inputBytes
        return Limit(LimitKind.WORKING_BYTES, relative plusSaturated baseBytes plusSaturated (streams timesSaturated PAGE_BYTES))
    }

    private companion object {
        const val MIN_STREAM_BYTES = 32L

        /** Une page de `ScratchFile`. */
        const val PAGE_BYTES = 4_096L
    }
}

/** Ce que la passe d'avant PdfBox dit d'un document (D-060, décisions 3 et 4, phase 2). */
internal sealed interface Admission {
    /** Refusé avant PdfBox : tous les motifs que la passe sait lire (R-11). */
    data class Refused(val reasons: List<Refusal.TooLarge>) : Admission

    /** Admis : PdfBox l'ouvre avec au plus [working] de mémoire de travail. */
    class Admitted(val working: Limit) : Admission
}

/**
 * La part du tas de `:pdf` où vit un travail, pour laquelle ses plafonds sont taillés (D-061, E3.5 ; D-062, C.3.6) : à
 * [referenceBytes], le document au plafond de chacun tient dans la moitié de cette part (D-057, point 10). [reserveBytes] est
 * ce qu'un document demande avant que son plafond ne compte : le terme fixe des droites mesurées, deux fois
 * ([ToolLimits.forHeap]).
 */
internal class HeapShare(val referenceBytes: Long, val reserveBytes: Long) {
    init {
        require(reserveBytes in 0 until referenceBytes) { "une réserve hors de sa part" }
    }
}

/**
 * Les plafonds d'un outil sur un document (R-13, D-060, décisions 3 et 4). La tâche les lit dans l'ordre de ses
 * phases :
 * 1. avant la copie, la taille de l'entrée ([inputBytes]), dont le refus vient seul ;
 * 2. sur la copie, avant PdfBox, ce que compte sa structure ([admission]), qui donne aussi le plafond de sa mémoire de
 *    travail ([working]) ;
 * 3. pendant l'ouverture et après elle, cette mémoire, dont le refus vient seul ;
 * 4. avec la garde, les pages ([withPages]), avec les refus de D-049 ; puis la révision ([revisionBytes]), seule.
 */
internal class ToolLimits(
    inputBytes: Long,
    encryptedInputBytes: Long,
    objects: Long,
    pages: Long,
    revisionBytes: Long,
    val working: WorkingLimit,
) {
    val inputBytes = Limit(LimitKind.INPUT_BYTES, inputBytes)
    val encryptedInputBytes = Limit(LimitKind.ENCRYPTED_INPUT_BYTES, encryptedInputBytes)
    val objects = Limit(LimitKind.OBJECTS, objects)
    val pages = Limit(LimitKind.PAGES, pages)
    val revisionBytes = Limit(LimitKind.REVISION_BYTES, revisionBytes)

    /**
     * Ce qu'écrirait au plus la copie réécrite d'une session (D-062, B.5.3, point 7) : trois fois le plafond d'entrée
     * de tout fichier, la borne pouvant valoir trois fois l'écrit (`SavePlan`). Dérivé de [inputBytes], [forHeap] et
     * [withoutStreams] le portent. Rien de cette copie ne tient dans le tas : la place libre la borne ensuite.
     */
    val rewrittenBytes = Limit(LimitKind.REWRITTEN_BYTES, inputBytes timesSaturated REWRITTEN_PER_INPUT_BYTE)

    /** Les plafonds que porte le tas, ceux qu'abaisse [forHeap] : tous, sauf la mémoire de travail. */
    val heapBound: List<Limit> get() = listOf(inputBytes, encryptedInputBytes, objects, pages, revisionBytes)

    init {
        require(encryptedInputBytes <= inputBytes) { "un chiffré plus grand que tout fichier" }
    }

    /**
     * Ce que la phase d'avant PdfBox dit de [source] : sa taille au-delà de son plafond, seule ; sinon ce que sa
     * structure fait refuser, tout à la fois (R-11) ; sinon le plafond de sa mémoire de travail, ses flux comptés par la
     * passe ([WorkingLimit.of]).
     * - Un chiffré trop grand. Le chiffrement se lit par la règle de [DocumentFacts] ([StructureCheck.namesEncryption]),
     *   et seulement si la taille en décide.
     * - Trop d'objets ([ObjectCount]).
     * - Des flux de références qui se décodent, ensemble, au-delà du plus grand plafond que ce document pourrait avoir,
     *   ses flux comptés au plafond d'objets. Un seul, PdfBox le décoderait entier dans sa mémoire de travail, et le
     *   dépasserait quelle que soit la place ; plusieurs, il les décoderait l'un après l'autre en ouvrant le document,
     *   aussi longtemps, quand une chaîne honnête décode une vingtaine d'octets par entrée (D-060, F3). C'est ce
     *   plafond-là que dit le refus.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun admission(source: ByteSource, checkpoint: () -> Unit): Admission {
        val size = source.length
        inputBytes.refusal(size)?.let { return Admission.Refused(listOf(it)) }
        val count = count(source, checkpoint)
        val encrypted = encryptedInputBytes.refusal(size)
            ?.takeIf { StructureCheck.namesEncryption(source, count.chain) }
        val decoded = largestWorking(size).exceeded.takeIf { count.decodesTooMuch }
        val refusals = listOfNotNull(encrypted, objects.refusal(count.objects), decoded)
        return if (refusals.isEmpty()) Admission.Admitted(working.of(size, count.filed)) else Admission.Refused(refusals)
    }

    /**
     * Ce que la passe d'avant PdfBox compte de [source] sous ces plafonds ([ObjectCount]) : jusqu'au plafond d'objets,
     * ses flux de références décodés au plus jusqu'au plus grand plafond de mémoire de travail qu'il pourrait avoir.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun count(source: ByteSource, checkpoint: () -> Unit): ObjectCount =
        ObjectCount.of(source, objects.ceiling, largestWorking(source.length).ceiling, checkpoint)

    /**
     * Ce que le PdfRenderer d'Android 11 à 15 cacherait de [source], de chaîne [chain] ([HiddenRevisions] ; D-062, B.5,
     * point 3), lu comme [count] le lit : au plus le plafond d'objets d'entrées, les flux décodés sous la même borne.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun hiddenRevision(source: ByteSource, chain: XrefChain, checkpoint: () -> Unit): HiddenRevision =
        HiddenRevisions.of(source, chain, objects.ceiling, DecodingBudget(largestWorking(source.length).ceiling), checkpoint)

    /**
     * Ces plafonds pour une lecture qui ne charge aucun flux, comme la sonde de chiffrement d'une session (D-062,
     * B.5.2) : sans celui des chiffrés, qui borne les flux chiffrés que PdfBox lit entiers dans le tas.
     */
    fun withoutStreams(): ToolLimits =
        ToolLimits(inputBytes.ceiling, inputBytes.ceiling, objects.ceiling, pages.ceiling, revisionBytes.ceiling, working)

    /**
     * Le plus grand plafond de mémoire de travail d'un document de [size] octets : admis, il a au plus le plafond
     * d'objets d'entrées de type 1.
     */
    private fun largestWorking(size: Long) = working.of(size, filed = objects.ceiling)

    /** [verdict], celui de la garde, avec le refus de [pageCount] pages au-delà de leur plafond, tout à la fois (R-11). */
    fun withPages(verdict: Verdict, pageCount: Int): Verdict {
        val tooMany = pages.refusal(pageCount.toLong()) ?: return verdict
        return Verdict.Refused((verdict as? Verdict.Refused)?.reasons.orEmpty() + tooMany)
    }

    /**
     * Ces plafonds, taillés pour la part [share] du tas, sur [heapBytes] octets de tas (D-061, E3.5).
     * - À la référence de [share] et au-dessus, les mêmes : une politique, la même sur tout téléphone, et non une sûreté.
     * - En dessous, chaque plafond que porte le tas (tous, sauf la mémoire de travail, que borne le disque) est
     *   multiplié par (tas − R) / (référence − R), arrondi vers le bas, jamais sous 1. Le besoin d'un document croît en
     *   ligne droite avec son plafond, depuis un terme fixe ; R, [HeapShare.reserveBytes], est choisi pour que chaque
     *   besoin abaissé tienne dans la moitié du tas abaissé.
     */
    fun forHeap(heapBytes: Long, share: HeapShare): ToolLimits {
        if (heapBytes >= share.referenceBytes) return this
        val left = (heapBytes - share.reserveBytes).coerceAtLeast(0)
        val whole = share.referenceBytes - share.reserveBytes

        // ⌊plafond × left / whole⌋ sans dépasser un Long : left < whole.
        fun Limit.scaled() = (ceiling / whole * left + ceiling % whole * left / whole).coerceAtLeast(1)
        return ToolLimits(
            inputBytes.scaled(),
            encryptedInputBytes.scaled(),
            objects.scaled(),
            pages.scaled(),
            revisionBytes.scaled(),
            working,
        )
    }

    private companion object {
        /** La copie réécrite, au plus, par octet du plafond d'entrée ([rewrittenBytes]). */
        const val REWRITTEN_PER_INPUT_BYTE = 3L
    }
}

/**
 * Les plafonds de production, un bloc par outil et celui des sessions ([VIEW]), sur la référence de leur part du tas : les
 * seules valeurs écrites, les tests en construisent de petits (D-060, décision 3). Chacun tient la marge de deux sur la
 * moitié de sa part (D-057, point 10), mesurée au lest sur le S9 et l'API 34 (D-061, E3.3 et E3.5 ; D-062, C.3) ;
 * [ToolLimits.forHeap] les abaisse sur un tas plus petit. Chaque besoin cité est celui du document au plafond, le pire de ses
 * formes ; `LimitsTest` éprouve contre eux la règle de [ToolLimits.forHeap].
 */
internal object Limits {
    private const val MIB = 1024L * 1024

    /**
     * Le tas d'un outil (D-061, E3.5) : ce qu'une session laisse ([VIEW_HEAP]) d'un tas de 192 Mio, la limite de croissance des
     * téléphones dans la configuration d'Android (`dalvik.vm.heapgrowthlimit`, celle de l'émulateur API 34) ; le S9 en a 256.
     * Sa réserve, deux fois le plus grand terme fixe des droites mesurées, 12 Mio au chiffré. L'entrée et les pages ont un besoin
     * presque tout fixe, qui ne monte pas au-delà de celui de leur plafond.
     */
    val TOOL_HEAP = HeapShare(referenceBytes = 160 * MIB, reserveBytes = 24 * MIB)

    /**
     * Le tas d'une session analysée (D-062, C.3.6), un sixième de celui de `:pdf` ([VIEW_HEAP_DIVISOR]), les outils gardant le
     * reste : 32 Mio à la référence, réserve de deux fois 8. Sous 96 Mio de tas, plus rien ne s'analyse, et la visionneuse
     * rend seulement.
     */
    val VIEW_HEAP = HeapShare(referenceBytes = 32 * MIB, reserveBytes = 16 * MIB)

    /** La plus petite part de la règle de C1 : la plus grande n'ouvrait pas un document réel de plus. */
    const val VIEW_HEAP_DIVISOR = 6

    val ROTATE = ToolLimits(
        // Besoin de 16 Mio, presque tout fixe : PdfBox lit les flux à la demande, et sa mémoire principale se remplit.
        inputBytes = 200 * MIB,
        // 12 Mio + 2 octets par octet, besoin de 76 Mio : PdfBox lit chaque flux chiffré entier dans le tas, deux fois.
        encryptedInputBytes = 32 * MIB,
        // 8 Mio + 0,54 Kio par objet, besoin de 78 Mio : le pire, des flux d'objets enregistrés par ajout.
        objects = 130_000,
        // Besoin de 12 Mio.
        pages = 10_000,
        // 4 Mio + 3,3 octets par octet, besoin de 78 Mio : `COSWriter` écrit la révision en mémoire, puis la recopie.
        revisionBytes = 22 * MIB,
        // Quatre fois la plus grande mémoire de travail mesurée par octet, nette du terme par flux (1,0, aux chiffrés) ;
        // jamais moins que la mémoire principale de PdfBox (`PdfMemory.MAIN_MEMORY_BYTES`), qu'un petit document garde.
        working = WorkingLimit(perInputByte = 4, baseBytes = 32 * MIB),
    )

    /** L'analyse d'une session, sous 2 Mio de mémoire principale ([PdfMemory.SESSION_MAIN_MEMORY_BYTES]) ; au-delà, rendue seulement. */
    val VIEW = ToolLimits(
        // Besoin de 12 Mio, presque tout fixe : celui de Pivoter, pour ne pas refuser un scan. Sous 144 Mio de tas, il tient
        // dans la part d'une session, sans la marge de deux.
        inputBytes = ROTATE.inputBytes.ceiling,
        // 8 Mio + 2 octets par octet, besoin de 16 Mio.
        encryptedInputBytes = 4 * MIB,
        // 8 Mio + 0,44 Kio par objet, besoin de 15,8 Mio.
        objects = 18_000,
        // Besoin de 12 Mio, comme l'entrée.
        pages = ROTATE.pages.ceiling,
        // Une session n'écrit pas de révision.
        revisionBytes = ROTATE.revisionBytes.ceiling,
        working = ROTATE.working,
    )
}
