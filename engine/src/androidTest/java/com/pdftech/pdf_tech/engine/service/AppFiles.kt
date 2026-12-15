package com.pdftech.pdf_tech.engine.service

import android.content.Context
import com.pdftech.pdf_tech.engine.document.Corpus
import java.io.File

/**
 * Une photographie des dossiers de l'appli que R-17 regarde (docs/03-ARCHITECTURE.md §6 ; D-061, E1) : `filesDir`,
 * `noBackupFilesDir`, `cacheDir` et le stockage externe. Chaque fichier y vaut par sa taille et sa date, chaque
 * dossier par sa présence (sa date change dès qu'on y crée quoi que ce soit, ce que la photographie de ses fichiers
 * voit déjà).
 */
internal class AppFiles private constructor(private val entries: Map<String, String>) {
    /** Ce qui diffère de [before] : créé, supprimé ou changé, chemin par chemin, trié. */
    fun changedSince(before: AppFiles): List<String> =
        (entries.keys + before.entries.keys).filter { entries[it] != before.entries[it] }.sorted()

    companion object {
        private const val DIRECTORY = "dossier"

        /**
         * Le dossier de `cacheDir` où ART écrit lui-même l'image de l'appli tirée du code qui a tourné, quand l'APK
         * n'est pas debuggable : vu sur l'API 34 avec l'APK de mesure (`cache/oat_primary/x86_64/base.art`, D-061,
         * E3.3). Ni le moteur ni PdfBox n'y écrivent.
         */
        private const val ART_APP_IMAGE = "oat_primary"

        /**
         * Les dossiers de [context] hors de ceux du test (le corpus copié, le corpus réel, le corpus de mesure, les
         * exports), hors de [workspace], l'espace de travail d'une tâche, que le test juge à part, et hors de
         * [ART_APP_IMAGE].
         */
        fun beside(context: Context, workspace: File): AppFiles = of(
            context,
            listOf(
                Corpus.copies,
                Corpus.realFolder,
                Corpus.measureFolder,
                ProofExport.root(context),
                workspace,
                File(context.cacheDir, ART_APP_IMAGE),
            ),
        )

        /** Les dossiers de [context], sans [excluded] ni ce qu'ils contiennent. */
        private fun of(context: Context, excluded: Collection<File>): AppFiles {
            val roots = listOfNotNull(
                context.filesDir,
                context.noBackupFilesDir,
                context.cacheDir,
                context.getExternalFilesDir(null),
            )
            val skipped = excluded.map { it.canonicalFile }.toSet()
            val entries = roots.flatMap { root ->
                root.walkTopDown().onEnter { it.canonicalFile !in skipped }.filter { it.canonicalFile !in skipped }
                    .map { it.path to if (it.isDirectory) DIRECTORY else "${it.length()} ${it.lastModified()}" }
                    .toList()
            }
            return AppFiles(entries.toMap())
        }

        /** Le contenu de [directory], chemins relatifs, dossiers compris, trié ; vide s'il n'existe pas. */
        fun inside(directory: File): List<String> =
            directory.walkTopDown().drop(1).map { it.relativeTo(directory).invariantSeparatorsPath }.sorted().toList()
    }
}
