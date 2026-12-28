package com.pdftech.pdf_tech.di

import android.content.Context
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.data.outputs.ChosenDocuments
import com.pdftech.pdf_tech.data.outputs.DocumentClaims
import com.pdftech.pdf_tech.data.outputs.InterruptedReplacements
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import javax.inject.Singleton

/** La porte de publication, sur les vraies destinations et les vrais espaces de travail. */
@Module
@InstallIn(SingletonComponent::class)
object OutputsModule {
    @Provides
    @Singleton
    fun outputPublisher(
        @ApplicationContext context: Context,
        gate: StartupGate,
        @IoDispatcher io: CoroutineDispatcher,
        claims: DocumentClaims,
        replacements: InterruptedReplacements,
    ): OutputPublisher =
        OutputPublisher(
            gate = gate,
            io = io,
            targetOf = PublishTargets(context, claims, replacements::ask)::open,
            reread = ChosenDocuments(context)::fingerprintOf,
            fileOf = { workspace, output -> workspace.outputIn(context, output) },
        )
}
