#!/usr/bin/env python3
"""Banc de sabotage des gardes du moteur (docs/03-ARCHITECTURE.md §13, R-26 : chaque garde vue échouer).

Chaque garde d'une suite est retirée à son tour, dans une copie du commit courant (`git archive HEAD`) : le test qui
la couvre doit alors échouer. Sans sabotage, chacun de ces tests doit passer (témoins). Un sabotage « NON VU » veut
dire qu'un test vert ne prouve pas ce qu'il dit. Un test est instrumenté (joué sur l'émulateur) ou JVM (les tests
unitaires de `:engine`), selon sa classe (TESTS).

Suites :
  - `frontiere` : la frontière avec `:pdf` (§3 ; client, service, `FrontierTest`) ;
  - `document` : l'ouverture unique et les faits (R-14, R-15, R-16 ; paquet `document`, `DocumentOpenerTest`) ;
  - `garde` : la garde des outils qui modifient un document (D-049, D-056 ; `Guard`, `GuardOracleTest`, `GuardTest`) ;
  - `ecriture` : les écrivains recopiés du prototype et les sorties de l'espace (D-057 ; `ChangeTracker`, `FullWriter`,
    `IncrementalWriter`, `Workspace`, `PendingOutput`).

Une garde contre une course que l'émulateur ne montre pas (le système y traite une mort avant que le client la
voie) porte où elle a été vue échouer : le banc la nomme sans la jouer, son témoin passe ici comme les autres, et
sa preuve est au journal des relectures (§17).

À relancer quand le code d'une suite ou ses tests changent, avant la PR. Il compile une fois par sabotage : une
demi-heure environ pour la frontière.

Usage
-----
    python3 tools/sabotage.py <suite> <numéro de l'émulateur> [<texte>]

L'émulateur est nommé exprès, jamais déduit (`emulator-5554`…) : l'APK de test s'y installe, et ses tests y tuent
des processus. Un téléphone est refusé : le banc ne touche pas aux données d'un appareil réel. `ANDROID_HOME` doit
pointer sur le SDK. Avec `<texte>`, seuls les sabotages dont le nom le contient sont joués, et les témoins de leurs
tests : pour rejouer un sabotage après une correction, sans refaire la suite.

Un test instrumenté échoue quand l'un de ses cas finit en échec (`INSTRUMENTATION_STATUS_CODE: -2`), même si le
résumé manque : une pile très profonde (un `StackOverflowError`) peut dépasser ce que l'instrumentation rapporte, et
le « FAILURES!!! » final se perd.

Code de sortie 0 quand chaque sabotage est vu et chaque témoin vert, 1 sinon, 2 sur un usage fautif.
"""

from __future__ import annotations

import io
import os
import re
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path
from typing import NamedTuple

PACKAGE = "com.pdftech.pdf_tech.engine"
RUNNER = "com.pdftech.pdf_tech.engine.test/androidx.test.runner.AndroidJUnitRunner"
SOURCES = "engine/src/main/java/com/pdftech/pdf_tech/engine"
APK = "engine/build/outputs/apk/androidTest/debug/engine-debug-androidTest.apk"
JVM_RESULTS = "engine/build/test-results/testDebugUnitTest"
NL = chr(10)
INSTRUMENTED, JVM = "instrumenté", "JVM"

# Chaque classe de test que nomme un sabotage, sous PACKAGE, et où elle tourne.
TESTS = {
    "FrontierTest": ("service.FrontierTest", INSTRUMENTED),
    "DocumentOpenerTest": ("document.DocumentOpenerTest", INSTRUMENTED),
    "ChannelRandomAccessTest": ("document.ChannelRandomAccessTest", JVM),
    "ChannelBytesTest": ("document.ChannelBytesTest", JVM),
    "StructureCheckTest": ("document.StructureCheckTest", JVM),
    "ChannelReadsTest": ("document.ChannelReadsTest", JVM),
    "PasswordPaddingTest": ("document.PasswordPaddingTest", JVM),
    "OpeningRefusalTest": ("document.OpeningRefusalTest", JVM),
    "PasswordTest": ("contract.PasswordTest", JVM),
    "GuardOracleTest": ("document.GuardOracleTest", INSTRUMENTED),
    "GuardTest": ("document.GuardTest", JVM),
    "PlanTest": ("contract.PlanTest", JVM),
    "WorkspaceTest": ("write.WorkspaceTest", JVM),
    "ChangeTrackerTest": ("write.ChangeTrackerTest", JVM),
    "FullWriterTest": ("write.FullWriterTest", JVM),
    "IncrementalWriterTest": ("write.IncrementalWriterTest", JVM),
}


class Sabotage(NamedTuple):
    name: str  # ce qui est retiré
    file: str  # sous SOURCES
    old: str  # texte d'origine, présent une seule fois
    new: str  # texte saboté
    test: str  # « Classe#méthode » qui doit échouer ; une méthode seule est de la classe de la suite
    seen_elsewhere: str = ""  # une course que l'émulateur ne montre pas : où elle a été vue échouer


FRONTIER = [Sabotage(*entry) for entry in [
    ("chien de garde muet", "client/EngineJobs.kt",
     "            withTimeoutOrNull(graceMillis) { end.await() } ?: link.kill()",
     "            withTimeoutOrNull(graceMillis) { end.await() }",
     "aCancelledJobThatNeverYieldsGetsTheEngineStopped"),
    ("tas épuisé d'une tâche annulée ignoré", "client/EngineJobs.kt",
     "                if (result.exhaustsEngine) link.kill()",
     "                result.hashCode()",
     "aCancelledJobThatRunsOutOfMemoryGetsTheEngineStopped"),
    ("tas épuisé effacé par l'annulation", "service/ToolLane.kt",
     "        if (job.isCancelled && !end.exhaustsEngine) JobEnd.Cancelled else end",
     "        if (job.isCancelled) JobEnd.Cancelled else end",
     "aCancelledJobThatRunsOutOfMemoryGetsTheEngineStopped"),
    ("tas épuisé laissé vivant", "client/EngineJobs.kt",
     "                if (result.exhaustsEngine) link.kill()",
     "                result.hashCode()",
     "anEngineOutOfMemorySaysSoAndTheNextJobRunsInAFreshOne"),
    ("lien neuf avant que le système oublie", "client/EngineConnection.kt",
     "            while (systemKnows(pid)) delay(POLL_MILLIS)",
     "            delay(0)",
     "aLinkWhoseEngineIsStoppedWaitsUntilTheSystemForgetsIt"),
    ("lien neuf sans attente, après un arrêt", "client/EngineJobs.kt",
     "        current()?.awaitGone()" + NL,
     "",
     "anEngineOutOfMemorySaysSoAndTheNextJobRunsInAFreshOne",
     "Galaxy S9, 2026-12-08, au premier essai"),
    ("issue trop grosse perdue", "service/RunningJob.kt",
     "        if (!send { listener.finished(JobResult(end)) } && listener.asBinder().isBinderAlive) {" + NL
     + "            send { listener.finished(JobResult(JobEnd.Failed(Failure.Internal))) }" + NL
     + "        }",
     "        send { listener.finished(JobResult(end)) }",
     "anOutcomeTooLargeToCrossFailsTheJobAndTheEngineLivesOn"),
    ("mort du client jamais vue", "service/EngineBinder.kt",
     "            job.watchClient { orphaned(job) } -> lane.submit(job)",
     "            true -> lane.submit(job)",
     "anEngineLeftWithACooperativeJobByADeadAppLivesOn"),
    ("annulation en file laissée à la voie", "service/RunningJob.kt",
     "        if (state.compareAndSet(State.WAITING, State.ENDED)) report(JobEnd.Cancelled)",
     "        state.get()",
     "aJobCancelledWhileItWaitsEndsAtOnceAndSparesTheOneRunning"),
    ("une voie par binder", "service/ToolLane.kt",
     "    fun submit(job: RunningJob) = thread.execute {",
     '    private val lane = Executors.newSingleThreadExecutor { Thread(it, "pdf-tool") }' + NL + NL
     + "    fun submit(job: RunningJob) = lane.execute {",
     "aBinderBornOfARebindingSharesTheOneToolLane"),
    ("orphelin jamais arrêté", "service/EngineBinder.kt",
     "        reaper.schedule({ if (!job.finished) Process.killProcess(Process.myPid()) }, graceMillis, TimeUnit.MILLISECONDS)",
     "        reaper.schedule({ }, graceMillis, TimeUnit.MILLISECONDS)",
     "anEngineLeftWithAStuckJobByADeadAppStopsItself"),
    ("orphelin arrêté même fini", "service/EngineBinder.kt",
     "        reaper.schedule({ if (!job.finished) Process.killProcess(Process.myPid()) }, graceMillis, TimeUnit.MILLISECONDS)",
     "        reaper.schedule({ Process.killProcess(Process.myPid()) }, graceMillis, TimeUnit.MILLISECONDS)",
     "anEngineLeftWithACooperativeJobByADeadAppLivesOn"),
    ("orphelin jamais annulé", "service/EngineBinder.kt",
     "        job.cancel()" + NL + "        reaper.schedule(",
     "        reaper.schedule(",
     "anEngineLeftWithACooperativeJobByADeadAppLivesOn"),
    ("entrée en écriture acceptée", "service/RunningJob.kt",
     '        check(descriptor.isReadOnly()) { "entrée ${input.index} ouverte en écriture" }',
     "        descriptor.isReadOnly()",
     "anInputOpenedForWritingIsRefusedByTheEngine"),
    ("annulation jamais lue", "service/RunningJob.kt",
     "        if (cancelled.get()) throw JobCancelledException()",
     "        cancelled.get()",
     "aCancelledJobThatReachesACheckpointStopsAndTheEngineLivesOn"),
    ("entrée laissée ouverte par l'outil", "service/RunningJob.kt",
     "        opened.forEach { it.closeQuietly() }" + NL,
     "",
     "theEngineClosesTheInputsAToolLeavesOpen"),
    ("descripteur gardé par l'appli", "client/InputOpener.kt",
     "        return InputReply(opening)",
     "        return InputReply(if (opening is InputOpening.Opened) InputOpening.Opened(opening.descriptor.dup()) else opening)",
     "theAppKeepsNoDescriptorOfTheInputsItHandsOver"),
    ("entrée prise à sa place", "client/InputOpener.kt",
     "        val input = InputRef(index)",
     "        val input = inputs[index]",
     "theAppOpensTheInputTheRequestNames"),
    ("entrée hors de la demande ouverte", "client/InputOpener.kt",
     '        require(input in inputs) { "entrée $index hors de la demande" }' + NL,
     "",
     "theAppOpensNoInputTheRequestDoesNotName"),
    ("ouvreur qui lève laissé passer", "client/InputOpener.kt",
     "    } catch (expected: Exception) {",
     "    } catch (expected: UnsupportedOperationException) {",
     "anOpenerThatThrowsLeavesTheInputUnavailable"),
    ("source fermée qui ouvre encore", "client/InputOpener.kt",
     "        opener = null" + NL,
     "",
     "aClosedInputSourceOpensNothingMore"),
    ("progression après l'issue", "client/JobListener.kt",
     "        onProgress = null" + NL,
     "",
     "aFinishedListenerPassesNothingMore"),
    ("deux fins pour une tâche", "client/JobListener.kt",
     "        onFinished = null" + NL,
     "",
     "aFinishedListenerPassesNothingMore"),
    ("issue qui écrase la dernière progression", "client/EngineJobs.kt",
     ".buffer(LAST_PROGRESS_AND_OUTCOME, BufferOverflow.DROP_OLDEST)",
     ".buffer(1, BufferOverflow.DROP_OLDEST)",
     "aSlowCollectorStillSeesTheLastProgressThenTheOutcome"),
    ("tâche lancée après la fermeture", "client/EngineJobs.kt",
     '        check(!closed) { "tâche lancée après la fermeture du client" }' + NL,
     "",
     "aJobLaunchedAfterCloseIsAProgrammingError"),
    ("attrape-tout retiré", "service/ToolLane.kt",
     "    } catch (expected: Exception) {" + NL + "        JobEnd.Failed(Failure.Internal)" + NL + "    }",
     "    }",
     "aToolThatThrowsFailsTheJobAndTheEngineLivesOn"),
    ("refus d'exécution changé en échec", "client/Wire.kt",
     "    is JobEnd.Planned, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)" + NL
     + "    is JobEnd.Refused -> Outcome.Refused(reasons)",
     "    is JobEnd.Planned, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)" + NL
     + "    is JobEnd.Refused -> Outcome.Failed(Failure.Internal)",
     "aRefusalCrossesWithItsReasons"),
    ("refus du plan changé en échec", "client/Wire.kt",
     "    is JobEnd.Done, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)" + NL
     + "    is JobEnd.Refused -> Outcome.Refused(reasons)",
     "    is JobEnd.Done, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)" + NL
     + "    is JobEnd.Refused -> Outcome.Failed(Failure.Internal)",
     "aDocumentTheGuardRefusesGetsNoPlan"),
    ("lien gardé après la mort de :pdf", "client/EngineConnection.kt",
     "        stopListeners.forEach { it() }" + NL + "        close()",
     "        stopListeners.forEach { it() }",
     "anEngineThatDiesFailsTheJobAndTheNextOneStartsAfresh"),
    ("lien mort réutilisé", "client/EngineJobs.kt",
     "            current()?.takeUnless { it.stopped } ?: EngineConnection(context, service).also { connection = it }",
     "            current() ?: EngineConnection(context, service).also { connection = it }",
     "anEngineThatDiesFailsTheJobAndTheNextOneStartsAfresh"),
    # Le plan, puis l'exécution qui le refait (R-12, D-056) : la tâche sur un document, l'étape à la frontière.
    ("étape de plan exécutée comme une exécution", "service/ToolLane.kt",
     "            JobStage.Check -> task.check().toEnd(JobEnd::Planned)",
     "            JobStage.Check -> task.run(com.pdftech.pdf_tech.engine.contract.PlanTerms(), emptySet())"
     ".toEnd(JobEnd::Done)",
     "aPlanCrossesWithItsTermsAndWritesNothing"),
    ("le plan exécute l'outil", "job/DocumentTask.kt",
     "judged { _, allowed -> Outcome.Done(allowed.terms) }",
     "judged { document, allowed -> work.tool.run(document, allowed.mode, scope).let { Outcome.Done(allowed.terms) } }",
     "aPlanCrossesWithItsTermsAndWritesNothing"),
    ("refus de la garde ignoré", "job/DocumentTask.kt",
     "            is Verdict.Refused -> Outcome.Refused(verdict.reasons)",
     "            is Verdict.Refused -> then(document, Verdict.Allowed(SaveMode.FULL, PlanTerms()))",
     "aDocumentTheGuardRefusesGetsNoPlan"),
    ("refus de l'ouverture changé", "job/DocumentTask.kt",
     "            is Opening.Refused -> Outcome.Refused(listOf(opening.reason))",
     "            is Opening.Refused -> Outcome.Refused(listOf(Refusal.Unreadable))",
     "thePasswordCrossesWithTheRequest"),
    ("mot de passe de la demande perdu", "job/DocumentTask.kt",
     "DocumentOpener.open(channel, request.password,",
     "DocumentOpener.open(channel, null,",
     "thePasswordCrossesWithTheRequest"),
    ("plan changé ignoré", "job/DocumentTask.kt",
     "            allowed.terms != seen -> Outcome.Refused(listOf(Refusal.PlanChanged))",
     "            false -> Outcome.Refused(listOf(Refusal.PlanChanged))",
     "aDocumentThatChangedSinceItsPlanIsJudgedAgainAndTheToolNeverRuns"),
    ("plan comparé sur ses seules conséquences", "job/DocumentTask.kt",
     "            allowed.terms != seen ->",
     "            allowed.terms.consequences != seen.consequences ->",
     "aDocumentThatChangedSinceItsPlanIsJudgedAgainAndTheToolNeverRuns"),
    ("accord vérifié avant le plan", "job/DocumentTask.kt",
     "            allowed.terms != seen -> Outcome.Refused(listOf(Refusal.PlanChanged))" + NL
     + "            missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "            missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))" + NL
     + "            allowed.terms != seen -> Outcome.Refused(listOf(Refusal.PlanChanged))",
     "aDocumentThatChangedSinceItsPlanIsJudgedAgainAndTheToolNeverRuns"),
    ("accord manquant ignoré", "job/DocumentTask.kt",
     "            missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "            false -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns"),
    ("descripteur illisible pris pour une erreur interne", "job/DocumentTask.kt",
     "Outcome.Failed(Failure.InputUnavailable(work.request.input, InputProblem.READ_FAILED))",
     "Outcome.Failed(Failure.Internal)",
     "anInputThatDoesNotReadIsUnavailable"),
    ("scratch gardé à la fin de l'étape", "service/RunningJob.kt",
     "        if (resolvedWorkspace.isInitialized()) workspace.clearScratch()",
     "        resolvedWorkspace.isInitialized()",
     "eachStageEmptiesTheScratchOfItsWorkspaceWhateverItsEnd"),
    ("scratch vidé sur une valeur seulement", "service/RunningJob.kt",
     "        if (resolvedWorkspace.isInitialized()) workspace.clearScratch()",
     "        if (resolvedWorkspace.isInitialized() && end is JobEnd.Done) workspace.clearScratch()",
     "eachStageEmptiesTheScratchOfItsWorkspaceWhateverItsEnd"),
    ("accord perdu à la frontière", "client/EngineJobs.kt",
     "JobStage.Run(plan.seen, plan.consented)",
     "JobStage.Run(plan.seen, emptySet())",
     "aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns"),
    ("termes vus perdus à la frontière", "client/EngineJobs.kt",
     "JobStage.Run(plan.seen, plan.consented)",
     "JobStage.Run(com.pdftech.pdf_tech.engine.contract.PlanTerms(), plan.consented)",
     "aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns"),
    ("plan accepté rejoué par le client", "client/EngineJobs.kt",
     "        plan.claim()",
     "        plan.seen",
     "anAcceptedPlanRunsOnce"),
    ("plan accepté réutilisable", "contract/Plan.kt",
     '        check(used.compareAndSet(false, true)) { "un plan accepté ne s\'exécute qu\'une fois" }',
     "        used.set(true)",
     "PlanTest"),
    ("accord partagé avec l'écran", "contract/Plan.kt",
     "AcceptedPlan(request, terms, consented.toSet())",
     "AcceptedPlan(request, terms, consented)",
     "PlanTest"),
    ("espace de travail créé par le moteur", "write/Workspace.kt",
     '        check(directory.isDirectory) { "espace de travail absent" }',
     "        directory.mkdirs()",
     "WorkspaceTest"),
    ("espace de travail créé par le moteur, à la frontière", "write/Workspace.kt",
     '        check(directory.isDirectory) { "espace de travail absent" }',
     "        directory.mkdirs()",
     "aRequestWhoseWorkspaceTheAppDidNotCreateIsAProgrammingError"),
    ("entrée ouverte avant l'espace", "job/DocumentTask.kt",
     "        val memory = scope.workspace.memory" + NL
     + "        val request = work.request" + NL
     + "        val channel = ParcelFileDescriptor.AutoCloseInputStream(scope.openInput(request.input)).channel",
     "        val request = work.request" + NL
     + "        val channel = ParcelFileDescriptor.AutoCloseInputStream(scope.openInput(request.input)).channel" + NL
     + "        val memory = scope.workspace.memory",
     "aRequestWhoseWorkspaceTheAppDidNotCreateIsAProgrammingError"),
    ("scratch vidé en surface", "write/Workspace.kt",
     "        scratch.listFiles()?.forEach(::deleteTree)",
     "        scratch.listFiles()?.forEach { it.delete() }",
     "WorkspaceTest"),
    ("liens suivis au ménage", "write/Workspace.kt",
     "            if (file.isRealDirectory()) file.listFiles()?.forEach(::deleteTree)",
     "            if (file.isDirectory) file.listFiles()?.forEach(::deleteTree)",
     "WorkspaceTest"),
    ("scratch en lien accepté", "write/Workspace.kt",
     "        if (!scratch.isRealDirectory() && !scratch.mkdir())",
     "        if (!scratch.isDirectory && !scratch.mkdir())",
     "WorkspaceTest"),
    # Le débordement de PdfBox (R-14, R-17) : dans le scratch/ de la demande, que la fin de l'étape vide.
    ("débordement hors de scratch", "job/DocumentTask.kt",
     "        val memory = scope.workspace.memory",
     "        val memory = com.pdftech.pdf_tech.engine.document.PdfMemory(scope.workspace.directory, 0)",
     "anOpenDocumentSpillsIntoTheScratchOfItsRequest"),
    ("débordement à la racine de l'espace", "write/Workspace.kt",
     "    val memory: PdfMemory = PdfMemory(scratch, mainMemoryBytes)",
     "    val memory: PdfMemory = PdfMemory(directory, mainMemoryBytes)",
     "anOpenDocumentSpillsIntoTheScratchOfItsRequest"),
    ("mémoire des espaces ignorée", "write/Workspace.kt",
     "Workspace(File(root, ref.name), mainMemoryBytes)",
     "Workspace(File(root, ref.name), PdfMemory.MAIN_MEMORY_BYTES)",
     "anOpenDocumentSpillsIntoTheScratchOfItsRequest"),
    # La relecture adverse de la partie D (§17) : les sens que les premiers tests ne départageaient pas.
    ("plan accepté s'il a rétréci", "job/DocumentTask.kt",
     "            allowed.terms != seen ->",
     "            !(seen.consequences.containsAll(allowed.terms.consequences) &&"
     " seen.notices.containsAll(allowed.terms.notices)) ->",
     "aConsequenceThatDisappearedChangesThePlanToo"),
    ("accord plus large que les termes refusé", "job/DocumentTask.kt",
     "            missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "            missing.isNotEmpty() || consented != allowed.terms.consequences ->"
     " Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "aConsentLargerThanTheTermsIsEnough"),
    ("mode de la garde perdu", "job/DocumentTask.kt",
     "            else -> work.tool.run(document, allowed.mode, scope)",
     "            else -> work.tool.run(document, SaveMode.FULL, scope)",
     "theToolGetsTheModeTheGuardChose"),
]]

DOCUMENT = [Sabotage(*entry) for entry in [
    # Les refus, nommés.
    ("certificat pris pour un fichier abîmé", "document/DocumentOpener.kt",
     "            PUBLIC_KEY -> Refusal.CertificateEncryption",
     "            PUBLIC_KEY -> Refusal.Unreadable",
     "aFileEncryptedForCertificatesIsRefusedWithoutTouchingTheCryptographyProviders"),
    ("mot de passe manquant pris pour un faux", "document/DocumentOpener.kt",
     "                if (password == null) Refusal.PasswordRequired else Refusal.WrongPassword",
     "                Refusal.WrongPassword",
     "anEncryptedFileAsksForItsPasswordThenSaysAWrongOneIsWrong"),
    ("mot de passe vide jamais essayé", "document/DocumentOpener.kt",
     "FilterRecordingParser(source, password?.text.orEmpty(), streams)",
     'FilterRecordingParser(source, password?.text ?: "-", streams)',
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("mot de passe refusé par SASLprep pris pour un fichier illisible", "document/DocumentOpener.kt",
     "                if (refusedBySaslPrep) Refusal.WrongPassword else Refusal.Unreadable",
     "                if (refusedBySaslPrep) Refusal.Unreadable else Refusal.Unreadable",
     "anEncryptedFileAsksForItsPasswordThenSaysAWrongOneIsWrong"),
    ("SASLprep supposé avant la révision 5", "document/DocumentOpener.kt",
     "passwordGiven && revision >= SASLPREP_REVISION &&",
     "passwordGiven &&",
     "OpeningRefusalTest"),
    ("toute cause prise pour SASLprep", "document/DocumentOpener.kt",
     "                    cause is IllegalArgumentException",
     "                    cause != null",
     "OpeningRefusalTest"),
    # Tout fermé, quoi qu'il arrive.
    ("descripteur laissé par une ouverture qui ne démarre pas", "document/DocumentOpener.kt",
     "        try {" + NL + "            val source = ChannelRandomAccess(channel, reads, checkpoint)" + NL
     + "            val streams = ScratchFile(memory.setting).also { scratch = it }",
     "        val streams = ScratchFile(memory.setting).also { scratch = it }" + NL + "        try {" + NL
     + "            val source = ChannelRandomAccess(channel, reads, checkpoint)",
     "anOpeningThatCannotStartStillClosesTheDescriptorItWasGiven"),
    ("refus laissé ouvert", "document/DocumentOpener.kt",
     "            if (opening !is Opening.Opened) closeTogether(document, channel, scratch)",
     "            if (opening == null) closeTogether(document, channel, scratch)",
     "aFileRefusedAfterItsAnalysisIsClosedWithItsScratchFiles"),
    ("annulation laissée ouverte", "document/DocumentOpener.kt",
     "            if (opening !is Opening.Opened) closeTogether(document, channel, scratch)",
     "            if (opening != null && opening !is Opening.Opened) closeTogether(document, channel, scratch)",
     "anOpeningCancelledByItsCheckpointClosesEverythingAndLetsTheCancellationOut"),
    ("document jamais fermé", "document/DocumentOpener.kt",
     "    override fun close() = closeTogether(document, channel, scratch)",
     "    override fun close() = closeTogether(null, channel, scratch)",
     "anOpenedDocumentClosesWithItsDescriptorAndItsScratchFiles"),
    ("fermeture qui lève", "document/DocumentOpener.kt",
     "        } catch (ignored: IOException) {" + NL + "            // Rien à rendre : voir plus haut.",
     "        } catch (ignored: IOException) {" + NL + "            throw ignored",
     "ChannelReadsTest"),
    ("fermeture arrêtée à la première qui échoue", "document/DocumentOpener.kt",
     "    for (resource in resources) {" + NL + "        try {" + NL + "            resource?.close()" + NL
     + "        } catch (ignored: IOException) {" + NL + "            // Rien à rendre : voir plus haut." + NL
     + "        }" + NL + "    }",
     "    try {" + NL + "        for (resource in resources) resource?.close()" + NL
     + "    } catch (ignored: IOException) {" + NL + "        // Rien à rendre : voir plus haut." + NL + "    }",
     "ChannelReadsTest"),
    # Aucun fichier ne fait lever l'ouverture (R-11).
    ("fichier abîmé qui fait lever l'ouverture", "document/DocumentOpener.kt",
     "            } catch (failure: IOException) {" + NL + "                refusalOf(",
     "            } catch (failure: IOException) {" + NL + "                if (failure.cause == null) throw failure" + NL
     + "                refusalOf(",
     "noDamagedFileLetsAnExceptionOut"),
    ("faits illisibles laissés sortir", "document/DocumentOpener.kt",
     "            } catch (expected: IOException) {" + NL + "                null" + NL + "            }" + NL + "        }"
     + NL + NL + "    /**",
     "            } catch (expected: IOException) {" + NL + "                throw expected" + NL + "            }" + NL
     + "        }" + NL + NL + "    /**",
     "aFileShortenedBeforeItsFactsAreReadIsRefusedAsUnreadable"),
    ("exception d'exécution d'un fichier mal formé laissée sortir", "document/DocumentOpener.kt",
     "    } catch (expected: RuntimeException) {" + NL + "        malformed" + NL + "    } catch (expected: StackOverflowError) {",
     "    } catch (expected: StackOverflowError) {",
     "noDamagedFileLetsAnExceptionOut"),
    ("pile épuisée par un fichier mal formé laissée sortir", "document/DocumentOpener.kt",
     "        malformed" + NL + "    } catch (expected: StackOverflowError) {" + NL + "        malformed" + NL + "    }",
     "        malformed" + NL + "    }",
     "noDamagedFileLetsAnExceptionOut"),
    ("annulation avalée par le filet", "document/DocumentOpener.kt",
     "            checkpoint()" + NL + "            reads.failure?.let { throw it }",
     "            reads.failure?.let { throw it }",
     "anOpeningCancelledByItsCheckpointClosesEverythingAndLetsTheCancellationOut"),
    # Une erreur du descripteur n'est pas un refus (§7).
    ("erreur du descripteur prise pour un refus", "document/DocumentOpener.kt",
     "            reads.failure?.let { throw it }" + NL,
     "",
     "aDescriptorThatFailsIsAnInputFailureNeverARefusalOfTheDocument"),
    ("erreur de lecture de PdfBox non retenue", "document/ChannelRandomAccess.kt",
     "reads.of { channel.read(page, pageStart + page.position()) }",
     "channel.read(page, pageStart + page.position())",
     "ChannelRandomAccessTest"),
    ("erreur de lecture du contrôle de structure non retenue", "document/StructureCheck.kt",
     "reads.of { channel.read(buffer, offset + buffer.position()) }",
     "channel.read(buffer, offset + buffer.position())",
     "ChannelBytesTest"),
    # Les faits (R-15).
    ("propriétaire jamais reconnu", "document/EncryptionFacts.kt",
     "            val openedAsOwner = document.currentAccessPermission.isOwnerPermission",
     "            val openedAsOwner = false",
     "anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt"),
    ("mot de passe utilisateur de R2 à R4 perdu", "document/EncryptionFacts.kt",
     '(decryptedFromOwnerKey(ownerPassword) + listOf("", ownerPassword)).distinct()',
     'listOf("", ownerPassword).distinct()',
     "anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt"),
    ("longueur de clé lue dans /Length seul", "document/EncryptionFacts.kt",
     "    private val keyBytes = keyBytesOf(encryption)",
     "    private val keyBytes = encryption.length / BITS_PER_BYTE",
     "anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt"),
    ("identifiant vide lu", "document/EncryptionFacts.kt",
     "document.document.documentID?.takeIf { it.size() > 0 }",
     "document.document.documentID",
     "anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt"),
    ("remplissage lu au-delà de sa longueur", "document/EncryptionFacts.kt",
     "        padded.size - start <= PASSWORD_PADDING.size &&" + NL,
     "",
     "PasswordPaddingTest"),
    ("droits lus sans leur révision", "document/Rights.kt",
     "if (revision < FIRST_REVISION_WITH_ALL_BITS) REVISION_2_BITS else REVISION_3_BITS",
     "REVISION_3_BITS",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("impression fidèle sans impression", "document/Rights.kt",
     "            return Rights(if (DocumentRight.PRINT in granted) granted else granted - DocumentRight.PRINT_HIGHRES)",
     "            return Rights(granted)",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("champ signature vide compté", "document/SignatureFacts.kt",
     "                ?.filter { it.cosObject.getDictionaryObject(COSName.V) != null }.orEmpty()",
     "                .orEmpty()",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    # Ce que les signatures permettent encore, lu par prudence (R-15, D-056) : chaque branche a son fichier aux limites.
    ("niveau de certification ignoré", "document/SignatureFacts.kt",
     "                is COSDictionary -> levelOf(parameters) ?: DEFAULT_P",
     "                is COSDictionary -> DEFAULT_P",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("P de certification absent pris pour strict", "document/SignatureFacts.kt",
     "                is COSDictionary -> levelOf(parameters) ?: DEFAULT_P",
     "                is COSDictionary -> levelOf(parameters) ?: NO_CHANGES",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("certification sans paramètres prise pour stricte", "document/SignatureFacts.kt",
     "                null -> DEFAULT_P",
     "                null -> NO_CHANGES",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("paramètres de certification mal formés pris pour permissifs", "document/SignatureFacts.kt",
     "                is COSDictionary -> levelOf(parameters) ?: DEFAULT_P" + NL + "                else -> NO_CHANGES",
     "                is COSDictionary -> levelOf(parameters) ?: DEFAULT_P" + NL + "                else -> DEFAULT_P",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("certification mal formée prise pour permissive", "document/SignatureFacts.kt",
     "                ?: return NO_CHANGES",
     "                ?: return DEFAULT_P",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("P illisible pris pour absent", "document/SignatureFacts.kt",
     "                is COSInteger -> p.intValue()" + NL + "                else -> NO_CHANGES",
     "                is COSInteger -> p.intValue()" + NL + "                else -> null",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("P absent pris pour un verrou", "document/SignatureFacts.kt",
     "                null -> null",
     "                null -> DEFAULT_P",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("verrou des signatures d'approbation ignoré", "document/SignatureFacts.kt",
     "                signatureLock = signed.filter",
     "                signatureLock = emptyList<PDSignatureField>().filter",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("signature de certification lue en verrou", "document/SignatureFacts.kt",
     ".filter { it.cosObject.getDictionaryObject(COSName.V) !== certifying }",
     ".filter { it.cosObject.getDictionaryObject(COSName.V) != null }",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("verrou le moins strict retenu", "document/SignatureFacts.kt",
     "                    .flatMap(::lockLevelsOf).minOrNull(),",
     "                    .flatMap(::lockLevelsOf).maxOrNull(),",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("/Lock du champ ignoré pour le verrou", "document/SignatureFacts.kt",
     "            return listOfNotNull(field.cosObject.getCOSDictionary(LOCK)?.let(::levelOf)) + transforms",
     "            return transforms",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("transformations ignorées pour le verrou", "document/SignatureFacts.kt",
     "            return listOfNotNull(field.cosObject.getCOSDictionary(LOCK)?.let(::levelOf)) + transforms",
     "            return listOfNotNull(field.cosObject.getCOSDictionary(LOCK)?.let(::levelOf))",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("DocMDP d'une signature d'approbation ignorée", "document/SignatureFacts.kt",
     "references(it, FIELD_MDP, COSName.DOCMDP)",
     "references(it, FIELD_MDP)",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("seule la première FieldMDP lue", "document/SignatureFacts.kt",
     "+ fieldMdp.map(::lockOf)",
     "+ fieldMdp.take(1).map(::lockOf)",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("droits d'usage UR3 ignorés", "document/SignatureFacts.kt",
     "(permissions.containsKey(UR3) || permissions.containsKey(UR))",
     "permissions.containsKey(UR)",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("droits d'usage UR ignorés", "document/SignatureFacts.kt",
     "(permissions.containsKey(UR3) || permissions.containsKey(UR))",
     "permissions.containsKey(UR3)",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("ajouts seulement ignorés", "document/SignatureFacts.kt",
     "                appendOnly = form?.isAppendOnly == true,",
     "                appendOnly = false,",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    # La structure, et le chiffrement qu'une réparation perd.
    ("structure toujours saine", "document/StructureCheck.kt",
     "            pending += linksOfSectionAt(source, offset) ?: return false",
     "            pending += linksOfSectionAt(source, offset).orEmpty()",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("chiffrement perdu par la réparation accepté", "document/DocumentFacts.kt",
     "!structureSound && StructureCheck.namesEncryption(bytes)) {",
     "!structureSound && bytes.length < 0) {",
     "noDamagedFileLetsAnExceptionOut"),
    ("nom coupé entre deux fenêtres manqué", "document/StructureCheck.kt",
     "            start += window.size - ENCRYPT.size",
     "            start += window.size",
     "StructureCheckTest"),
    ("fin de fenêtre prise pour la fin d'un nom", "document/StructureCheck.kt",
     "if (at == window.size) atEnd else",
     "if (at == window.size) true else",
     "StructureCheckTest"),
    # L'annulation (§3).
    ("lecture de PdfBox jamais annulée", "document/ChannelRandomAccess.kt",
     "            checkpoint()" + NL + "            pageStart = position - position % PAGE",
     "            pageStart = position - position % PAGE",
     "ChannelRandomAccessTest"),
    ("contrôle de structure jamais annulé", "document/StructureCheck.kt",
     "        checkpoint()" + NL + "        val buffer = ByteBuffer.allocate(size)",
     "        val buffer = ByteBuffer.allocate(size)",
     "ChannelBytesTest"),
    ("fichier raccourci lu à moitié", "document/StructureCheck.kt",
     '                throw EOFException("$size octets demandés en $offset, ${buffer.remaining()} manquent")',
     "                break",
     "ChannelBytesTest"),
    ("mot de passe écrit en clair", "contract/Password.kt",
     '    override fun toString(): String = "Password(masqué)"',
     '    override fun toString(): String = "Password($text)"',
     "PasswordTest"),
]]

# La garde : l'oracle de P6 (104 cas, instrumenté) voit ce que les fichiers du corpus montrent, verdict entier ;
# GuardTest (JVM), ce qu'aucun ne combine (tous les refus d'un coup, un P hors norme, l'ordre des droits et des champs).
GARDE = [Sabotage(*entry) for entry in [
    # Les refus, dans l'ordre de D-049, chacun une fois.
    ("droit refusé ignoré", "document/Guard.kt",
     "                .map { Refusal.RightDenied(it.first()) }.distinct().forEach(::add)",
     "                .map { Refusal.RightDenied(it.first()) }.distinct().forEach { it.hashCode() }",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("droit le moins direct nommé", "document/Guard.kt",
     "Refusal.RightDenied(it.first())",
     "Refusal.RightDenied(it.last())",
     "GuardTest"),
    ("droit refusé deux fois", "document/Guard.kt",
     "                .map { Refusal.RightDenied(it.first()) }.distinct()",
     "                .map { Refusal.RightDenied(it.first()) }",
     "GuardTest"),
    ("droits refusés dans l'ordre de la demande", "document/Guard.kt",
     "        val kinds = ModificationKind.entries.filter { it in modification.kinds }",
     "        val kinds = modification.kinds.toList()",
     "GuardTest"),
    ("certification ignorée", "document/Guard.kt",
     "            ?.let { add(Refusal.Certified(it)) }",
     "            ?.let { it.hashCode() }",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("verrou de signature ignoré", "document/Guard.kt",
     "            ?.let { add(Refusal.SignatureLocked(it)) }",
     "            ?.let { it.hashCode() }",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("verrou de signature pris pour une certification", "document/Guard.kt",
     "            ?.let { add(Refusal.SignatureLocked(it)) }",
     "            ?.let { add(Refusal.Certified(it)) }",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("annotation refusée par P = 3", "document/Guard.kt",
     "                kind == ModificationKind.FILL || kind == ModificationKind.ANNOTATE",
     "                kind == ModificationKind.FILL",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("P hors norme pris pour permissif", "document/Guard.kt",
     "        else -> AllowedChanges.NONE",
     "        else -> if (p == 1) AllowedChanges.NONE else AllowedChanges.FORM_FILLING_AND_ANNOTATIONS",
     "GuardTest"),
    ("un seul genre permis suffit", "document/Guard.kt",
     "Boolean = kinds.all { kind ->",
     "Boolean = kinds.any { kind ->",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("champ verrouillé écrit", "document/Guard.kt",
     "filter(facts.signatures::isLocked).forEach { add(Refusal.LockedField(it)) }",
     "filter(facts.signatures::isLocked).forEach { it.hashCode() }",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("champs verrouillés dans le désordre", "document/Guard.kt",
     "modification.fields.sorted().filter",
     "modification.fields.filter",
     "GuardTest"),
    ("structure à réparer réécrite sans les deux mots de passe", "document/Guard.kt",
     "        if (!facts.structureSound && !facts.rewritable) add(Refusal.RepairNeedsBothPasswords)",
     "        facts.structureSound.hashCode()",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("un seul refus rendu", "document/Guard.kt",
     "        return if (reasons.isEmpty()) allowed(facts) else Verdict.Refused(reasons)",
     "        return if (reasons.isEmpty()) allowed(facts) else Verdict.Refused(reasons.take(1))",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("propriétaire seul pris pour les deux mots de passe", "document/Guard.kt",
     "    private val DocumentFacts.rewritable: Boolean get() = encryption?.canReencrypt ?: true",
     "    private val DocumentFacts.rewritable: Boolean get() = encryption?.openedAsOwner ?: true",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    # Le mode et les termes d'un enregistrement permis.
    ("structure à réparer ignorée", "document/Guard.kt",
     "            !facts.structureSound -> Verdict.Allowed(",
     "            false -> Verdict.Allowed(",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("signature perdue tue", "document/Guard.kt",
     "PlanTerms(consequences = setOfNotNull(Consequence.SignatureLost.takeIf { signatures.signed }) + lost),",
     "PlanTerms(consequences = lost),",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("droits d'usage perdus tus par la réparation", "document/Guard.kt",
     "PlanTerms(consequences = setOfNotNull(Consequence.SignatureLost.takeIf { signatures.signed }) + lost),",
     "PlanTerms(consequences = setOfNotNull(Consequence.SignatureLost.takeIf { signatures.signed })),",
     "GuardTest"),
    ("signé lu au seul nombre de signatures", "document/SignatureFacts.kt",
     "    val signed: Boolean get() = signatures > 0 || certification != null",
     "    val signed: Boolean get() = signatures > 0",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("ajouts seulement pris pour une signature", "document/SignatureFacts.kt",
     "    val signed: Boolean get() = signatures > 0 || certification != null",
     "    val signed: Boolean get() = signatures > 0 || certification != null || appendOnly",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("droits d'usage perdus tus par l'ajout signé", "document/Guard.kt",
     "PlanTerms(lost, setOf(Notice.SignedRevisionKept))",
     "PlanTerms(notices = setOf(Notice.SignedRevisionKept))",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("révision signée gardée tue", "document/Guard.kt",
     "PlanTerms(lost, setOf(Notice.SignedRevisionKept))",
     "PlanTerms(lost)",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("ajouts seulement réécrit", "document/Guard.kt",
     "            signatures.appendOnly || !facts.rewritable -> Verdict.Allowed(",
     "            !facts.rewritable -> Verdict.Allowed(",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("chiffré ajouté malgré les deux mots de passe", "document/Guard.kt",
     "            signatures.appendOnly || !facts.rewritable -> Verdict.Allowed(",
     "            signatures.appendOnly || facts.encryption != null -> Verdict.Allowed(",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("historique gardé tu", "document/Guard.kt",
     "                PlanTerms(consequences = setOf(Consequence.HistoryKept) + lost),",
     "                PlanTerms(consequences = lost),",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("droits d'usage perdus tus par la réécriture", "document/Guard.kt",
     "            else -> Verdict.Allowed(SaveMode.FULL, PlanTerms(consequences = lost))",
     "            else -> Verdict.Allowed(SaveMode.FULL, PlanTerms())",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
]]

# Les écrivains de l'étape 2.4 (D-057), recopiés du prototype : chaque correctif de PdfBox, chaque règle des drapeaux.
ECRITURE = [Sabotage(*entry) for entry in [
    ("flux empreint sur son premier morceau", "write/ChangeTracker.kt",
     "                    read = input.read(buffer)",
     "                    read = -1",
     "ChangeTrackerTest"),
    ("dictionnaire changé aussi marqué", "write/ChangeTracker.kt",
     "        form.flagOnly(flagged)",
     "        form.flagOnly(changed)",
     "ChangeTrackerTest"),
    ("drapeaux de PdfBox laissés", "write/ChangeTracker.kt",
     "        val flag = key in keys",
     "        val flag = key in keys || holder.isNeedToBeUpdated",
     "ChangeTrackerTest"),
    ("table en flux gardée à la réécriture", "write/FullWriter.kt",
     "            cos.setIsXRefStream(false)",
     "            cos.setIsXRefStream(true)",
     "FullWriterTest"),
    ("entrées de la table en flux gardées au trailer", "write/FullWriter.kt",
     "            STREAM_ENTRIES.forEach(cos.trailer::removeItem)",
     "            STREAM_ENTRIES.forEach { it.hashCode() }",
     "FullWriterTest"),
    ("/Size de l'ajout laissé à PdfBox", "write/IncrementalWriter.kt",
     "            if (obj === document.trailer) obj.setLong(COSName.SIZE, maxOf(obj.getLong(COSName.SIZE), number + 1))",
     "            if (obj === document.trailer) obj.hashCode()",
     "IncrementalWriterTest"),
    ("table en flux de l'ajout sans entrée pour elle-même", "write/IncrementalWriter.kt",
     "                addXRefEntry(COSWriterXRefEntry(standardOutput.pos, null, COSObjectKey(number + 1, 0)))",
     "                number.hashCode()",
     "IncrementalWriterTest"),
    # L'espace de travail, côté sorties (D-057) : scratch/ vidé au début, out/, .part.
    ("scratch laissé au début de l'étape", "write/Workspace.kt",
     "        // Le début d'une étape : une mort de `:pdf` a pu laisser plein le `scratch/` de la précédente." + NL
     + "        clearScratch()",
     "        // Le début d'une étape : une mort de `:pdf` a pu laisser plein le `scratch/` de la précédente.",
     "WorkspaceTest"),
    ("sorties d'un essai gardées", "write/Workspace.kt",
     "        if (outputs.isRealDirectory()) outputs.listFiles()?.forEach(::deleteTree)",
     "        if (outputs.isRealDirectory()) outputs.listFiles()?.forEach { it.hashCode() }",
     "WorkspaceTest"),
    ("nom de sortie pris écrasé", "write/Workspace.kt",
     '        check(!target.exists()) { "sortie déjà écrite" }',
     "        target.delete()",
     "WorkspaceTest"),
    ("sorties en lien acceptées", "write/Workspace.kt",
     "        if (!outputs.isRealDirectory() && !outputs.mkdir())",
     "        if (!outputs.isDirectory && !outputs.mkdir())",
     "WorkspaceTest"),
    ("sortie écrite sous son nom", "write/Workspace.kt",
     '        return PendingOutput(File(outputs, ".${file.name}$PART"), target, file)',
     "        return PendingOutput(target, target, file)",
     "WorkspaceTest"),
    ("sortie abandonnée gardée", "write/PendingOutput.kt",
     "            if (!committed) part.delete()",
     "            if (!committed) part.hashCode()",
     "WorkspaceTest"),
    ("ancien .part prolongé", "write/PendingOutput.kt",
     "BufferedOutputStream(FileOutputStream(part), BUFFER_BYTES)",
     "BufferedOutputStream(FileOutputStream(part, true), BUFFER_BYTES)",
     "WorkspaceTest"),
]]

SUITES = {
    "frontiere": ("FrontierTest", FRONTIER),
    "document": ("DocumentOpenerTest", DOCUMENT),
    "garde": ("GuardOracleTest", GARDE),
    "ecriture": ("ChangeTrackerTest", ECRITURE),
}


class Test(NamedTuple):
    cls: str  # nom complet de la classe
    method: str | None  # None : la classe entière
    where: str  # INSTRUMENTED ou JVM

    @staticmethod
    def of(test: str, suite_class: str) -> Test:
        """« Classe#méthode », « Classe » (entière), ou « méthode » (de la classe de la suite)."""
        if "#" in test:
            name, method = test.split("#", 1)
        elif test in TESTS:
            name, method = test, None
        else:
            name, method = suite_class, test
        path, where = TESTS[name]
        return Test(f"{PACKAGE}.{path}", method, where)


def run(args: list[str], cwd: Path | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(args, cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace")


class Bench:
    def __init__(self, serial: str, copy: Path) -> None:
        self.serial = serial
        self.copy = copy
        self.adb = str(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / "adb")
        self.gradlew = str(copy / ("gradlew.bat" if os.name == "nt" else "gradlew"))

    def judge(self, test: Test, install: bool = True) -> bool | None:
        """Vrai si [test] passe sur la copie, faux s'il échoue, None si rien ne se lit : une copie qui ne compile pas
        n'est pas un test qui échoue."""
        if test.where == JVM:
            return self.jvm(test)
        if install and not self.install():
            return None
        return self.instrumented(test)

    def install(self) -> bool:
        """Compile l'APK de test de la copie et l'installe. Faux sur un échec : l'APK précédent serait jugé."""
        for args, cwd in (([self.gradlew, "-q", ":engine:assembleDebugAndroidTest"], self.copy),
                          ([self.adb, "-s", self.serial, "install", "-r", "-t", str(self.copy / APK)], None)):
            result = run(args, cwd=cwd)
            if result.returncode != 0:
                print(result.stdout[-2000:], result.stderr[-2000:])
                return False
        return True

    def instrumented(self, test: Test) -> bool | None:
        target = test.cls if test.method is None else f"{test.cls}#{test.method}"
        output = run([self.adb, "-s", self.serial, "shell", "am", "instrument", "-w", "-r",
                      "-e", "class", target, RUNNER]).stdout
        if "FAILURES!!!" in output or re.search(r"^INSTRUMENTATION_STATUS_CODE: -2$", output, re.MULTILINE):
            return False
        if re.search(r"^OK \(\d+ tests?\)", output, re.MULTILINE):
            return True
        print(output[-3000:])
        return None

    def jvm(self, test: Test) -> bool | None:
        compiled = run([self.gradlew, "-q", ":engine:compileDebugUnitTestKotlin"], cwd=self.copy)
        if compiled.returncode != 0:
            print(compiled.stdout[-2000:], compiled.stderr[-2000:])
            return None
        target = test.cls if test.method is None else f"{test.cls}.{test.method}"
        result = run([self.gradlew, "-q", ":engine:testDebugUnitTest", "--tests", target], cwd=self.copy)
        if result.returncode == 0:
            return True
        report = self.copy / JVM_RESULTS / f"TEST-{test.cls}.xml"
        if report.exists() and re.search(r'failures="[1-9]', report.read_text(encoding="utf-8", errors="replace")):
            return False
        print(result.stdout[-2000:], result.stderr[-2000:])
        return None


def main() -> int:
    if len(sys.argv) not in (3, 4) or sys.argv[1] not in SUITES:
        print(__doc__)
        return 2
    suite, serial = sys.argv[1], sys.argv[2]
    if not re.fullmatch(r"emulator-\d+", serial):
        print(f"{serial} : un émulateur seulement (emulator-NNNN). Le banc installe un APK et tue des processus.")
        return 2
    suite_class, sabotages = SUITES[suite]
    if len(sys.argv) == 4:
        sabotages = [sabotage for sabotage in sabotages if sys.argv[3] in sabotage.name]
        if not sabotages:
            print(f"aucun sabotage de la suite {suite} ne contient « {sys.argv[3]} »")
            return 2
    repo = Path(__file__).resolve().parent.parent
    # Sous build/ (ignoré par Git), sur le disque du dépôt : la copie compile, et le dossier temporaire du système
    # peut être sur un disque plein. Un démon Gradle peut retenir un fichier sous Windows : le ménage n'échoue pas.
    scratch = repo / "build"
    scratch.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=f"sabotage-{suite}-", dir=scratch, ignore_cleanup_errors=True) as temp:
        copy = Path(temp)
        archive = subprocess.run(["git", "archive", "HEAD"], cwd=repo, capture_output=True, check=True).stdout
        with tarfile.open(fileobj=io.BytesIO(archive)) as tar:
            tar.extractall(copy, filter="data")
        bench = Bench(serial, copy)
        failures = 0
        for sabotage in sabotages:
            path = copy / SOURCES / sabotage.file
            pristine = path.read_bytes().decode("utf-8")
            if pristine.count(sabotage.old) != 1:
                print(f"{sabotage.name:42} texte d'origine introuvable : le banc est à mettre à jour")
                failures += 1
                continue
            if sabotage.seen_elsewhere:
                print(f"{sabotage.name:42} {sabotage.test:62} hors émulateur ({sabotage.seen_elsewhere})", flush=True)
                continue
            path.write_bytes(pristine.replace(sabotage.old, sabotage.new).encode("utf-8"))
            try:
                seen = bench.judge(Test.of(sabotage.test, suite_class)) is False
            finally:
                path.write_bytes(pristine.encode("utf-8"))
            print(f"{sabotage.name:42} {sabotage.test:62} {'vu' if seen else 'NON VU'}", flush=True)
            failures += 0 if seen else 1
        if not bench.install():
            return 1
        for test in sorted({sabotage.test for sabotage in sabotages}):
            green = bench.judge(Test.of(test, suite_class), install=False) is True
            print(f"{'(témoin)':42} {test:62} {'vert' if green else 'ROUGE'}", flush=True)
            failures += 0 if green else 1
        run([bench.gradlew, "--stop"], cwd=copy)
    print(f"{len(sabotages)} sabotages, {failures} défaut(s)")
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
