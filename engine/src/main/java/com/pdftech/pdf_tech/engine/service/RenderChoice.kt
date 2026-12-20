package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.EncryptionProbe
import com.pdftech.pdf_tech.engine.document.HiddenRevision

/**
 * Ce que la session donne à PdfRenderer (D-062, B.5, point 1), choisi avant lui sur ce que disent la sonde de
 * chiffrement et la détection d'une révision cachée.
 */
internal sealed interface RenderChoice {
    /**
     * L'original, avec [password] pour PdfRenderer (par `LoadParams`, à partir de l'API 35). [hidesRevisions] : ce
     * PdfRenderer peut en montrer l'état d'avant de certaines pages (`Session.hidesRevisions`).
     */
    data class Original(val password: Password?, val hidesRevisions: Boolean) : RenderChoice

    /**
     * La copie réécrite par PdfBox (point 5), qui montre la dernière révision de chaque page. Si elle ne se fait pas :
     * [otherwise], l'original qui en cache une ; nul quand rien d'autre ne le montre (un chiffré qui exige un mot de
     * passe, avant l'API 35), et la session est alors refusée pour ce qui a empêché la copie.
     */
    data class Rewritten(val otherwise: Original?) : RenderChoice

    /** Refusé sans passer par PdfRenderer, pour [reason]. */
    data class Refused(val reason: Refusal) : RenderChoice

    companion object {
        /**
         * Le choix pour un fichier dont la sonde dit [encryption] (nulle s'il ne nomme aucun chiffrement), demandé avec
         * [password], dont la détection dit [revision] (`NONE` hors des API 30 à 35), pour un PdfRenderer qui prend un
         * mot de passe ou non ([takesPassword]) :
         * - refusé par la sonde : refusé, sans PdfRenderer (B6 tenu à toutes les versions) ;
         * - illisible par PdfBox : l'original, comme avant B.5, avec le mot de passe donné si PdfRenderer en prend ; la
         *   copie ne se ferait pas davantage, et une révision cachée ou inconnue reste dite ;
         * - en clair, ou ouvert par le mot de passe vide : l'original sans mot de passe, le mot de passe donné ne
         *   servant qu'à l'analyse (B1) ; ou la copie, s'il cache une révision ;
         * - ouvert par le mot de passe donné : de même avec lui, si PdfRenderer en prend ; sinon la copie seule le
         *   montre, et elle montre aussi toute révision.
         */
        fun of(encryption: EncryptionProbe?, password: Password?, revision: HiddenRevision, takesPassword: Boolean): RenderChoice =
            when (encryption) {
                is EncryptionProbe.Refused -> Refused(encryption.reason)
                EncryptionProbe.Unread -> Original(password.takeIf { takesPassword }, revision != HiddenRevision.NONE)
                null, EncryptionProbe.OpensWithoutPassword -> shown(null, revision)
                EncryptionProbe.OpensWithPassword ->
                    if (takesPassword) shown(password, revision) else Rewritten(otherwise = null)
            }

        /** L'original, avec [password], selon ce qu'il cache : une révision cachée se réécrit, une inconnue se dit. */
        private fun shown(password: Password?, revision: HiddenRevision): RenderChoice = when (revision) {
            HiddenRevision.NONE -> Original(password, hidesRevisions = false)
            HiddenRevision.HIDDEN -> Rewritten(otherwise = Original(password, hidesRevisions = true))
            HiddenRevision.UNKNOWN -> Original(password, hidesRevisions = true)
        }
    }
}
