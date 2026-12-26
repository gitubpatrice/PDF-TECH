package com.pdftech.pdf_tech.engine.text

import com.pdftech.pdf_tech.engine.document.ContentFilters
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.tom_roush.pdfbox.contentstream.operator.MissingOperandException
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.EmptyGraphicsStackException
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Les glyphes d'une page, tels que `PDFTextStripper` les prépare (accents fusionnés à leur lettre, doublons du faux gras
 * écartés), AVANT qu'il ne les coupe en mots : [WordBreaker] s'en charge (D-029). Un par page de [opened], sous un
 * [budget].
 *
 * Bytecode de PdfBox-Android 2.0.27.0 relu par `javap` (D-062, D.1) :
 * - [checkpoint] se lit à chaque glyphe, car un seul `TJ` peut en porter des milliers, et PdfBox cherche les doublons de
 *   chacun parmi ses voisins ; et à chaque opérateur, car des formulaires imbriqués peuvent se redessiner sans fin sans
 *   un glyphe ;
 * - chaque opérateur rend à sa fin la mémoire de travail qu'il a prise, et un manque de place arrête la page, même avalé
 *   sous un `Do` ([OpenedDocument.reading]) : mille formulaires-bombes se décoderaient sinon chacun jusqu'au plafond ;
 * - les tracés et les couleurs ne lui parviennent pas ([UnpaintedContent]) ;
 * - un contenu dont le décodage allouerait d'après un nombre du fichier ne se lit pas ([ContentFilters]) ;
 * - les articles ne séparent pas les glyphes : PdfBox chercherait chacun d'eux dans tous les rectangles de la page, tous
 *   deux au choix du fichier. PDFium ne les lit pas non plus.
 */
internal class GlyphCollector(
    private val opened: OpenedDocument,
    private val budget: ContentBudget,
    private val checkpoint: () -> Unit,
) : PDFTextStripper() {
    private val cache = opened.document.resourceCache
    private val operators = ExecutedOperators()

    /** Ce que PdfBox lit d'un contenu : sans ses tracés, et compté. */
    private val reading: (InputStream) -> InputStream = { budget.counting(UnpaintedContent(it, operators, checkpoint)) }

    /** Un flux se décode sans danger ; sinon, il ne se lit pas, et la page est incomplète. */
    private val isReadable: (COSStream) -> Boolean = { stream ->
        ContentFilters.areBounded(stream).also { if (!it) hasSkipped = true }
    }

    /** Une part du contenu ne s'est pas lue, un formulaire abîmé par exemple, et la lecture a continué. */
    var hasSkipped = false
        private set

    init {
        // La seule page lue est celle que reçoit [read] : le compteur de pages reste à zéro.
        startPage = 0
        setShouldSeparateByBeads(false)
    }

    /** Lit le contenu de [page]. Ce qu'elle lève laisse à [glyphs] ceux d'avant. */
    fun read(page: COSDictionary) = processPage(Page(page))

    /** Les glyphes lus jusqu'ici, dans l'ordre du contenu. */
    fun glyphs(): List<Glyph> {
        val crop = currentPage?.cropBox ?: return emptyList()
        return charactersByArticle.flatMap { article -> article.map { it.placedIn(crop) } }
    }

    /** Le texte que PdfBox composerait ne s'écrit pas. */
    override fun writePage() = Unit

    override fun processOperator(operator: Operator, operands: List<COSBase>) {
        checkpoint()
        operators.add()
        budget.operator(operator.name) { opened.reading { super.processOperator(operator, operands) } }
    }

    override fun processTextPosition(text: TextPosition) {
        checkpoint()
        budget.character(text.unicode.orEmpty().length)
        super.processTextPosition(text)
    }

    override fun saveGraphicsState() {
        budget.stateSaved()
        super.saveGraphicsState()
    }

    override fun restoreGraphicsState() {
        super.restoreGraphicsState()
        budget.stateRestored()
    }

    override fun showForm(form: PDFormXObject) = budget.form { super.showForm(Form(form)) }

    /** Un groupe de transparence place son texte comme un formulaire : seul son rendu diffère. */
    override fun showTransparencyGroup(form: PDTransparencyGroup) = showForm(form)

    /**
     * PdfBox avale ici l'erreur d'un formulaire et d'une ressource qui manque, et continue : du texte peut y manquer. Un
     * opérateur sans opérande et un `Q` de trop n'en perdent pas.
     */
    override fun operatorException(operator: Operator, operands: List<COSBase>, exception: IOException) {
        if (exception !is MissingOperandException && exception !is EmptyGraphicsStackException) hasSkipped = true
        super.operatorException(operator, operands, exception)
    }

    /**
     * La page [page], son contenu compté, ses ressources lues à travers le cache du document. Le seul constructeur public
     * de `PDPage` sur un dictionnaire n'en donne pas : chaque `Tf` relirait alors sa police entière. Le cache est à
     * références douces, qui cèdent avant un manque de mémoire.
     */
    private inner class Page(page: COSDictionary) : PDPage(page) {
        private val cached by lazy(LazyThreadSafetyMode.NONE) {
            super.getResources()?.let { PDResources(it.cosObject, cache) }
        }

        override fun getResources(): PDResources? = cached

        /** PdfBox décode tous les flux du contenu avant d'en rendre un : un seul non borné, et la page ne se lit pas. */
        override fun getContents(): InputStream? = if (streams().all(isReadable)) super.getContents()?.let(reading) else null

        private fun streams(): List<COSStream> = when (val contents = cosObject.getDictionaryObject(COSName.CONTENTS)) {
            is COSArray -> List(contents.size(), contents::getObject)
            else -> listOf(contents)
        }.filterIsInstance<COSStream>()
    }

    /** Le formulaire [form], son contenu compté comme celui de la page. */
    private inner class Form(form: PDFormXObject) : PDFormXObject(form.cosObject, cache) {
        override fun getContents(): InputStream =
            if (isReadable(cosObject)) reading(super.getContents()) else ByteArrayInputStream(ByteArray(0))
    }
}
