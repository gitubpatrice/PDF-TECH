package com.pdftech.pdf_tech.engine.text

import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import java.io.FilterInputStream
import java.io.InputStream

/**
 * Ce que la lecture du contenu d'une page peut tenir dans le tas, au choix du fichier (D-062, D.1) : ses caractères,
 * [maxCharacters] au plus ; les opérandes que PdfBox empile sans borne jusqu'à l'opérateur qui les prend ; les états
 * graphiques que chaque `q` empile ; les noms et les opérateurs qu'il garde dans ses tables statiques ([PdfBoxCaches]).
 * Un dépassement lève [ContentTooLargeException] : la lecture s'arrête là.
 *
 * Bytecode de PdfBox-Android 2.0.27.0 relu par `javap` : `processStreamOperators` range chaque opérande dans une liste,
 * et n'appelle `processOperator` qu'à l'opérateur suivant ; un tableau est analysé entier. Quelques Kio compressés en
 * feraient des millions sans un seul point d'arrêt. Les octets lus depuis le dernier opérateur les bornent.
 */
internal class ContentBudget(private val maxCharacters: Int) {
    private var characters = 0
    private var savedStates = 0
    private val strays = HashSet<String>()
    private var strayBytes = 0
    private var bytesSinceNames = 0

    /** Les octets lus depuis le dernier opérateur, et ceux des opérandes que tiennent encore les `Do` en cours. */
    private var pending = 0
    private var held = 0

    /** Un glyphe de plus, de [length] caractères : une `/ToUnicode` peut en donner des centaines à un seul code. */
    fun character(length: Int) {
        // Un glyphe sans texte tient sa place comme un autre.
        characters += maxOf(length, 1)
        if (characters > maxCharacters) throw ContentTooLargeException()
    }

    fun stateSaved() {
        if (++savedStates > MAX_SAVED_STATES) throw ContentTooLargeException()
    }

    fun stateRestored() {
        savedStates--
    }

    /**
     * [execute] l'opérateur [name] : PdfBox tient ses opérandes tant qu'il dure, ceux d'un `Do` pendant tout le
     * formulaire. Hors norme, il reste dans la table de PdfBox jusqu'à la fin de la page.
     */
    inline fun operator(name: String, execute: () -> Unit) {
        if (!PdfBoxCaches.isStandard(name)) stray(name)
        val outer = held
        held += pending
        pending = 0
        try {
            execute()
        } finally {
            held = outer
            pending = 0
        }
    }

    /** [draw] un formulaire : les états qu'il empile et ne dépile pas se perdent avec lui. */
    inline fun form(draw: () -> Unit) {
        val outer = savedStates
        try {
            draw()
        } finally {
            savedStates = outer
        }
    }

    /** [content], dont chaque octet lu compte jusqu'à l'opérateur suivant. */
    fun counting(content: InputStream): InputStream = object : FilterInputStream(content) {
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            super.read(bytes, offset, length).also { if (it > 0) count(it) }
    }

    private fun count(bytes: Int) {
        pending += bytes
        if (held + pending > MAX_OPERAND_BYTES) throw ContentTooLargeException()
        bytesSinceNames += bytes
        if (bytesSinceNames >= NAMES_EVERY_BYTES) {
            bytesSinceNames = 0
            PdfBoxCaches.clearNames()
        }
    }

    /** Un opérateur hors norme : répété, il ne prend qu'une place dans la table. */
    private fun stray(name: String) {
        if (!strays.add(name)) return
        strayBytes += STRAY_BYTES + name.length
        if (strayBytes > MAX_STRAY_BYTES) throw ContentTooLargeException()
    }

    companion object {
        /**
         * Entre deux opérateurs. Un `TJ` ordinaire tient en quelques Kio, une image en ligne aussi (4 Kio conseillés par
         * la norme) ; au pire, un tableau vide tous les deux octets, une dizaine de Mio dans le tas.
         */
        const val MAX_OPERAND_BYTES = 256 * 1024

        /** Bien plus que les 28 `q` imbriqués de la norme : des générateurs en oublient un `Q` par objet dessiné. */
        const val MAX_SAVED_STATES = 4096

        /** Ce qu'un opérateur hors norme prend dans la table, en plus de son nom : son objet, sa case, sa chaîne. */
        const val STRAY_BYTES = 100

        /** Dix mille opérateurs hors norme distincts : la trace d'un contenu abîmé, jamais d'un contenu sain. */
        const val MAX_STRAY_BYTES = 1024 * 1024

        /** Au pire, un nom neuf tous les quatre octets lus : quelques Mio entre deux vidages. */
        const val NAMES_EVERY_BYTES = 256 * 1024
    }
}

/** Le contenu d'une page dépasse son budget. Pas une `IOException`, que PdfBox avale dans un formulaire (`Do`). */
internal class ContentTooLargeException : RuntimeException("contenu de page au-delà de son budget")
