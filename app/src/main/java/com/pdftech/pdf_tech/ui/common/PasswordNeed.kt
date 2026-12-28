package com.pdftech.pdf_tech.ui.common

import com.pdftech.pdf_tech.engine.contract.Refusal

/** Le mot de passe qui lève un refus (D-063, F4), du moins au plus exigeant : celui qui demande le plus l'emporte. */
enum class PasswordNeed { OPENING, OWNER, BOTH }

/**
 * Ce qu'il faut demander pour lever ce refus ; nul si ce n'en est pas un, ou si l'un de ses motifs tient quoi qu'on
 * tape : l'utilisateur chercherait en vain (docs/03-ARCHITECTURE.md §5). [answered] : ce à quoi la demande répondait
 * déjà ; un mot de passe qui n'ouvre rien se redemande tel qu'il l'a été, celui du propriétaire comme les deux.
 */
fun ToolProblem.passwordNeed(answered: PasswordNeed?): PasswordNeed? {
    val needs = (this as? ToolProblem.Refused)?.reasons?.map { it.passwordNeed(answered) } ?: return null
    return if (null in needs) null else needs.filterNotNull().maxOrNull()
}

private fun Refusal.passwordNeed(answered: PasswordNeed?): PasswordNeed? = when (this) {
    Refusal.PasswordRequired -> PasswordNeed.OPENING
    Refusal.WrongPassword -> answered ?: PasswordNeed.OPENING
    is Refusal.RightDenied -> PasswordNeed.OWNER
    Refusal.RepairNeedsBothPasswords, Refusal.NotTheOwnerPassword, Refusal.WrongUserPassword -> PasswordNeed.BOTH
    Refusal.Unreadable, Refusal.CertificateEncryption, Refusal.UnknownEncryption, Refusal.RepairCannotKeepPasswords,
    is Refusal.Certified, is Refusal.SignatureLocked, is Refusal.LockedField,
    Refusal.PlanChanged, is Refusal.NeedsConsent,
    is Refusal.NotEnoughSpace, is Refusal.TooLarge, Refusal.TooManySessions,
    -> null
}
