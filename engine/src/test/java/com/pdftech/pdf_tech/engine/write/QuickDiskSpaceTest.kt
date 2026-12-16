package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.write.QuickDiskSpace.Companion.MARGIN_BYTES
import org.junit.jupiter.api.Test
import java.io.File
import java.io.FileDescriptor

/**
 * La place qui ne demande à Android que si elle n'est pas sûrement là (D-061, E3.5). Au seuil, ce qui est voulu plus la
 * marge libre pour une appli, Android n'est jamais appelé ; un octet sous lui, il juge ; si le disque refuse
 * l'allocation, il juge aussi.
 */
class QuickDiskSpaceTest {
    private val android = RecordingAndroid()
    private val volume = FakeVolume()
    private val space = QuickDiskSpace(android, volume)
    private val directory = File("espace")
    private val file = FileDescriptor()

    @Test
    fun `with what is wanted and the margin free, Android is never asked`() {
        volume.usable = WANTED + MARGIN_BYTES

        assertThat(space.allocatableBytes(directory, WANTED)).isEqualTo(WANTED)
        space.free(directory, WANTED)
        space.reserve(file, WANTED)

        assertThat(android.asked).isEmpty()
        assertThat(volume.allocated).containsExactly(WANTED)
    }

    /** La place sûre est une borne basse : le libre moins la marge, pas ce qui est voulu. */
    @Test
    fun `the room surely there is what is free less the margin`() {
        volume.usable = WANTED + MARGIN_BYTES + EXTRA

        assertThat(space.allocatableBytes(directory, WANTED)).isEqualTo(WANTED + EXTRA)
        assertThat(android.asked).isEmpty()
    }

    @Test
    fun `a byte short, Android judges`() {
        volume.usable = WANTED + MARGIN_BYTES - 1

        assertThat(space.allocatableBytes(directory, WANTED)).isEqualTo(ANDROID_ALLOCATABLE)
        space.free(directory, WANTED)
        space.reserve(file, WANTED)

        assertThat(android.asked).containsExactly("allocatable $WANTED", "free $WANTED", "reserve $WANTED").inOrder()
        assertThat(volume.allocated).isEmpty()
    }

    @Test
    fun `an allocation the disk refuses is judged by Android`() {
        volume.usable = WANTED + MARGIN_BYTES
        volume.refuses = true

        space.reserve(file, WANTED)

        assertThat(android.asked).containsExactly("reserve $WANTED")
    }

    /** Android, qui note ce qu'on lui demande. */
    private class RecordingAndroid : DiskSpace {
        val asked = mutableListOf<String>()

        override fun allocatableBytes(directory: File, wanted: Long): Long {
            asked += "allocatable $wanted"
            return ANDROID_ALLOCATABLE
        }

        override fun free(directory: File, bytes: Long) {
            asked += "free $bytes"
        }

        override fun reserve(file: FileDescriptor, bytes: Long) {
            asked += "reserve $bytes"
        }
    }

    /** Un disque d'essai : [usable] octets libres partout, et des allocations qu'il note, ou qu'il refuse. */
    private class FakeVolume : Volume {
        var usable = 0L
        var refuses = false
        val allocated = mutableListOf<Long>()

        override fun usableBytes(directory: File): Long = usable

        override fun usableBytes(file: FileDescriptor): Long = usable

        override fun allocated(file: FileDescriptor, bytes: Long): Boolean = !refuses && allocated.add(bytes)
    }

    private companion object {
        const val WANTED = 300L * 1024 * 1024
        const val EXTRA = 12_345L
        const val ANDROID_ALLOCATABLE = 42L
    }
}
