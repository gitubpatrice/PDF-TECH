package com.pdftech.pdf_tech.ui.common

import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.engine.contract.AllowedChanges
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Notice
import com.pdftech.pdf_tech.engine.contract.Refusal

// Les codes du moteur et de la porte, dits à l'utilisateur (R-23). Chaque `when` est exhaustif et sans branche `else` : un
// code nouveau sans texte ne compile pas.

/** Ce qui a arrêté un essai, un texte par motif. */
fun ToolProblem.texts(): List<UiText> = when (this) {
    is ToolProblem.Refused -> reasons.map(Refusal::text).distinct()
    is ToolProblem.Failed -> listOf(failure.text())
}

@Suppress("CyclomaticComplexMethod") // Une ligne par motif : c'est la règle R-23, pas une logique.
fun Refusal.text(): UiText = when (this) {
    Refusal.Unreadable -> uiText(R.string.refusal_unreadable)
    Refusal.PasswordRequired -> uiText(R.string.refusal_password_required)
    Refusal.WrongPassword -> uiText(R.string.refusal_wrong_password)
    Refusal.CertificateEncryption -> uiText(R.string.refusal_certificate_encryption)
    Refusal.UnknownEncryption -> uiText(R.string.refusal_unknown_encryption)
    is Refusal.RightDenied -> uiText(R.string.refusal_right_denied, right.text())
    is Refusal.Certified -> uiText(R.string.refusal_certified, allowed.text())
    is Refusal.SignatureLocked -> uiText(R.string.refusal_signature_locked, allowed.text())
    is Refusal.LockedField -> uiText(R.string.refusal_locked_field, field)
    Refusal.RepairNeedsBothPasswords -> uiText(R.string.refusal_repair_needs_both_passwords)
    Refusal.RepairCannotKeepPasswords -> uiText(R.string.refusal_repair_cannot_keep_passwords)
    Refusal.NotTheOwnerPassword -> uiText(R.string.refusal_not_the_owner_password)
    Refusal.WrongUserPassword -> uiText(R.string.refusal_wrong_user_password)
    Refusal.PlanChanged -> uiText(R.string.refusal_plan_changed)
    is Refusal.NeedsConsent -> uiText(R.string.refusal_needs_consent)
    is Refusal.NotEnoughSpace -> uiText(R.string.refusal_not_enough_space, UiText.Size(missingBytes))
    is Refusal.TooLarge -> tooLarge(kind, ceiling)
    Refusal.TooManySessions -> uiText(R.string.refusal_too_many_sessions)
}

/** La valeur d'un plafond ne se dit que si elle parle à l'utilisateur : une taille de fichier, un nombre de pages. */
private fun tooLarge(kind: LimitKind, ceiling: Long): UiText = when (kind) {
    LimitKind.INPUT_BYTES -> uiText(R.string.too_large_file, UiText.Size(ceiling))
    LimitKind.ENCRYPTED_INPUT_BYTES -> uiText(R.string.too_large_encrypted_file, UiText.Size(ceiling))
    LimitKind.PAGES -> uiText(R.string.too_large_pages, ceiling)
    LimitKind.OBJECTS, LimitKind.WORKING_BYTES, LimitKind.REVISION_BYTES, LimitKind.REWRITTEN_BYTES ->
        uiText(R.string.too_large_complex)
}

private fun DocumentRight.text(): UiText = when (this) {
    DocumentRight.PRINT, DocumentRight.PRINT_HIGHRES -> uiText(R.string.right_print)
    DocumentRight.MODIFY_OTHER -> uiText(R.string.right_modify)
    DocumentRight.EXTRACT, DocumentRight.ACCESSIBILITY -> uiText(R.string.right_extract)
    DocumentRight.MODIFY_ANNOTATION -> uiText(R.string.right_annotate)
    DocumentRight.MODIFY_FORM -> uiText(R.string.right_fill)
    DocumentRight.MODIFY_ASSEMBLY -> uiText(R.string.right_assemble)
}

private fun AllowedChanges.text(): UiText = when (this) {
    AllowedChanges.NONE -> uiText(R.string.allowed_none)
    AllowedChanges.FORM_FILLING -> uiText(R.string.allowed_form_filling)
    AllowedChanges.FORM_FILLING_AND_ANNOTATIONS -> uiText(R.string.allowed_annotations)
}

fun Failure.text(): UiText = when (this) {
    Failure.EngineStopped -> uiText(R.string.failure_engine_stopped)
    Failure.OutOfMemory -> uiText(R.string.failure_out_of_memory)
    Failure.Internal -> uiText(R.string.failure_internal)
    Failure.StorageFull -> uiText(R.string.failure_storage_full)
    is Failure.InputUnavailable -> problem.text()
}

private fun InputProblem.text(): UiText = when (this) {
    InputProblem.NOT_FOUND -> uiText(R.string.input_not_found)
    InputProblem.ACCESS_LOST -> uiText(R.string.input_access_lost)
    InputProblem.OPEN_FAILED, InputProblem.READ_FAILED -> uiText(R.string.input_not_read)
}

fun Consequence.text(): UiText = when (this) {
    Consequence.SignatureLost -> uiText(R.string.consequence_signature_lost)
    Consequence.UsageRightsLost -> uiText(R.string.consequence_usage_rights_lost)
    Consequence.HistoryKept -> uiText(R.string.consequence_history_kept)
}

fun Notice.text(): UiText = when (this) {
    Notice.SignedRevisionKept -> uiText(R.string.notice_signed_revision_kept)
}

fun PublishProblem.text(): UiText = when (this) {
    PublishProblem.NoRoom -> uiText(R.string.failure_storage_full)
    PublishProblem.AccessLost -> uiText(R.string.publish_access_lost)
    PublishProblem.DestinationMissing -> uiText(R.string.publish_destination_missing)
    PublishProblem.NameRefused -> uiText(R.string.publish_name_refused)
    PublishProblem.AlreadyThere -> uiText(R.string.publish_already_there)
    PublishProblem.Other -> uiText(R.string.publish_other)
}
