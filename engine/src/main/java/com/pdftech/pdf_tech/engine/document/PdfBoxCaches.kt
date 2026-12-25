package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.font.encoding.GlyphList
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read

/**
 * Ce que PdfBox garde des documents dans ses tables statiques, d'une tâche à l'autre, tant que `:pdf` vit (D-060, F4),
 * et que rien n'en retire. Un document en remplirait le tas, et un manque de mémoire ne dirait plus ce qui manque au
 * document de la tâche. Bytecode de PdfBox-Android 2.0.27.0 relu en entier par `javap` :
 *
 * - **Les noms** (`COSName.nameMap`), que toute analyse remplit. Ils se vident même sous une session analysée, qui lit
 *   encore son document (D-062, C.3.2) : les constantes restent (`commonNameMap`, où `getPDFName` cherche d'abord), un
 *   nom recréé est égal à l'ancien, et aucune comparaison d'identité (`==`) n'y oppose deux noms non constants. Notre
 *   code n'en écrit pas non plus.
 * - **Ce que remplit la lecture d'un contenu** (D-062, D.2.1) : les CMap prédéfinies, 24 Mio au plus haut ; les noms de
 *   glyphe qu'une liste n'a pas ; les opérateurs. Les deux premières tables sont sûres entre fils, et leur appelant garde
 *   ce qu'il y a lu. La troisième demande deux soins ([forgetOperators]).
 *
 * Les autres collections statiques sont bornées par ce que porte la bibliothèque (polices standard, vocabulaires CFF).
 * Les champs privés se lisent par réflexion : une règle R8 en garde les noms (`consumer-rules.pro`), et
 * `tools/check-release-dex.py` les cherche dans chaque APK de release.
 */
internal object PdfBoxCaches {
    private const val FONTS = "com.tom_roush.pdfbox.pdmodel.font"

    /** Tenu en lecture par toute lecture de contenu, en écriture par le vidage des opérateurs. */
    private val contents = ReentrantReadWriteLock()

    /** Un contenu a été lu depuis le dernier vidage : sans lui, les tables qu'il remplit ne se chargent même pas. */
    @Volatile
    private var contentRead = false

    private val operators by lazy { table(Operator::class.java, "operators", owner = null) }
    private val predefinedCMaps by lazy { table(Class.forName("$FONTS.CMapManager"), "CMAP_CACHE", owner = null) }
    private val unlistedGlyphs by lazy {
        // `LegacyPDFStreamEngine`, la classe mère non publique de `PDFTextStripper`, a sa propre liste.
        val ofText = valueOf(checkNotNull(PDFTextStripper::class.java.superclass), "GLYPHLIST", owner = null)
        listOf(GlyphList.getAdobeGlyphList(), GlyphList.getZapfDingbats(), ofText)
            .map { list -> table(GlyphList::class.java, "uniNameToUnicodeCache", owner = list) }
    }

    /** [parse] lit un flux de contenu : aucun opérateur ne s'oublie pendant ce temps. */
    fun <T> parsing(parse: () -> T): T = contents.read {
        contentRead = true
        parse()
    }

    /**
     * Oublie ce que les documents ont laissé, entre deux tâches de la voie « outil », après chaque pas d'une tâche de
     * session, et quand la place analysée se rend.
     */
    fun clear() {
        clearNames()
        if (contentRead && forgetOperators()) {
            predefinedCMaps.clear()
            unlistedGlyphs.forEach { it.clear() }
        }
    }

    /** Oublie les seuls noms, ce qui se peut aussi au milieu d'une analyse. */
    fun clearNames() = COSName.clearResources()

    /** L'opérateur [name] est l'un des 73 de la norme, que PdfBox nomme (`OperatorName`). */
    fun isStandard(name: String): Boolean = name in STANDARD_OPERATORS

    /**
     * Oublie les opérateurs hors norme ; faux, sans attendre, si un contenu se lit sur un autre fil : ils s'oublieront à la
     * fin suivante. `Operator.getOperator` range un opérateur puis le relit : oublié entre les deux, il serait nul.
     *
     * Ceux de la norme restent : `AppearanceGeneratorHelper`, qui redessine un champ de formulaire, garde `BMC` et `EMC` et
     * les cherche par identité. Recréés, il ne les trouverait plus, et laisserait l'ancienne valeur sous la neuve.
     */
    private fun forgetOperators(): Boolean {
        val writing = contents.writeLock()
        if (!writing.tryLock()) return false
        try {
            operators.keys.retainAll(STANDARD_OPERATORS)
            // Baissé sous le verrou : une lecture qui commence ensuite le relève.
            contentRead = false
            return true
        } finally {
            writing.unlock()
        }
    }

    /** La table [field] de [type], de [owner] ou statique ; elle manque, c'est une autre version de PdfBox : elle lève. */
    private fun table(type: Class<*>, field: String, owner: Any?) = valueOf(type, field, owner) as MutableMap<*, *>

    private fun valueOf(type: Class<*>, field: String, owner: Any?): Any =
        checkNotNull(type.getDeclaredField(field).apply { isAccessible = true }.get(owner))

    /** Les valeurs de `OperatorName` ; un test les compare. */
    private val STANDARD_OPERATORS = (
        "sc scn rg g k cs SC SCN RG G K CS BDC BMC EMC DP MP Do cm Q q i gs J d j M w Tm ri re BI ID EI W* W s b* b h c y v " +
            "n B* f* B f F l m sh S BT ET Td TD T* Tc Tf Tz TL Tr Ts Tw Tj TJ ' \" d0 d1 BX EX"
        ).split(' ').toSet()
}
