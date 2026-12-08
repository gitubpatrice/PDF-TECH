package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm

/**
 * Le formulaire du document tel qu'il est écrit, sans les corrections automatiques de PdfBox. Tout le code des
 * formulaires passe par ici, jamais par `documentCatalog.acroForm`. Repris du prototype (`forms/AcroFormAccess.kt`).
 *
 * `getAcroForm()` sans argument crée une correction neuve à chaque appel, donc la réapplique à chaque appel
 * (bytecode de PDDocumentCatalog, PdfBox-Android 2.0.27.0) : elle ajoute des polices à `/DR`, et tant que
 * `NeedAppearances` est levé elle redessine tous les champs, en abandonnant en silence au premier caractère que la
 * police d'un champ ne sait pas écrire (des apparences à moitié faites, le drapeau toujours levé). Lire ne doit rien
 * modifier.
 */
internal fun PDDocument.acroFormAsIs(): PDAcroForm? = documentCatalog.getAcroForm(null)
