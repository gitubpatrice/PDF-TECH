package com.pdftech.pdf_tech.engine.document

/** Ce que dit la détection d'une révision cachée ([HiddenRevisions]). */
internal enum class HiddenRevision {
    /** Le PdfRenderer d'Android 11 à 15 montre ce fichier tel qu'il est. */
    NONE,

    /** Il en montrerait l'état d'avant d'une page : la copie réécrite le montre (D-062, B.5). */
    HIDDEN,

    /** La détection ne conclut pas : chaîne cassée, plafond franchi, flux qui ne se décode pas sous la borne. */
    UNKNOWN,
}

/**
 * Ce que le PdfRenderer d'Android 11 à 15 ne montre pas d'une révision (D-061, E4 ; D-062, B.5, point 3) : son PDFium
 * garde la déclaration d'un objet compressé (une entrée de type 2) même quand une section plus récente le redéfinit.
 * Mesuré sur les API 30, 31, 33, 34 et 35 ([AFFECTED_APIS]), pas sur les 26, 29 et 36.
 *
 * Un **candidat** : un objet déclaré compressé qu'une section lue avant cette déclaration (plus récente, ou la table de
 * sa propre section hybride) déclare en usage, ailleurs que dans le même flux d'objets, dans une chaîne qui a une table
 * classique et un flux de références (sous une chaîne de flux seuls, une révision se voit partout). Une entrée libre ne
 * compte pas.
 *
 * Il ne compte que s'il change l'image ([ImageKeys]) : PdfRenderer ne montre aucune annotation (D-028). Ses deux
 * définitions se lisent sans PdfBox ([ObjectDefinitions]) : la plus récente, et celle du flux d'objets.
 */
internal object HiddenRevisions {
    /** Les niveaux d'API dont le PdfRenderer a le défaut : de l'API 30 (Android 11) à l'API 35 (Android 15). */
    val AFFECTED_APIS = API_30..API_35

    /**
     * Ce que montre le PdfRenderer d'Android 11 à 15 de [source], de chaîne [chain] : ses entrées lues au plus jusqu'à
     * [ceiling], ses flux décodés sous [budget], [checkpoint] toutes les [CHECKPOINT_ENTRIES] entrées. Une chaîne
     * cassée ne se juge pas : les sections perdues pourraient être des flux de références.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun of(source: ByteSource, chain: XrefChain, ceiling: Long, budget: DecodingBudget, checkpoint: () -> Unit): HiddenRevision =
        when {
            !chain.sound -> HiddenRevision.UNKNOWN
            chain.sections.none { it.isStream } || chain.sections.all { it.isStream } -> HiddenRevision.NONE
            else -> judged(source, chain, ChainReading(ceiling, checkpoint), budget)
        }

    /** Les entrées de [chain] lues par [reading], puis chaque candidat jugé ; le `/Info` du trailer ne compte pas. */
    private fun judged(source: ByteSource, chain: XrefChain, reading: ChainReading, budget: DecodingBudget): HiddenRevision {
        if (!chain.sections.all { reading.read(source, it, budget) }) return HiddenRevision.UNKNOWN
        val info = infoNumber(source, chain)
        val verdicts = reading.candidates.filter { it.number != info }.map { candidate ->
            val newest = definition(source, reading.declarations, reading.declarations.placeOf(candidate.number), candidate.number, budget)
            val older = definition(source, reading.declarations, Declarations.stored(candidate.stream), candidate.number, budget)
            verdict(older, newest)
        }
        return when {
            HiddenRevision.HIDDEN in verdicts -> HiddenRevision.HIDDEN
            HiddenRevision.UNKNOWN in verdicts -> HiddenRevision.UNKNOWN
            else -> HiddenRevision.NONE
        }
    }

    /** Ce que change à l'image la redéfinition [newest] de [older] ; une définition qui ne se lit pas compte. */
    private fun verdict(older: Definition, newest: Definition): HiddenRevision = when {
        newest == Definition.TooCostly || older == Definition.TooCostly -> HiddenRevision.UNKNOWN
        newest is Definition.Dictionary && older is Definition.Dictionary ->
            if (ImageKeys.changed(older.entries, newest.entries)) HiddenRevision.HIDDEN else HiddenRevision.NONE
        else -> HiddenRevision.HIDDEN
    }

    /**
     * Le numéro du `/Info` du trailer d'une table classique, la plus récente qui en nomme un ; nul sinon. Le trailer
     * d'un flux de références ne se relit pas ici : un `/Info` qu'il serait seul à nommer compte, du côté prudent.
     */
    private fun infoNumber(source: ByteSource, chain: XrefChain): Long? = chain.sections.asSequence()
        .filter { !it.isStream }
        .mapNotNull { table -> table.entries?.let { trailerOf(source, it) }?.get(INFO) }
        .firstOrNull()
        ?.takeIf { it.size == REFERENCE_TOKENS && it.last() == "R" }
        ?.first()?.toLongOrNull()

    /** Le trailer de la table dont les entrées commencent en [entries], ses valeurs en jetons. */
    private fun trailerOf(source: ByteSource, entries: Long): Map<String, List<String>>? {
        val scanner = PdfScanner(source, entries)
        if (!scanner.skipTableEntries() || !scanner.consume("trailer")) return null
        scanner.skipBlanks()
        return scanner.dictionaryTokens()
    }

    /** La définition de [number] déclarée en [place] : écrite à sa position, ou membre d'un flux d'objets. */
    private fun definition(
        source: ByteSource,
        declarations: Declarations,
        place: Long?,
        number: Long,
        budget: DecodingBudget,
    ): Definition =
        when {
            place == null -> Definition.Unreadable
            place >= 0 -> ObjectDefinitions.filed(source, place)
            else -> when (val stream = declarations.placeOf(Declarations.streamOf(place))) {
                null -> Definition.Unreadable
                else -> if (stream >= 0) ObjectDefinitions.stored(source, stream, number, budget) else Definition.Unreadable
            }
        }

    private const val API_30 = 30
    private const val API_35 = 35
    private const val INFO = "Info"
    private const val REFERENCE_TOKENS = 3
}

/** Un objet [number] déclaré compressé dans le flux d'objets [stream] après une déclaration plus récente. */
private class Candidate(val number: Long, val stream: Long)

/**
 * La lecture des entrées d'une chaîne, section après section, dans l'ordre où un lecteur les fait passer : la première
 * déclaration en usage de chaque numéro ([declarations]), et les candidats. Elle s'arrête au-delà de [ceiling] entrées.
 */
private class ChainReading(private val ceiling: Long, private val checkpoint: () -> Unit) : XrefEntries {
    val declarations = Declarations()
    val candidates = ArrayList<Candidate>()
    private val section = SectionDeclarations()
    private var read = 0L

    override val wantsMore: Boolean get() = read <= ceiling

    override fun filed(number: Long, offset: Long) {
        counted()
        section.add(number, offset)
    }

    override fun stored(number: Long, stream: Long) {
        counted()
        val place = Declarations.stored(stream)
        val newest = declarations.placeOf(number)
        // Redéclaré dans le même flux d'objets : PdfRenderer y lit le membre que lit PdfBox, rien ne se cache.
        if (newest != null && newest != place) candidates += Candidate(number, stream)
        section.add(number, place)
    }

    override fun free(number: Long) = counted()

    private fun counted() {
        if (++read % CHECKPOINT_ENTRIES == 0L) checkpoint()
    }

    /** Lit [xref] ; faux si la lecture ne la suit pas, se décode au-delà de [budget], ou franchit le plafond. */
    fun read(source: ByteSource, xref: XrefSection, budget: DecodingBudget): Boolean {
        val entries = xref.entries ?: return false
        val followed = if (xref.isStream) {
            XrefStreamEntries.read(source, xref.dictionary, entries, this, budget) == XrefReading.READ
        } else {
            PdfScanner(source, entries).tableEntries(this)
        }
        declarations.addOlder(section)
        section.clear()
        return followed && wantsMore
    }
}

/**
 * La première déclaration en usage de chaque numéro, dans l'ordre de la chaîne : sa position (type 1), ou son flux
 * d'objets, codé négatif ([stored]). Triée par numéro, 16 octets par numéro.
 */
private class Declarations {
    private var numbers = LongArray(0)
    private var places = LongArray(0)

    fun placeOf(number: Long): Long? = numbers.binarySearch(number).takeIf { it >= 0 }?.let { places[it] }

    /** Ajoute celles d'une section plus ancienne : un numéro déjà déclaré garde sa déclaration. */
    fun addOlder(section: SectionDeclarations) {
        val (olderNumbers, olderPlaces) = section.firstOfEach()
        val mergedNumbers = LongArray(numbers.size + olderNumbers.size)
        val mergedPlaces = LongArray(mergedNumbers.size)
        var mine = 0
        var theirs = 0
        var size = 0
        while (mine < numbers.size || theirs < olderNumbers.size) {
            val takeMine = theirs == olderNumbers.size || mine < numbers.size && numbers[mine] <= olderNumbers[theirs]
            if (takeMine) {
                if (theirs < olderNumbers.size && olderNumbers[theirs] == numbers[mine]) theirs++
                mergedNumbers[size] = numbers[mine]
                mergedPlaces[size++] = places[mine++]
            } else {
                mergedNumbers[size] = olderNumbers[theirs]
                mergedPlaces[size++] = olderPlaces[theirs++]
            }
        }
        numbers = mergedNumbers.copyOf(size)
        places = mergedPlaces.copyOf(size)
    }

    companion object {
        /** La place d'un membre du flux d'objets [stream] : négative, pour la distinguer d'une position. */
        fun stored(stream: Long): Long = -(stream + 1)

        /** Le flux d'objets d'une place négative ([stored]). */
        fun streamOf(place: Long): Long = -place - 1
    }
}

/** Les déclarations en usage d'une section, dans l'ordre de ses entrées. */
private class SectionDeclarations {
    private var numbers = LongArray(INITIAL_CAPACITY)
    private var places = LongArray(INITIAL_CAPACITY)
    private var size = 0

    fun add(number: Long, place: Long) {
        if (size == numbers.size) {
            numbers = numbers.copyOf(size * 2)
            places = places.copyOf(size * 2)
        }
        numbers[size] = number
        places[size++] = place
    }

    fun clear() {
        size = 0
    }

    /** Ses numéros triés, chacun une fois, avec la place de sa première entrée dans la section. */
    fun firstOfEach(): Pair<LongArray, LongArray> {
        // Un tri stable : à numéro égal, l'entrée la première dans la section reste devant.
        val order = (0 until size).sortedBy { numbers[it] }
        val sortedNumbers = LongArray(size)
        val sortedPlaces = LongArray(size)
        var distinct = 0
        for (index in order) {
            if (distinct > 0 && sortedNumbers[distinct - 1] == numbers[index]) continue
            sortedNumbers[distinct] = numbers[index]
            sortedPlaces[distinct++] = places[index]
        }
        return sortedNumbers.copyOf(distinct) to sortedPlaces.copyOf(distinct)
    }

    private companion object {
        const val INITIAL_CAPACITY = 64
    }
}

/**
 * Ce qui change l'image d'une redéfinition (D-062, B.5, point 3). Une annotation, un champ, une signature ne la
 * changent pas : PdfRenderer ne les dessine pas (D-028). Une page, un nœud de pages ou le catalogue la changent si une
 * clé hors de leur liste fermée de clés neutres diffère ; tout autre objet la change. `/Type` n'est neutre nulle part :
 * une page qui change de type change l'image. Les deux listes se lisent dans les tests, qui éprouvent chacune de leurs
 * clés sur l'appareil (B.5.4.2).
 */
internal object ImageKeys {
    fun changed(older: Map<String, List<String>>, newest: Map<String, List<String>>): Boolean {
        if (drawsNothing(newest)) return false
        val neutral = NEUTRAL[newest[TYPE]?.singleOrNull()]
        return neutral == null || (older.keys + newest.keys).any { it !in neutral && older[it] != newest[it] }
    }

    /** Une annotation, un champ ou une signature. */
    private fun drawsNothing(definition: Map<String, List<String>>): Boolean {
        val type = definition[TYPE]?.singleOrNull()
        val annotation = type == "/Annot" || SUBTYPE in definition && RECT in definition
        val signature = type == "/Sig" || BYTE_RANGE in definition
        return annotation || signature || FIELD_TYPE in definition
    }

    private const val TYPE = "Type"
    private const val SUBTYPE = "Subtype"
    private const val RECT = "Rect"
    private const val FIELD_TYPE = "FT"
    private const val BYTE_RANGE = "ByteRange"

    /** Les clés neutres d'une page ou d'un nœud de pages. */
    val PAGE_NEUTRAL = setOf(
        "Annots", "StructParents", "Tabs", "Metadata", "PieceInfo", "LastModified", "AA", "B", "Thumb", "Trans", "Dur",
        "ID", "PZ", "SeparationInfo", "VP", "TrimBox", "BleedBox", "ArtBox", "BoxColorInfo", "AF",
    )

    /** Les clés neutres du catalogue. */
    val CATALOG_NEUTRAL = setOf(
        "AcroForm", "Perms", "Names", "Dests", "Outlines", "Threads", "OpenAction", "AA", "URI", "Metadata",
        "StructTreeRoot", "MarkInfo", "Lang", "SpiderInfo", "OutputIntents", "PieceInfo", "Legal", "Requirements",
        "Collection", "ViewerPreferences", "PageLayout", "PageMode", "PageLabels", "DSS", "Extensions", "Version", "AF",
    )

    /** Les clés neutres d'un objet selon son `/Type` ; un autre type n'en a aucune. */
    private val NEUTRAL = mapOf("/Page" to PAGE_NEUTRAL, "/Pages" to PAGE_NEUTRAL, "/Catalog" to CATALOG_NEUTRAL)
}

/** Les entrées lues entre deux points d'annulation : quelques millisecondes, comme `ObjectCount`. */
private const val CHECKPOINT_ENTRIES = 4096L
