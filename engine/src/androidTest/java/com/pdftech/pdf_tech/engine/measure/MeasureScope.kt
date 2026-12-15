package com.pdftech.pdf_tech.engine.measure

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.JobScope
import com.pdftech.pdf_tech.engine.write.Workspace
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Le [JobScope] d'une étape mesurée (D-061, E3, précisions de conception, point 3) : l'espace de travail de production,
 * une entrée lue dans un fichier, et ce qui se mesure sans toucher au code de production.
 * - [checkpoint] compte les points et lit l'annulation, sans lire l'horloge : en E2, une lecture à chaque point
 *   faussait la sonde. [Sampler] en tire l'écart le plus long entre deux points.
 * - [progress] ouvre un [Segment], horodaté : le script d'analyse en tire la phase de chaque valeur.
 * - L'annulation se lève quand la progression atteint [cancelAt], dès le début s'il vaut 0.
 */
internal class MeasureScope(
    override val workspace: Workspace,
    private val input: File,
    private val cancelAt: Int?,
    private val memory: MemoryProbe,
) : JobScope {
    private val start = System.nanoTime()
    private val segments = CopyOnWriteArrayList<Segment>()

    /** Les points passés : écrit par la tâche seule, lu par [Sampler]. */
    @Volatile
    var points = 0L
        private set

    /** Le segment en cours : écrit par la tâche seule, lu par [Sampler]. */
    @Volatile
    var current: Segment = open(0)
        private set

    @Volatile
    private var cancelled = false

    /** Quand l'annulation a été levée, en nanosecondes depuis le début de l'étape ; nul si elle ne l'a pas été. */
    private var cancelledAt: Long? = null

    init {
        if (cancelAt == 0) cancel()
    }

    override fun checkpoint() {
        points++
        if (cancelled) throw JobCancelledException()
    }

    override fun progress(done: Int, total: Int) {
        current = open(done)
        if (cancelAt != null && !cancelled && done >= cancelAt) cancel()
    }

    override fun openInput(input: InputRef): ParcelFileDescriptor {
        check(input.index == 0) { "une seule entrée" }
        return ParcelFileDescriptor.open(this.input, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** L'étape, finie à [end] (nanosecondes de `System.nanoTime`), en JSON : ses segments, son annulation. */
    fun toJson(end: Long): JSONObject = JSONObject().apply {
        put("nanos", end - start)
        put("points", points)
        cancelledAt?.let { put("cancelled_at_nanos", it) }
        val all = segments.toList()
        put(
            Fiche.SEGMENTS,
            JSONArray(
                all.mapIndexed { index, segment ->
                    segment.toJson(start, (all.getOrNull(index + 1)?.points ?: points) - segment.points)
                },
            ),
        )
    }

    private fun open(value: Int): Segment =
        Segment(value, System.nanoTime(), points, memory.heapBytes(), memory.scratchPages()).also { segments += it }

    private fun cancel() {
        cancelledAt = System.nanoTime() - start
        cancelled = true
    }
}

/**
 * Ce que la tâche a fait depuis qu'elle a dit [value] : ouvert par la tâche, puis tenu par [Sampler] seul, qui y
 * porte l'écart le plus long entre deux points et le plus haut de la mémoire.
 */
internal class Segment(
    val value: Int,
    private val startNanos: Long,
    /** Les points passés avant lui. */
    val points: Long,
    heapBytes: Long,
    scratchPages: Int,
) {
    @Volatile
    private var longestGap = 0L

    @Volatile
    private var heapMax = heapBytes

    @Volatile
    private var pagesMax = scratchPages

    /** Un écart de [nanos] sans point, fini dans ce segment ou à sa fin. */
    fun gap(nanos: Long) {
        if (nanos > longestGap) longestGap = nanos
    }

    fun sample(heapBytes: Long, scratchPages: Int) {
        if (heapBytes > heapMax) heapMax = heapBytes
        if (scratchPages > pagesMax) pagesMax = scratchPages
    }

    fun toJson(stageStart: Long, pointsIn: Long): JSONObject = JSONObject().apply {
        put("value", value)
        put("start_nanos", startNanos - stageStart)
        put("points", pointsIn)
        put("longest_gap_nanos", longestGap)
        put(Fiche.HEAP_MAX, heapMax)
        put("scratch_pages_max", pagesMax)
    }
}

/**
 * Le fil d'échantillonnage d'une étape (D-061, E3, précisions de conception, points 3 à 5) : chaque milliseconde, il
 * lit les points de [scope] ; un intervalle sans changement de points ni de segment est un écart, rapporté au segment
 * où il s'est écoulé, à 1 ms près. Toutes les [HEAP_TICKS] lectures, il note le tas et les pages de PdfBox.
 */
internal class Sampler(private val scope: MeasureScope, private val memory: MemoryProbe) : Thread("échantillons") {
    @Volatile
    private var running = true

    init {
        isDaemon = true
    }

    override fun run() {
        var points = scope.points
        var segment = scope.current
        var since = System.nanoTime()
        var ticks = 0
        while (running) {
            sleep(TICK_MILLIS)
            val now = System.nanoTime()
            val seenPoints = scope.points
            val seenSegment = scope.current
            if (seenPoints != points || seenSegment !== segment) {
                segment.gap(now - since)
                since = now
                points = seenPoints
                segment = seenSegment
            }
            if (++ticks % HEAP_TICKS == 0) seenSegment.sample(memory.heapBytes(), memory.scratchPages())
        }
        segment.gap(System.nanoTime() - since)
    }

    /** Arrête l'échantillonnage, et attend sa dernière lecture : la fiche peut alors s'écrire. */
    fun finish() {
        running = false
        join()
    }

    private companion object {
        const val TICK_MILLIS = 1L
        const val HEAP_TICKS = 10
    }
}
