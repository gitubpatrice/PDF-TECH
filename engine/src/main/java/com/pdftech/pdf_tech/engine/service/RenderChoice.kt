package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.EncryptionProbe
import com.pdftech.pdf_tech.engine.document.HiddenRevision

/**
 * Ce que la session donne à PdfRenderer (D-062, B.5, point 1 ; B.5.3, point 2), choisi avant lui sur ce que disent la
 * sonde de chiffrement et la détection d'une révision cachée.
 */
internal sealed interface RenderChoice {
    /**
     * L'original, avec [password] pour PdfRenderer (par `LoadParams`, à partir de l'API 35). [hidesRevisions] : ce
     * PdfRenderer peut en montrer l'état d'avant de certaines pages (`Session.hidesRevisions`). [rescue] : la copie à
     * faire si PdfRenderer le refuse (la copie de secours) ; nulle, aucune. [judgesPassword] : PdfRenderer seul juge le
     * mot de passe, que la sonde n'a pas jugé et qu'il reçoit ; son refus d'un chiffré le dit alors faux ou requis.
     * Ailleurs, un mot de passe n'y changerait rien, et le refus se dit illisible (B.5.4.3).
     */
    data class Original(
        val password: Password?,
        val hidesRevisions: Boolean,
        val rescue: Rewrite?,
        val judgesPassword: Boolean = false,
    ) : RenderChoice

    /**
     * La copie réécrite par PdfBox ([copy] ; [RewrittenCopy]), qui montre la dernière révision de chaque page. Si elle ne
     * se fait pas, ou si PdfRenderer la refuse : [otherwise], l'original ; nul quand rien d'autre ne le montre, et la
     * session est alors refusée pour ce qui a empêché la copie.
     */
    data class Rewritten(val copy: Rewrite, val otherwise: Original?) : RenderChoice

    /** Refusé sans passer par PdfRenderer, pour [reason]. */
    data class Refused(val reason: Refusal) : RenderChoice

    /**
     * Une copie à faire, que PdfBox ouvre avec [password] : ce qui a ouvert le fichier à la sonde. Nul pour un chiffré
     * ouvert sans mot de passe, que PdfBox ouvre alors par le mot de passe vide, comme à la sonde.
     */
    data class Rewrite(val password: Password?)

    companion object {
        /**
         * Le choix pour un fichier dont la sonde dit [encryption] (nulle s'il ne nomme aucun chiffrement), demandé avec
         * [password], dont la détection dit [revision] (`NONE` hors des API 30 à 35), pour un PdfRenderer qui prend un
         * mot de passe ou non ([takesPassword]), et qu'un refus perd ou non pour le processus ([refusalSpoils]) :
         * - refusé par la sonde : refusé, sans PdfRenderer (B6 tenu à toutes les versions) ;
         * - illisible par PdfBox : l'original, comme avant B.5, avec le mot de passe donné si PdfRenderer en prend, qui
         *   en juge alors seul ; la copie ne se ferait pas davantage, et une révision cachée ou inconnue reste dite ;
         * - en clair : l'original sans mot de passe, le mot de passe donné ne servant qu'à l'analyse (B1) ; ou la copie,
         *   s'il cache une révision. Un fichier en clair que PdfRenderer refuse reste refusé ;
         * - ouvert par le mot de passe vide : de même, avec la copie de secours si PdfRenderer le refuse ; mais là où un
         *   refus le perdrait, la copie d'abord (la copie de précaution), et l'original si elle ne se fait pas ;
         * - ouvert par le mot de passe donné : de même avec lui et son secours, si PdfRenderer en prend ; sinon la copie
         *   seule le montre, et elle montre aussi toute révision.
         */
        fun of(
            encryption: EncryptionProbe?,
            password: Password?,
            revision: HiddenRevision,
            takesPassword: Boolean,
            refusalSpoils: Boolean,
        ): RenderChoice = when (encryption) {
            is EncryptionProbe.Refused -> Refused(encryption.reason)
            EncryptionProbe.Unread -> Original(
                password.takeIf { takesPassword },
                hidesRevisions = revision != HiddenRevision.NONE,
                rescue = null,
                judgesPassword = takesPassword,
            )
            null -> shown(null, revision, rescue = null)
            EncryptionProbe.OpensWithoutPassword ->
                if (refusalSpoils) {
                    Rewritten(Rewrite(null), otherwise = Original(null, revision != HiddenRevision.NONE, rescue = null))
                } else {
                    shown(null, revision, rescue = Rewrite(null))
                }
            EncryptionProbe.OpensWithPassword ->
                if (takesPassword) shown(password, revision, rescue = Rewrite(password)) else Rewritten(Rewrite(password), otherwise = null)
        }

        /**
         * L'original, avec [password] et [rescue], selon ce qu'il cache : une révision cachée se réécrit d'abord (avec le
         * même mot de passe, et pour repli l'original qui la cache, sans secours : la copie a déjà échoué) ; une inconnue
         * se dit.
         */
        private fun shown(password: Password?, revision: HiddenRevision, rescue: Rewrite?): RenderChoice = when (revision) {
            HiddenRevision.NONE -> Original(password, hidesRevisions = false, rescue)
            HiddenRevision.HIDDEN -> Rewritten(Rewrite(password), otherwise = Original(password, hidesRevisions = true, rescue = null))
            HiddenRevision.UNKNOWN -> Original(password, hidesRevisions = true, rescue)
        }
    }
}
