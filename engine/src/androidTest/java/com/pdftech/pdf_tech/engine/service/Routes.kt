package com.pdftech.pdf_tech.engine.service

import android.os.Build
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.FileFacts
import com.pdftech.pdf_tech.engine.document.HiddenRevision
import com.pdftech.pdf_tech.engine.pages.HiddenRevisions

/** La voie d'une ouverture de session (D-062, B.5.4.3) : ce que PdfRenderer reçoit, dans l'ordre ([steps]), puis sa fin. */
internal data class Route(val steps: List<Step>, val end: RouteEnd)

/** Ce que PdfRenderer reçoit : la copie réécrite ou l'original ([copy]), et s'il l'ouvre ([opened]). */
internal data class Step(val copy: Boolean, val opened: Boolean)

/** La fin d'une ouverture. */
internal sealed interface RouteEnd {
    /** Ouverte ; [hidesRevisions] : la session dit que ce PdfRenderer peut montrer l'état d'avant de certaines pages. */
    data class Shown(val hidesRevisions: Boolean) : RouteEnd

    /** Refusée pour l'un de [reasons] : PDFium ne dit d'un refus que « chiffré » ou « illisible ». */
    data class Refused(val reasons: Set<Refusal>) : RouteEnd

    /** Finie autrement ([end] : une panne, une annulation), ce qu'aucune voie n'attend. */
    data class Other(val end: String) : RouteEnd
}

/** Les sortes de voies, que le corpus doit couvrir selon l'appareil ([Device.kinds]). */
internal enum class RouteKind {
    /** L'original, que PdfRenderer ouvre. */
    ORIGINAL,

    /** L'original avec le mot de passe de la demande, à partir de l'API 35. */
    ORIGINAL_WITH_PASSWORD,

    /** L'original, dont la session dit qu'il peut cacher une révision : une détection inconnue, sous les API 30 à 35. */
    UNKNOWN_REVISION,

    /** L'original, que PdfRenderer refuse : la session aussi. */
    ORIGINAL_REFUSED,

    /** L'original refusé, puis la copie de secours, à partir de l'API 28. */
    RESCUE,

    /** La copie de précaution d'un chiffré, sous les API 26 et 27, sans jamais l'original. */
    PRECAUTION,

    /** La copie seule, qui montre un chiffré à mot de passe avant l'API 35. */
    COPY_FOR_PASSWORD,

    /** La copie d'un fichier qui cache une révision, sous les API 30 à 35. */
    HIDDEN_REVISION,

    /** Refusée par la sonde de chiffrement, sans PdfRenderer. */
    PROBE_REFUSAL,
}

/** Une voie attendue ([route]), et sa sorte ([kind]). */
internal data class ExpectedRoute(val kind: RouteKind, val route: Route) {
    /** [seen] est cette voie : les mêmes pas, et la même fin, ou un refus pour l'un des motifs attendus. */
    fun admits(seen: Route): Boolean = seen.steps == route.steps && when (val end = route.end) {
        is RouteEnd.Refused -> seen.end is RouteEnd.Refused && end.reasons.containsAll(seen.end.reasons)
        else -> seen.end == end
    }

    /**
     * La voie se joue sur [device] : sous Android 8, un original que PdfRenderer refuse le perdrait pour tout le
     * processus du test (B6).
     */
    fun playsOn(device: Device): Boolean = !device.refusalSpoils || route.steps.all { it.copy || it.opened }
}

/** Ce que fait l'appareil d'une ouverture : sa version, lue par le test, pas par le moteur. */
internal class Device(sdk: Int = Build.VERSION.SDK_INT) {
    /** Sous Android 8, un refus de PdfRenderer le perd pour le processus (B6) : un chiffré passe par la copie de précaution. */
    val refusalSpoils = sdk < Build.VERSION_CODES.P

    /** À partir d'Android 15, PdfRenderer prend un mot de passe (`LoadParams`). */
    val takesPassword = sdk >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    /** Le PdfRenderer d'Android 11 à 15 ne montre pas certaines révisions (`pages.HiddenRevisions`). */
    val hidesRevisions = HiddenRevisions.onThisDevice

    /** Les sortes de voies qu'un corpus complet couvre sur cet appareil. */
    val kinds: Set<RouteKind> = buildSet {
        addAll(listOf(RouteKind.ORIGINAL, RouteKind.PROBE_REFUSAL))
        if (refusalSpoils) add(RouteKind.PRECAUTION) else addAll(listOf(RouteKind.RESCUE, RouteKind.ORIGINAL_REFUSED))
        add(if (takesPassword) RouteKind.ORIGINAL_WITH_PASSWORD else RouteKind.COPY_FOR_PASSWORD)
        if (hidesRevisions) addAll(listOf(RouteKind.HIDDEN_REVISION, RouteKind.UNKNOWN_REVISION))
    }
}

/**
 * La voie attendue d'une ouverture (D-062, B.5.4.3, point 3) : tirée de la prose de D-062 (B.5, points 1, 5 et 7 ;
 * B.5.3, point 2), écrite sans le code du moteur, qu'elle juge (`RenderChoice`, `RenderSource`). Ses faits : le
 * chiffrement du fichier (FACTS.json, qpdf), ce que PdfBox et PDFium en ouvrent (l'oracle de Pivoter), l'appareil, et
 * ce que dit la règle des révisions cachées, prémisse éprouvée par B.5.4.2. La copie se fait toujours : aucun fichier
 * du corpus n'atteint ses plafonds.
 */
internal object Routes {
    /**
     * La voie de [case], ouvert sur [device], d'un fichier aux faits [facts], dont la règle dit [rule] (lue seulement là
     * où PdfRenderer a le défaut).
     */
    fun expected(case: OracleCase, facts: FileFacts, device: Device, rule: () -> HiddenRevision): ExpectedRoute {
        val revision = if (device.hidesRevisions) rule() else HiddenRevision.NONE
        val refusal = case.openingRefusal
        return when {
            // Sans chiffrement nommé, aucune sonde : PdfRenderer seul, que PdfBox lise le fichier ou non.
            !facts.namesEncryption -> shown(case.pdfiumOpensInput, revision, rescue = false)
            // Un chiffré que PdfBox ne lit pas : la sonde ne conclut rien, PdfRenderer en juge.
            refusal == Refusal.Unreadable -> unread(case, revision, device)
            refusal != null -> refusedByTheProbe(refusal)
            facts.emptyUserPassword ->
                if (device.refusalSpoils) copy(RouteKind.PRECAUTION) else shown(case.pdfiumOpensInput, revision, rescue = true)
            // PdfBox l'ouvre par un propriétaire vide : la sonde ne compte le mot de passe vide que pour l'utilisateur.
            case.password == null -> refusedByTheProbe(Refusal.PasswordRequired)
            device.takesPassword -> shown(case.pdfiumOpensWithPassword, revision, rescue = true, withPassword = true)
            else -> copy(RouteKind.COPY_FOR_PASSWORD)
        }
    }

    /**
     * L'original, avec le mot de passe s'il en prend un, qui en juge alors seul ; sans secours : la copie ne se ferait
     * pas davantage. Refusé, il se dit par son mot de passe (faux s'il l'a reçu, requis sinon) là seulement où
     * PdfRenderer en prend un ; ailleurs, aucun mot de passe n'y changerait rien, et il est illisible sur l'appareil.
     */
    private fun unread(case: OracleCase, revision: HiddenRevision, device: Device): ExpectedRoute {
        val given = case.password != null && device.takesPassword
        val opens = if (given) case.pdfiumOpensWithPassword else case.pdfiumOpensInput
        val refusals = when {
            given -> setOf(Refusal.Unreadable, Refusal.WrongPassword)
            device.takesPassword -> setOf(Refusal.Unreadable, Refusal.PasswordRequired)
            else -> setOf(Refusal.Unreadable)
        }
        return original(opens, hides = revision != HiddenRevision.NONE, rescue = false, refusals, withPassword = given)
    }

    /** Ce qui se montre selon ce que cache le fichier : une révision cachée, par la copie ; une inconnue se dit. */
    private fun shown(opens: Boolean, revision: HiddenRevision, rescue: Boolean, withPassword: Boolean = false) =
        when (revision) {
            HiddenRevision.HIDDEN -> copy(RouteKind.HIDDEN_REVISION)
            else -> original(opens, revision == HiddenRevision.UNKNOWN, rescue, setOf(Refusal.Unreadable), withPassword)
        }

    /** L'original : ouvert ; refusé puis la copie de secours si [rescue] ; sinon refusé pour l'un de [refusals]. */
    private fun original(opens: Boolean, hides: Boolean, rescue: Boolean, refusals: Set<Refusal>, withPassword: Boolean) =
        when {
            opens -> ExpectedRoute(
                when {
                    hides -> RouteKind.UNKNOWN_REVISION
                    withPassword -> RouteKind.ORIGINAL_WITH_PASSWORD
                    else -> RouteKind.ORIGINAL
                },
                Route(listOf(ORIGINAL_OPENED), RouteEnd.Shown(hides)),
            )
            rescue -> ExpectedRoute(RouteKind.RESCUE, Route(listOf(ORIGINAL_REFUSED, COPY_OPENED), SHOWN))
            else -> ExpectedRoute(RouteKind.ORIGINAL_REFUSED, Route(listOf(ORIGINAL_REFUSED), RouteEnd.Refused(refusals)))
        }

    private fun copy(kind: RouteKind) = ExpectedRoute(kind, Route(listOf(COPY_OPENED), SHOWN))

    private fun refusedByTheProbe(refusal: Refusal) =
        ExpectedRoute(RouteKind.PROBE_REFUSAL, Route(emptyList(), RouteEnd.Refused(setOf(refusal))))

    private val ORIGINAL_OPENED = Step(copy = false, opened = true)
    private val ORIGINAL_REFUSED = Step(copy = false, opened = false)
    private val COPY_OPENED = Step(copy = true, opened = true)

    /** Montrée, sans rien de caché : la copie montre la dernière révision de chaque page. */
    private val SHOWN = RouteEnd.Shown(hidesRevisions = false)
}

/** Le fichier nomme un chiffrement : sain, il en a un ; abîmé, il est tiré d'un chiffré. */
private val FileFacts.namesEncryption: Boolean get() = encryption != null || encrypted

/** Son mot de passe utilisateur est vide : il s'ouvre sans mot de passe. */
private val FileFacts.emptyUserPassword: Boolean get() = (encryption?.user ?: user) == ""
