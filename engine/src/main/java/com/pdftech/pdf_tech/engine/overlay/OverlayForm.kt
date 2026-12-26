package com.pdftech.pdf_tech.engine.overlay

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.ScratchFile
import java.io.InputStream

/**
 * L'apparence [source] telle que le calque la dessine (D-062, D.4, point 5) : son dictionnaire, recopié, sans son groupe de
 * transparence (`/Group`). PDFium compose l'apparence d'une annotation sur la page ; par `Do`, un groupe isolé se composerait
 * sur du vide, puis se poserait : un surlignage en « produit » couvrirait le texte. Un groupe qui n'est pas isolé, peint sans
 * effet, donne la même image que son contenu peint directement (ISO 32000-1, §11.4), et coûte à PDFium une image de plus par
 * annotation.
 *
 * Ses données restent celles de [source], qui n'est pas modifiée : `COSWriter` et la mesure de ce qu'il écrira les lisent par
 * [createRawInputStream]. [scratch] ne sert qu'à construire le flux, sans rien y ranger : sans lui, chacun s'en ferait un.
 */
internal class OverlayForm(private val source: COSStream, scratch: ScratchFile) : COSStream(scratch) {
    init {
        source.entrySet().forEach { (key, value) -> if (key != COSName.GROUP) setItem(key, value) }
    }

    override fun createRawInputStream(): InputStream = source.createRawInputStream()
}
