#!/usr/bin/env python3
"""Banc de sabotage des gardes du moteur (docs/03-ARCHITECTURE.md §13, R-26 : chaque garde vue échouer).

Chaque garde d'une suite est retirée à son tour, dans une copie du commit courant (`git archive HEAD`) : le test qui
la couvre doit alors échouer. Sans sabotage, chacun de ces tests doit passer (témoins). Un sabotage « NON VU » veut
dire qu'un test vert ne prouve pas ce qu'il dit. Un test est instrumenté (joué sur l'émulateur) ou JVM (les tests
unitaires de `:engine`), selon sa classe (TESTS).

Suites :
  - `frontiere` : la frontière avec `:pdf` (§3 ; client, service, `FrontierTest`), les entrées et leur copie
    (`InputsTest`), l'étape sur un document, son plan et son exécution (D-056, D-057 ; `DocumentStageTest`) ;
  - `document` : l'ouverture unique et les faits (R-14, R-15, R-16 ; paquet `document`, `DocumentOpenerTest`), dont
    qui a ouvert un document chiffré, et ce qui se rechiffre (D-057 ; `EncryptionFactsTest`, `ReencryptionTest`) ;
  - `garde` : la garde des outils qui modifient un document (D-049, D-056 ; `Guard`, `GuardOracleTest`, `GuardTest`) ;
  - `ecriture` : les écrivains recopiés du prototype, l'enregistrement selon la garde et les sorties de l'espace
    (D-057 ; `ChangeTracker`, `FullWriter`, `IncrementalWriter`, `SavePlan`, `Workspace`, `PendingOutput`) ;
  - `place` : la place sur le téléphone (R-20, D-057 partie B, D-059 ; `NotEnoughSpace` avant la copie et avant la
    sortie, la borne de la sortie (`WrittenSize`) et sa limite à l'écriture, le débordement de PdfBox plafonné et
    surveillé, `StorageFull` reconnu à l'`errno` ou constaté par le moteur ; `SpaceTest`, `DiskFullTest`,
    `WrittenSizeTest`, `WatchedScratchTest`, `InputCopyTest`, `AndroidDiskSpaceTest`). Ses tests instrumentés
    lestent ou remplissent le disque : l'émulateur seulement, comme tout le banc ;
  - `pivoter` : la partie D de l'étape 2.4 (D-060) : ce que PdfBox perd à l'ouverture, refusé (`UnreadObjects`,
    le contrôle de `checkPages` ; `PdfBoxLossTest`, `UnreadObjectsTest`), le parcours des pages de PdfRenderer
    (`PageTree`, les pages des faits ; `PageTreeTest`, `DocumentFactsTest`), Pivoter et sa rotation lue comme
    PDFium (`DisplayedRotationTest`, `RotateTest`, `RotationOracleTest`, PdfRenderer pour oracle), l'ajout
    incrémental qui ne rend jamais une sortie vide et garde le premier élément de `/ID`
    (`IncrementalWriterTest`), et la révision bornée : ce qui a une clé, les porteurs de ce qu'un outil annonce, la
    prévision qui contient les changements, l'empreinte par ce qui s'écrit, la borne de la révision, un flux plus
    long que son `/Length` compté entier (`ObjectGraphTest`, `ChangeTrackerTest`, `SavePlanTest`,
    `RevisionSizeTest`, `LongerThanDeclaredTest`).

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

Avant toute compilation, le banc vérifie que chaque sabotage choisi se joue encore (son texte d'origine une seule fois
dans le code, son test présent) ; sinon il s'arrête sans rien jouer.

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
    "DocumentStageTest": ("service.DocumentStageTest", INSTRUMENTED),
    "InputsTest": ("service.InputsTest", INSTRUMENTED),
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
    "SavePlanTest": ("write.SavePlanTest", JVM),
    "ReencryptionTest": ("document.ReencryptionTest", JVM),
    "EncryptionFactsTest": ("document.EncryptionFactsTest", JVM),
    "SpaceTest": ("service.SpaceTest", INSTRUMENTED),
    "DiskFullTest": ("document.DiskFullTest", INSTRUMENTED),
    "RefusalTest": ("contract.RefusalTest", JVM),
    "WrittenSizeTest": ("write.WrittenSizeTest", JVM),
    "WatchedScratchTest": ("document.WatchedScratchTest", JVM),
    "InputCopyTest": ("job.InputCopyTest", INSTRUMENTED),
    "AndroidDiskSpaceTest": ("write.AndroidDiskSpaceTest", INSTRUMENTED),
    "PdfBoxLossTest": ("document.PdfBoxLossTest", INSTRUMENTED),
    "UnreadObjectsTest": ("document.UnreadObjectsTest", JVM),
    "PageTreeTest": ("document.PageTreeTest", JVM),
    "DocumentFactsTest": ("document.DocumentFactsTest", JVM),
    "ObjectGraphTest": ("write.ObjectGraphTest", JVM),
    "RevisionSizeTest": ("write.RevisionSizeTest", JVM),
    "LongerThanDeclaredTest": ("write.LongerThanDeclaredTest", INSTRUMENTED),
    "DisplayedRotationTest": ("pages.DisplayedRotationTest", JVM),
    "RotateTest": ("pages.RotateTest", JVM),
    "RotationOracleTest": ("pages.RotationOracleTest", INSTRUMENTED),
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
     '        check(!descriptor.isRegularFile() || descriptor.isReadOnly()) { "entrée ${input.index} ouverte en écriture" }',
     "        descriptor.isReadOnly()",
     "InputsTest#anInputOpenedForWritingIsRefusedByTheEngine"),
    ("socket, en lecture et écriture, refusée", "service/RunningJob.kt",
     "        check(!descriptor.isRegularFile() || descriptor.isReadOnly())",
     "        check(descriptor.isReadOnly())",
     "InputsTest#aSocketPairIsReadToo"),
    ("annulation jamais lue", "service/RunningJob.kt",
     "        if (cancelled.get()) throw JobCancelledException()",
     "        cancelled.get()",
     "aCancelledJobThatReachesACheckpointStopsAndTheEngineLivesOn"),
    ("entrée laissée ouverte à la fin de la tâche", "service/RunningJob.kt",
     "        opened.forEach { it.closeQuietly() }" + NL,
     "",
     "InputsTest#aJobClosesAtItsEndTheInputsLeftOpen"),
    ("descripteur gardé par l'appli", "client/InputOpener.kt",
     "        return InputReply(opening)",
     "        return InputReply(if (opening is InputOpening.Opened) InputOpening.Opened(opening.descriptor.dup()) else opening)",
     "InputsTest#theAppKeepsNoDescriptorOfTheInputsItHandsOver"),
    ("entrée prise à sa place", "client/InputOpener.kt",
     "        val input = InputRef(index)",
     "        val input = inputs[index]",
     "InputsTest#theAppOpensTheInputTheRequestNamesOncePerPlan"),
    ("entrée hors de la demande ouverte", "client/InputOpener.kt",
     '        require(input in inputs) { "entrée $index hors de la demande" }' + NL,
     "",
     "InputsTest#aSourceOpensNoInputTheRequestDoesNotName"),
    ("ouvreur qui lève laissé passer", "client/InputOpener.kt",
     "    } catch (expected: Exception) {",
     "    } catch (expected: UnsupportedOperationException) {",
     "InputsTest#anOpenerThatThrowsLeavesTheInputUnavailable"),
    ("source fermée qui ouvre encore", "client/InputOpener.kt",
     "        opener = null" + NL,
     "",
     "InputsTest#aClosedInputSourceOpensNothingMore"),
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
     "    } catch (failure: Exception) {" + NL
     + "        JobEnd.Failed(if (failure.meansDiskFull()) Failure.StorageFull else Failure.Internal)" + NL + "    }",
     "    }",
     "aToolThatThrowsFailsTheJobAndTheEngineLivesOn"),
    ("refus d'exécution changé en échec", "client/Wire.kt",
     "    is JobEnd.Planned, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)" + NL
     + "    is JobEnd.Refused -> Outcome.Refused(reasons)",
     "    is JobEnd.Planned, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)" + NL
     + "    is JobEnd.Refused -> Outcome.Failed(Failure.Internal)",
     "DocumentStageTest#aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns"),
    ("refus du plan changé en échec", "client/Wire.kt",
     "    is JobEnd.Done, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)" + NL
     + "    is JobEnd.Refused -> Outcome.Refused(reasons)",
     "    is JobEnd.Done, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)" + NL
     + "    is JobEnd.Refused -> Outcome.Failed(Failure.Internal)",
     "DocumentStageTest#aDocumentTheGuardRefusesGetsNoPlan"),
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
     "            JobStage.Check -> task.check().toEnd { JobEnd.Planned(it.terms, it.fingerprint) }",
     "            JobStage.Check -> task.check().toEnd {" + NL
     + "                task.run(it.terms, it.fingerprint, it.terms.consequences)" + NL
     + "                JobEnd.Planned(it.terms, it.fingerprint)" + NL
     + "            }",
     "DocumentStageTest#aPlanCrossesWithItsTermsAndWritesOnlyTheCopyOfItsInput"),
    ("le plan exécute l'outil", "job/DocumentTask.kt",
     "notEnoughSpace(missing) ?: Outcome.Done(JudgedPlan(allowed.terms, copy.fingerprint))",
     "notEnoughSpace(missing) ?: save(document, allowed, Long.MAX_VALUE)"
     ".let { Outcome.Done(JudgedPlan(allowed.terms, copy.fingerprint)) }",
     "DocumentStageTest#aPlanCrossesWithItsTermsAndWritesOnlyTheCopyOfItsInput"),
    ("refus de la garde ignoré", "job/DocumentTask.kt",
     "            is Verdict.Refused -> Outcome.Refused(verdict.reasons)",
     "            is Verdict.Refused ->"
     " then(document, Verdict.Allowed(com.pdftech.pdf_tech.engine.document.SaveMode.FULL, PlanTerms()))",
     "DocumentStageTest#aDocumentTheGuardRefusesGetsNoPlan"),
    ("refus de l'ouverture changé", "job/DocumentTask.kt",
     "            is Opening.Refused -> Outcome.Refused(listOf(opening.reason))",
     "            is Opening.Refused -> Outcome.Refused(listOf(Refusal.Unreadable))",
     "DocumentStageTest#thePasswordCrossesWithTheRequest"),
    ("mot de passe de la demande perdu", "job/DocumentTask.kt",
     "DocumentOpener.open(copy.channel, work.request.password,",
     "DocumentOpener.open(copy.channel, null,",
     "DocumentStageTest#thePasswordCrossesWithTheRequest"),
    ("termes changés ignorés", "job/DocumentTask.kt",
     "            copy.fingerprint != fingerprint || allowed.terms != seen ->",
     "            copy.fingerprint != fingerprint ->",
     "DocumentStageTest#aPlanWhoseTermsAreNotTheEnginesIsRefused"),
    ("entrée autre que celle du plan exécutée", "job/DocumentTask.kt",
     "            copy.fingerprint != fingerprint || allowed.terms != seen ->",
     "            allowed.terms != seen ->",
     "DocumentStageTest#aDocumentWhoseCopyIsLostIsCopiedAgainAndJudgedAgain"),
    ("plan comparé sur ses seules conséquences", "job/DocumentTask.kt",
     "            copy.fingerprint != fingerprint || allowed.terms != seen ->",
     "            copy.fingerprint != fingerprint || allowed.terms.consequences != seen.consequences ->",
     "DocumentStageTest#aPlanWhoseTermsAreNotTheEnginesIsRefused"),
    ("accord vérifié avant le plan", "job/DocumentTask.kt",
     "copy.fingerprint != fingerprint || allowed.terms != seen ->" + NL
     + "                            Outcome.Refused(listOf(Refusal.PlanChanged))" + NL
     + "                        missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))" + NL
     + "                        copy.fingerprint != fingerprint || allowed.terms != seen ->" + NL
     + "                            Outcome.Refused(listOf(Refusal.PlanChanged))",
     "DocumentStageTest#aPlanWhoseTermsAreNotTheEnginesIsRefused"),
    ("accord manquant ignoré", "job/DocumentTask.kt",
     "            missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "            false -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "DocumentStageTest#aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns"),
    ("descripteur illisible pris pour une erreur interne", "job/DocumentTask.kt",
     "Outcome.Failed(Failure.InputUnavailable(work.request.input, InputProblem.READ_FAILED))",
     "Outcome.Failed(Failure.Internal)",
     "InputsTest#anInputThatDoesNotReadIsUnavailable"),
    ("scratch gardé à la fin de l'étape", "service/RunningJob.kt",
     "        if (resolvedWorkspace.isInitialized()) workspace.clearScratch()",
     "        resolvedWorkspace.isInitialized()",
     "DocumentStageTest#eachStageEmptiesTheScratchOfItsWorkspaceWhateverItsEnd"),
    ("scratch vidé sur une valeur seulement", "service/RunningJob.kt",
     "        if (resolvedWorkspace.isInitialized()) workspace.clearScratch()",
     "        if (resolvedWorkspace.isInitialized() && end is JobEnd.Done) workspace.clearScratch()",
     "DocumentStageTest#eachStageEmptiesTheScratchOfItsWorkspaceWhateverItsEnd"),
    ("accord perdu à la frontière", "client/EngineJobs.kt",
     "JobStage.Run(plan.seen, plan.fingerprint, plan.consented)",
     "JobStage.Run(plan.seen, plan.fingerprint, emptySet())",
     "DocumentStageTest#aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns"),
    ("termes vus perdus à la frontière", "client/EngineJobs.kt",
     "JobStage.Run(plan.seen, plan.fingerprint, plan.consented)",
     "JobStage.Run(com.pdftech.pdf_tech.engine.contract.PlanTerms(), plan.fingerprint, plan.consented)",
     "DocumentStageTest#aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns"),
    ("empreinte perdue à la frontière", "client/EngineJobs.kt",
     "JobStage.Run(plan.seen, plan.fingerprint, plan.consented)",
     "JobStage.Run(plan.seen, plan.fingerprint.copy(size = plan.fingerprint.size + 1), plan.consented)",
     "DocumentStageTest#aDocumentThatChangedSinceItsPlanIsWrittenAsItWasJudged"),
    ("plan accepté rejoué par le client", "client/EngineJobs.kt",
     "        plan.claim()",
     "        plan.seen",
     "anAcceptedPlanRunsOnce"),
    ("plan accepté réutilisable", "contract/Plan.kt",
     '        check(used.compareAndSet(false, true)) { "un plan accepté ne s\'exécute qu\'une fois" }',
     "        used.set(true)",
     "PlanTest"),
    ("accord partagé avec l'écran", "contract/Plan.kt",
     "AcceptedPlan(request, terms, fingerprint, consented.toSet())",
     "AcceptedPlan(request, terms, fingerprint, consented)",
     "PlanTest"),
    ("espace de travail créé par le moteur", "write/Workspace.kt",
     '        check(directory.isDirectory) { "espace de travail absent" }',
     "        directory.mkdirs()",
     "WorkspaceTest"),
    ("espace de travail créé par le moteur, à la frontière", "write/Workspace.kt",
     '        check(directory.isDirectory) { "espace de travail absent" }',
     "        directory.mkdirs()",
     "DocumentStageTest#aRequestWhoseWorkspaceTheAppDidNotCreateIsAProgrammingError"),
    ("entrée ouverte avant l'espace", "job/DocumentTask.kt",
     "        val workspace = scope.workspace" + NL
     + "        return scope.openInput(work.request.input).use { input ->"
     " InputCopy.copy(input, workspace, scope::checkpoint) }",
     "        return scope.openInput(work.request.input).use { input ->"
     " InputCopy.copy(input, scope.workspace, scope::checkpoint) }",
     "DocumentStageTest#aRequestWhoseWorkspaceTheAppDidNotCreateIsAProgrammingError"),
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
     "        val memory = scope.workspace.memory()",
     "        val memory = com.pdftech.pdf_tech.engine.document.PdfMemory(scope.workspace.directory, Long.MAX_VALUE, 0)",
     "DocumentStageTest#anOpenDocumentSpillsIntoTheScratchOfItsRequest"),
    ("débordement à la racine de l'espace", "write/Workspace.kt",
     "    fun memory(): PdfMemory = PdfMemory(scratch, space.allocatableBytes(directory), mainMemoryBytes)",
     "    fun memory(): PdfMemory = PdfMemory(directory, space.allocatableBytes(directory), mainMemoryBytes)",
     "DocumentStageTest#anOpenDocumentSpillsIntoTheScratchOfItsRequest"),
    ("mémoire des espaces ignorée", "write/Workspace.kt",
     "Workspace(File(root, ref.name), space, mainMemoryBytes)",
     "Workspace(File(root, ref.name), space, PdfMemory.MAIN_MEMORY_BYTES)",
     "DocumentStageTest#anOpenDocumentSpillsIntoTheScratchOfItsRequest"),
    # La relecture adverse de la partie D (§17) : les sens que les premiers tests ne départageaient pas.
    ("plan accepté s'il a rétréci", "job/DocumentTask.kt",
     "            copy.fingerprint != fingerprint || allowed.terms != seen ->",
     "            copy.fingerprint != fingerprint || !(seen.consequences.containsAll(allowed.terms.consequences) &&"
     " seen.notices.containsAll(allowed.terms.notices)) ->",
     "DocumentStageTest#aPlanWhoseTermsAreNotTheEnginesIsRefused"),
    ("accord plus large que les termes refusé", "job/DocumentTask.kt",
     "            missing.isNotEmpty() -> Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "            missing.isNotEmpty() || consented != allowed.terms.consequences ->"
     " Outcome.Refused(listOf(Refusal.NeedsConsent(missing)))",
     "DocumentStageTest#aConsentLargerThanTheTermsIsEnough"),
    ("mode de la garde perdu, vers la réécriture", "job/DocumentTask.kt",
     "SavePlan.save(document, allowed, edit,",
     "SavePlan.save(document, allowed.copy(mode = com.pdftech.pdf_tech.engine.document.SaveMode.FULL), edit,",
     "DocumentStageTest#eachDocumentIsWrittenInTheModeTheGuardChose"),
    ("mode de la garde perdu, vers l'ajout", "job/DocumentTask.kt",
     "SavePlan.save(document, allowed, edit,",
     "SavePlan.save(document, allowed.copy(mode = com.pdftech.pdf_tech.engine.document.SaveMode.INCREMENTAL), edit,",
     "DocumentStageTest#eachDocumentIsWrittenInTheModeTheGuardChose"),
    # La copie de l'entrée (D-057) : `check` la fait et en prend l'empreinte ; `run` exécute cette copie-là.
    ("l'exécution relit l'entrée", "job/DocumentTask.kt",
     "val kept = InputCopy.reopen(scope.workspace, fingerprint, scope::checkpoint)",
     "val kept: CopiedInput? = null",
     "DocumentStageTest#aDocumentThatChangedSinceItsPlanIsWrittenAsItWasJudged"),
    ("copie rouverte prise pour celle du plan", "job/InputCopy.kt",
     "fingerprintOf(file, checkpoint)?.takeIf { it == expected }?.let { CopiedInput(it, file.channel) }",
     "fingerprintOf(file, checkpoint)?.let { CopiedInput(expected, file.channel) }",
     "DocumentStageTest#aCopyThatLostTheFingerprintOfItsPlanIsMadeAgain"),
    ("sorties d'un essai précédent gardées par run", "job/DocumentTask.kt",
     "            scope.workspace.clearOutputs()" + NL,
     "",
     "DocumentStageTest#aPlanRunAgainWritesItsOutputAfresh"),
    ("entrée gardée ouverte après la copie", "job/DocumentTask.kt",
     "scope.openInput(work.request.input).use { input ->",
     "scope.openInput(work.request.input).let { input ->",
     "InputsTest#theEngineClosesTheInputOnceItIsCopied"),
    ("fichier lu à la position du descripteur", "job/InputCopy.kt",
     "reading { Os.pread(descriptor, buffer, 0, buffer.size, size) }",
     "reading { Os.read(descriptor, buffer, 0, buffer.size) }",
     "InputsTest#aDescriptorAlreadyReadIsCopiedFromItsStart"),
    ("taille du fichier ignorée", "job/InputCopy.kt",
     '                if (size != status.st_size) throw InputReadException(IOException("taille changée pendant la copie"))'
     + NL,
     "",
     "InputsTest#aFileWhoseSizeIsNotWhatItHoldsIsUnavailable"),
    ("tube lu sans attente", "job/InputCopy.kt",
     "            while (reading { Os.poll(readable, POLL_MILLIS) } == 0) checkpoint()" + NL,
     "",
     "InputsTest#aStalledPipeIsCancelledAndTheEngineLivesOn"),
    ("erreur du fournisseur ignorée", "job/InputCopy.kt",
     "                reading { source.checkError() }",
     "                source.hashCode()",
     "InputsTest#aPipeClosedWithAnErrorIsUnavailable"),
    ("copie de l'entrée par un lien", "write/Workspace.kt",
     "        if (!input.isRealDirectory() && !input.mkdir())",
     "        if (!input.isDirectory && !input.mkdir())",
     "WorkspaceTest"),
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
     "FilterRecordingParser(source, password?.text.orEmpty(), streams, checkpoint)",
     'FilterRecordingParser(source, password?.text ?: "-", streams, checkpoint)',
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
     + "            val streams = WatchedScratch(memory).also { scratch = it }",
     "        val streams = WatchedScratch(memory).also { scratch = it }" + NL + "        try {" + NL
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
     "                DocumentFacts.read(document, password, bytes, checkpoint)" + NL
     + "            } catch (expected: IOException) {" + NL,
     "                DocumentFacts.read(document, password, bytes, checkpoint)" + NL
     + "            } catch (expected: IllegalStateException) {" + NL,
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
     "            val openedAsOwner = document.openedWithOwnerPassword",
     "            val openedAsOwner = false",
     "anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt"),
    ("mot de passe utilisateur de R2 à R4 perdu", "document/EncryptionFacts.kt",
     "            revision <= LAST_RC4_REVISION -> listOfNotNull(fromOwnerKey(ownerPassword))",
     '            revision <= LAST_RC4_REVISION -> listOf("", ownerPassword)',
     "anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt"),
    # Plus de 30 octets, le remplissage ne délimite plus le mot de passe : `limites/chiffre-utilisateur-long`.
    ("mot de passe utilisateur de plus de 30 octets pris pour certain", "document/EncryptionFacts.kt",
     ".takeIf { padded.size - password.size >= CERTAIN_PADDING_BYTES }",
     ".takeIf { padded.size >= password.size }",
     "anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt"),
    ("mot de passe utilisateur de plus de 30 octets pris pour certain, en JVM", "document/EncryptionFacts.kt",
     ".takeIf { padded.size - password.size >= CERTAIN_PADDING_BYTES }",
     ".takeIf { padded.size >= password.size }",
     "EncryptionFactsTest"),
    ("un seul octet de remplissage pris pour certain", "document/EncryptionFacts.kt",
     "        const val CERTAIN_PADDING_BYTES = 2",
     "        const val CERTAIN_PADDING_BYTES = 1",
     "EncryptionFactsTest"),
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

# La garde : l'oracle de P6 (106 cas, instrumenté) voit ce que les fichiers du corpus montrent, verdict entier ;
# GuardTest (JVM), ce qu'aucun ne combine (tous les refus d'un coup, un P hors norme, l'ordre des droits et des champs).
DOCUMENT += [Sabotage(*entry) for entry in [
    # Qui a ouvert, et ce qui se rechiffre à l'identique (D-057) : chacun vu sur le corpus, et en JVM.
    ("propriétaire reconnu à ses droits", "document/EncryptionFacts.kt",
     "get() = !currentAccessPermission.isReadOnly",
     "get() = currentAccessPermission.isOwnerPermission",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("propriétaire reconnu à ses droits, en JVM", "document/EncryptionFacts.kt",
     "get() = !currentAccessPermission.isReadOnly",
     "get() = currentAccessPermission.isOwnerPermission",
     "EncryptionFactsTest"),
    # L'épreuve du document d'essai. Que le propriétaire l'ouvre en propriétaire, aucun sabotage ne le montre :
    # sous PdfBox 2.0.27, l'épreuve de l'utilisateur l'implique (EncryptionFacts.kt, keptByPdfBox).
    ("rechiffrement jamais éprouvé", "document/EncryptionFacts.kt",
     "            return Reencryption(owner, user, userRights).takeIf { it.keptByPdfBox() }",
     "            return Reencryption(owner, user, userRights)",
     "anEncryptedFileOpenedByItsOwnerGivesEveryRightAndItsUserPasswordWhereTheNormKeepsIt"),
    ("rechiffrement jamais éprouvé, en JVM", "document/EncryptionFacts.kt",
     "            return Reencryption(owner, user, userRights).takeIf { it.keptByPdfBox() }",
     "            return Reencryption(owner, user, userRights)",
     "ReencryptionTest"),
    ("mot de passe que refuse SASLprep pris pour gardé", "document/EncryptionFacts.kt",
     "        val trial = encryptedTrial() ?: return false",
     "        val trial = encryptedTrial() ?: return true",
     "ReencryptionTest"),
    ("utilisateur qui ouvrirait en propriétaire accepté", "document/EncryptionFacts.kt",
     "        val userOpener = if (user == owner) Opener.OWNER else Opener.USER",
     "        val userOpener = openerOf(trial, user)",
     "ReencryptionTest"),
    ("sortie qui s'ouvrirait sans mot de passe acceptée", "document/EncryptionFacts.kt",
     '            (user.text.isEmpty() || openerOf(trial, Password("")) == null)',
     "            (user.text.isEmpty() || user.text.isNotEmpty())",
     "ReencryptionTest"),
    # Les encodages de R2 à R4 : ISO 8859-1 pour PdfBox, PDFDocEncoding pour la norme.
    ("encodages de R2 à R4 jamais comparés", "document/EncryptionFacts.kt",
     "private fun readAlikeInBothEncodings(password: Password): Boolean = password.text.all { char ->",
     "private fun readAlikeInBothEncodings(password: Password): Boolean = password.text.isNotEmpty() || "
     "password.text.all { char ->",
     "ReencryptionTest"),
    ("trait d'union conditionnel pris pour commun aux deux encodages", "document/EncryptionFacts.kt",
     "char in PRINTABLE_ASCII || (char in PRINTABLE_LATIN_1 && char != SOFT_HYPHEN)",
     "char in PRINTABLE_ASCII || char in PRINTABLE_LATIN_1",
     "ReencryptionTest"),
    ("espace insécable prise pour commune aux deux encodages", "document/EncryptionFacts.kt",
     "PRINTABLE_LATIN_1 = '\\u00A1'",
     "PRINTABLE_LATIN_1 = '\\u00A0'",
     "ReencryptionTest"),
]]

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
     "        if (!facts.structureSound && !facts.rewritable) add(facts.repairRefusal)",
     "        facts.structureSound.hashCode()",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    # Le motif dit ce qui y changerait quelque chose : un mot de passe qui manque, ou rien (D-057).
    ("deux mots de passe connus dits manquants", "document/Guard.kt",
     "            true -> Refusal.RepairCannotKeepPasswords",
     "            true -> Refusal.RepairNeedsBothPasswords",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("deux mots de passe connus dits manquants, en JVM", "document/Guard.kt",
     "            true -> Refusal.RepairCannotKeepPasswords",
     "            true -> Refusal.RepairNeedsBothPasswords",
     "GuardTest"),
    ("mot de passe manquant dit non gardé", "document/EncryptionFacts.kt",
     "    val passwordsNotKept: Boolean get() = userPassword != null && reencryption == null",
     "    val passwordsNotKept: Boolean get() = reencryption == null",
     "everyCaseOfP6GetsTheVerdictOfTheIndependentRule"),
    ("mot de passe manquant dit non gardé, en JVM", "document/EncryptionFacts.kt",
     "    val passwordsNotKept: Boolean get() = userPassword != null && reencryption == null",
     "    val passwordsNotKept: Boolean get() = reencryption == null",
     "GuardTest"),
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
     "flagOnly(after, it.flagged)",
     "flagOnly(after, it.keys)",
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
    ("empreinte des objets sans point d'annulation", "write/ChangeTracker.kt",
     "    fun digests(): Map<COSObjectKey, ByteArray> = graph.numbered.mapValues { (_, holder) ->" + NL +
     "        checkpoint()" + NL,
     "    fun digests(): Map<COSObjectKey, ByteArray> = graph.numbered.mapValues { (_, holder) ->" + NL,
     "ChangeTrackerTest"),
    # L'enregistrement selon la garde (D-057) : SavePlan exécute le mode, et rechiffre à l'identique.
    ("droits d'usage gardés à la réécriture", "write/SavePlan.kt",
     "        if (Consequence.UsageRightsLost in terms.consequences) removeUsageRights(document)",
     "        terms.hashCode()",
     "SavePlanTest"),
    ("droits d'usage toujours retirés", "write/SavePlan.kt",
     "        if (Consequence.UsageRightsLost in terms.consequences) removeUsageRights(document)",
     "        removeUsageRights(document)",
     "SavePlanTest"),
    ("/Perms vide gardé", "write/SavePlan.kt",
     "        if (permissions.size() == 0) catalog.removeItem(COSName.PERMS)",
     "        permissions.size()",
     "SavePlanTest"),
    ("ancien dictionnaire de chiffrement repris", "write/SavePlan.kt",
     "            document.setEncryptionDictionary(PDEncryption())" + NL,
     "",
     "SavePlanTest"),
    ("droits de l'utilisateur perdus au rechiffrement", "document/EncryptionFacts.kt",
     "StandardProtectionPolicy(owner.text, user.text, userRights.toAccessPermission())",
     "StandardProtectionPolicy(owner.text, user.text, com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission())",
     "SavePlanTest"),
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
     '        return PendingOutput(File(outputs, ".${file.name}$PART"), target, file, limitBytes)',
     "        return PendingOutput(target, target, file, limitBytes)",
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

PLACE = [Sabotage(*entry) for entry in [
    # Ce qui ne tiendra pas est refusé d'avance (R-20) : la copie, puis la sortie, à `check` et à `run`.
    ("copie faite sans sa place", "job/InputCopy.kt",
     "            if (missing > 0) return Copying.NoRoom(missing)",
     "            missing.hashCode()",
     "aCopyThatDoesNotFitIsRefusedAloneAndNothingIsCopied"),
    ("sortie non mesurée au plan", "job/DocumentTask.kt",
     "                notEnoughSpace(missing) ?: Outcome.Done(JudgedPlan(allowed.terms, copy.fingerprint))",
     "                notEnoughSpace(0 * missing) ?: Outcome.Done(JudgedPlan(allowed.terms, copy.fingerprint))",
     "anOutputThatDoesNotFitIsRefusedByThePlanWhichWritesOnlyTheCopy"),
    ("sortie non mesurée à l'exécution", "job/DocumentTask.kt",
     "                            val lacking = scope.workspace.makeRoom(bytes)",
     "                            val lacking = 0 * scope.workspace.makeRoom(bytes)",
     "anOutputThatNoLongerFitsAtTheRunIsRefusedBeforeTheToolRuns"),
    ("révision de l'outil non comptée", "job/DocumentTask.kt",
     "        SavePlan.outputBytes(opened, allowed.mode, copy.fingerprint.size, revision, scope::checkpoint)",
     "        SavePlan.outputBytes(opened, allowed.mode, copy.fingerprint.size, Revision(emptyList(), 0), scope::checkpoint)",
     "anOutputNoDiskCanHoldIsRefusedByThePlan"),
    ("place mesurée sans le disque", "write/Workspace.kt",
     "    fun missingBytes(bytes: Long): Long = (bytes - space.allocatableBytes(directory)).coerceAtLeast(0)",
     "    fun missingBytes(bytes: Long): Long = 0 * (bytes - space.allocatableBytes(directory)).coerceAtLeast(0)",
     "WorkspaceTest"),
    ("place jamais demandée à Android", "write/Workspace.kt",
     "            grant()" + NL,
     "",
     "WorkspaceTest"),
    ("refus d'Android pris pour un manque de place", "write/Workspace.kt",
     "            missingBytes(bytes).takeIf { it > 0 } ?: throw refused",
     "            missingBytes(bytes)",
     "WorkspaceTest"),
    ("place prise entre-temps prise pour une erreur", "write/Workspace.kt",
     "            missingBytes(bytes).takeIf { it > 0 } ?: throw refused",
     "            throw refused",
     "WorkspaceTest"),
    ("manque de place nul accepté", "contract/Outcome.kt",
     '            require(missingBytes > 0) { "une place manquante nulle" }',
     "            missingBytes.hashCode()",
     "RefusalTest"),
    # La sortie bornée (D-059) : ce que COSWriter écrira, sans l'écrire, et la sortie arrêtée à cette borne.
    ("entrée non comptée dans un ajout", "write/SavePlan.kt",
     "                inputBytes plusSaturated WrittenSize.ofRevision(document, graph, predicted, encrypts, checkpoint)",
     "                0L plusSaturated WrittenSize.ofRevision(document, graph, predicted, encrypts, checkpoint)",
     "SavePlanTest#an incremental save counts its input, the revision of what the tool announces and what it adds"),
    ("révision non comptée dans la borne", "write/SavePlan.kt",
     "        return existing plusSaturated revision.addedBytes",
     "        return existing",
     "SavePlanTest#a full save counts what the writer writes and the revision the tool announces"),
    ("réécriture d'un chiffré comptée en clair", "write/SavePlan.kt",
     "            SaveMode.FULL -> WrittenSize.ofFullSave(document, encrypts, checkpoint)",
     "            SaveMode.FULL -> WrittenSize.ofFullSave(document, false, checkpoint)",
     "SavePlanTest#a full save of an encrypted document counts an encrypted rewrite"),
    ("dictionnaires d'un tableau comptés en ligne", "write/WrittenSize.kt",
     "        if (value is COSDictionary && !value.isDirect) {",
     "        if (value is COSDictionary && !value.isDirect && value.size() < 0) {",
     "WrittenSizeTest#the dictionaries of an array are rewritten as objects"),
    ("références d'un chiffré écrites en ligne", "write/WrittenSize.kt",
     "    private val keepsReferences = existing != null || encrypts",
     "    private val keepsReferences = existing != null",
     "WrittenSizeTest#an encrypted rewrite keeps its references and counts its strings and streams encrypted"),
    ("chaîne chiffrée comptée en clair", "write/WrittenSize.kt",
     "        is COSString -> if (encrypts) 2 * (base.bytes.size + CIPHER_BYTES) + HEX_DELIMITER_BYTES else exact(base)",
     "        is COSString -> exact(base)",
     "WrittenSizeTest#an encrypted rewrite keeps its references and counts its strings and streams encrypted"),
    ("objet mis en file à chaque référence", "write/WrittenSize.kt",
     "        if (queued.add(base)) pending.addLast(base)",
     "        queued.add(base)" + NL + "        pending.addLast(base)",
     "WrittenSizeTest#each object is measured once, however many refer to it"),
    ("objet en ligne mesuré à chaque référence", "write/WrittenSize.kt",
     "        return inlined[target] ?: inline(target)",
     "        return inline(target)",
     "WrittenSizeTest#sharing that cascades is counted once per object and saturates"),
    ("somme qui déborde", "write/WrittenSize.kt",
     "    return if (this > Long.MAX_VALUE - other) Long.MAX_VALUE else this + other",
     "    return this + other",
     "WrittenSizeTest#sharing that cascades is counted once per object and saturates"),
    ("boucle d'objets en ligne suivie", "write/WrittenSize.kt",
     "        if (!inlining.add(target)) return REFERENCE_BYTES",
     "        inlining.add(target)",
     "WrittenSizeTest#a loop of objects written in line ends the count but not the rewrite"),
    ("borne sans point d'annulation", "write/WrittenSize.kt",
     "        checkpoint()" + NL,
     "",
     "WrittenSizeTest#the count reads the cancellation within a single large object"),
    ("sortie sans limite", "write/PendingOutput.kt",
     "            if (length > limitBytes - written) throw OutputOverrunException(limitBytes)",
     "            if (length < 0) throw OutputOverrunException(limitBytes)",
     "WorkspaceTest"),
    ("sortie de l'outil sans limite", "write/PendingOutput.kt",
     "            if (length > limitBytes - written) throw OutputOverrunException(limitBytes)",
     "            if (length < 0) throw OutputOverrunException(limitBytes)",
     "anOutputBeyondItsCountIsAnInternalFailureThatLeavesNoOutput"),
    ("sortie ouverte sans sa borne", "job/DocumentTask.kt",
     "        scope.workspace.newOutput(OUTPUT, bytes).use { output ->",
     "        scope.workspace.newOutput(OUTPUT, Long.MAX_VALUE).use { output ->",
     "anOutputBeyondItsCountIsAnInternalFailureThatLeavesNoOutput"),
    # Le débordement de PdfBox plafonné et surveillé (D-059) : jamais au-delà de la place, et tout manque relevé.
    ("débordement sans plafond", "write/Workspace.kt",
     "    fun memory(): PdfMemory = PdfMemory(scratch, space.allocatableBytes(directory), mainMemoryBytes)",
     "    fun memory(): PdfMemory = PdfMemory(scratch, Long.MAX_VALUE, mainMemoryBytes)",
     "WorkspaceTest"),
    ("ouverture qui entame la réserve d'Android", "write/Workspace.kt",
     "    fun memory(): PdfMemory = PdfMemory(scratch, space.allocatableBytes(directory), mainMemoryBytes)",
     "    fun memory(): PdfMemory = PdfMemory(scratch, Long.MAX_VALUE, mainMemoryBytes)",
     "anOpeningThatOverflowsBeyondTheRoomStopsAtItsCeiling"),
    ("aucune place lue comme sans plafond", "document/PdfMemory.kt",
     "            (mainMemoryBytes + overflowBytes.coerceAtMost(Long.MAX_VALUE - mainMemoryBytes)).coerceAtLeast(1)",
     "            (mainMemoryBytes + overflowBytes.coerceAtMost(Long.MAX_VALUE - mainMemoryBytes))",
     "WatchedScratchTest#with no room at all the first buffer is a full disk"),
    ("tampons non surveillés", "document/WatchedScratch.kt",
     "    override fun createBuffer(): RandomAccess = Buffer(watching { super.createBuffer() }, this)",
     "    override fun createBuffer(): RandomAccess = watching { super.createBuffer() }",
     "WatchedScratchTest#a buffer that outgrows the ceiling is a full disk, and stays noted once the error is swallowed"),
    ("plafond atteint pris pour une erreur", "document/WatchedScratch.kt",
     "        if (!failure.meansDiskFull() && failure.message != SCRATCH_FULL) throw failure",
     "        if (!failure.meansDiskFull()) throw failure",
     "WatchedScratchTest#a buffer that outgrows the ceiling is a full disk, and stays noted once the error is swallowed"),
    ("disque plein de l'analyse pris pour un refus", "document/WatchedScratch.kt",
     "        if (!failure.meansDiskFull() && failure.message != SCRATCH_FULL) throw failure",
     "        if (failure.message != SCRATCH_FULL) throw failure",
     "DocumentOpenerTest#aDiskThatFillsDuringTheAnalysisIsAFullDiskNeverARefusal"),
    ("manque de place oublié", "document/WatchedScratch.kt",
     "        if (shortage == null) shortage = failure",
     "        if (shortage == null) failure.hashCode()",
     "WatchedScratchTest#a buffer that outgrows the ceiling is a full disk, and stays noted once the error is swallowed"),
    ("manque de place avalé à l'ouverture", "document/DocumentOpener.kt",
     "            streams.checkRoom()" + NL,
     "",
     "DocumentOpenerTest#aDocumentThatOutgrowsItsCeilingIsAFullDiskNeverARefusalNorAnOpenedDocument"),
    ("manque de place avalé à l'enregistrement", "write/SavePlan.kt",
     "        opened.checkRoom()" + NL,
     "",
     "SavePlanTest#a lack of room swallowed during the modification is a full disk"),
    # Android qui ne donne pas la place annoncée : un disque plein (D-059), pour libérer comme pour réserver.
    ("refus de libérer pris pour une erreur", "write/DiskSpace.kt",
     "            throw DiskFullException(refused)",
     "            throw refused",
     "AndroidDiskSpaceTest#roomAndroidDoesNotFreeIsAFullDisk"),
    ("refus de réserver pris pour une erreur", "write/DiskSpace.kt",
     "            throw if (failure.causes().none { it is ErrnoException }) DiskFullException(failure) else failure",
     "            throw failure",
     "AndroidDiskSpaceTest#roomAndroidDoesNotReserveIsAFullDiskAndTheFileStaysEmpty"),
    # La copie d'un plan plus récent reprend la place de la précédente ; les espaces vivent hors du cache (D-058).
    ("copie précédente gardée", "job/InputCopy.kt",
     "        copy.delete()" + NL,
     "",
     "InputCopyTest#aNewCopyTakesTheRoomOfTheCopyItReplaces"),
    ("espaces dans le cache", "write/Workspace.kt",
     '        fun rootIn(context: Context): File = File(context.noBackupFilesDir, "work")',
     '        fun rootIn(context: Context): File = File(context.cacheDir, "work")',
     "AndroidDiskSpaceTest#theWorkspacesLiveOutsideTheCacheAndroidEmpties"),
    # Le disque plein en cours de route est l'échec StorageFull (§7), reconnu à l'errno ou constaté par le moteur.
    ("disque plein pris pour une erreur interne", "service/ToolLane.kt",
     "        JobEnd.Failed(if (failure.meansDiskFull()) Failure.StorageFull else Failure.Internal)",
     '        JobEnd.Failed(if (failure.message == "disque plein") Failure.StorageFull else Failure.Internal)',
     "aDiskFullErrorIsAFailureThatLeavesNoOutput"),
    ("cause directe seule lue", "document/DiskFull.kt",
     "internal fun Throwable.meansDiskFull(): Boolean = causes().any { cause ->",
     "internal fun Throwable.meansDiskFull(): Boolean = listOfNotNull(this, cause).any { cause ->",
     "DiskFullTest#theErrnoOfAFullDiskAnywhereInTheChainMeansTheDiskIsFull"),
    ("quota plein oublié", "document/DiskFull.kt",
     "(cause.errno == OsConstants.ENOSPC || cause.errno == OsConstants.EDQUOT)",
     "(cause.errno == OsConstants.ENOSPC)",
     "DiskFullTest#theErrnoOfAFullDiskAnywhereInTheChainMeansTheDiskIsFull"),
    ("chaîne qui boucle suivie", "document/DiskFull.kt",
     "    return generateSequence(this) { it.cause }.takeWhile(seen::add)",
     "    return generateSequence(this) { it.cause }.takeWhile { seen.add(it) || true }",
     "DiskFullTest#aChainOfCausesThatLoopsIsReadOnce"),
]]

PIVOTER = [Sabotage(*entry) for entry in [
    # Décision 1 : ce que PdfBox n'a pas lu, ou ce que sa réparation retire, fait échouer l'analyse.
    ("objet non lu jamais cherché", "document/DocumentOpener.kt",
     "        val unread = UnreadObjects.anyUnder(loaded, document.xrefTable, checkpoint)",
     "        val unread = false",
     "aPageWhoseResourcesPdfBoxCouldNotDecodeIsUnreadable"),
    ("pages retirées par la réparation non comptées", "document/DocumentOpener.kt",
     "        val dropped = root != null && PageTree.of(root, checkpoint).slots.size != before",
     "        val dropped = root == null && before != null",
     "aRepairThatDropsAPageWrittenInLineIsUnreadable"),
    ("perte vue sans refus", "document/DocumentOpener.kt",
     "        if (unread || dropped) throw IOException(",
     "        if ((unread || dropped) && root == null) throw IOException(",
     "aPageWhoseResourcesPdfBoxCouldNotDecodeIsUnreadable"),
    ("tout le dépôt d'objets parcouru", "document/DocumentOpener.kt",
     "        val loaded = listOf(COSName.ROOT, COSName.INFO, COSName.ENCRYPT).map(trailer::getItem)",
     "        val loaded = listOf(COSName.ROOT, COSName.INFO, COSName.ENCRYPT).map(trailer::getItem) + document.objects",
     "anUnreadObjectThatOnlyAnOrphanDesignatesLosesNothing"),
    ("objet vide pris pour un objet non lu", "document/UnreadObjects.kt",
     "                    item.`object` == null && inObjectStream(item, xref) -> return true",
     "                    item.`object` == null -> return true",
     "anEmptyObjectIsNullForEveryReaderAndOpens"),
    ("objet vide pris pour un objet non lu, en JVM", "document/UnreadObjects.kt",
     "                    item.`object` == null && inObjectStream(item, xref) -> return true",
     "                    item.`object` == null -> return true",
     "UnreadObjectsTest"),
    ("référence reparcourue", "document/UnreadObjects.kt",
     "                    !seen.add(item) -> Unit",
     "                    seen.add(item) && seen.isEmpty() -> Unit",
     "UnreadObjectsTest"),
    ("dictionnaire d'un flux non parcouru", "document/UnreadObjects.kt",
     "                is COSDictionary -> item.values.forEach { pending.addContainer(it) }",
     "                is COSDictionary -> if (item !is com.tom_roush.pdfbox.cos.COSStream) "
     "item.values.forEach { pending.addContainer(it) }",
     "UnreadObjectsTest"),
    ("tableau non parcouru", "document/UnreadObjects.kt",
     "                is COSArray -> item.forEach { pending.addContainer(it) }",
     "                is COSArray -> Unit",
     "UnreadObjectsTest"),
    ("racines suivantes oubliées", "document/UnreadObjects.kt",
     "        roots.forEach { pending.addContainer(it) }",
     "        pending.addContainer(roots.first())",
     "UnreadObjectsTest"),
    ("parcours des objets sans point d'annulation", "document/UnreadObjects.kt",
     "            checkpoint()" + NL + "            when (val item = pending.removeLast()) {",
     "            when (val item = pending.removeLast()) {",
     "UnreadObjectsTest"),
    # Décision 5 : les pages comme PdfRenderer les lit.
    ("nœud reparcouru", "document/PageTree.kt",
     "                    visited.add(child) -> pending.pushAll(kids)",
     "                    else -> pending.pushAll(kids)",
     "PageTreeTest"),
    ("racine laissée hors des nœuds vus", "document/PageTree.kt",
     "val visited = identitySet<COSDictionary>().apply { add(root) }",
     "val visited = identitySet<COSDictionary>()",
     "PageTreeTest"),
    ("page exigée de type /Page", "document/PageTree.kt",
     "                    kids == null -> slots += child",
     "                    kids == null -> if (child.getCOSName(COSName.TYPE) == COSName.PAGE) slots += child",
     "PageTreeTest"),
    ("page désignée deux fois comptée une fois", "document/PageTree.kt",
     "                    kids == null -> slots += child",
     "                    kids == null -> if (slots.none { it === child }) slots += child",
     "PageTreeTest"),
    ("pages distinctes non tirées des places", "document/PageTree.kt",
     "    val pages: List<COSDictionary> = identitySet<COSDictionary>().let { seen -> slots.filter(seen::add) }",
     "    val pages: List<COSDictionary> = slots",
     "PageTreeTest"),
    ("enfants lus à rebours", "document/PageTree.kt",
     "for (index in kids.size() - 1 downTo 0)",
     "for (index in 0 until kids.size())",
     "PageTreeTest"),
    ("parcours des pages sans point d'annulation", "document/PageTree.kt",
     "                checkpoint()" + NL + "                val child",
     "                val child",
     "PageTreeTest"),
    ("pages des faits lues au /Count", "document/DocumentFacts.kt",
     "                pages = PageTree.of(document.documentCatalog.cosObject, checkpoint).slots.size,",
     "                pages = document.numberOfPages,",
     "DocumentFactsTest"),
    # Décision 2 : l'ajout incrémental ne rend jamais une sortie vide.
    ("révision absente laissée passer", "write/IncrementalWriter.kt",
     "        check(counted.count > original.length()) {",
     "        check(counted.count >= 0L) {",
     "IncrementalWriterTest"),
    ("octets écrits d'un coup non comptés", "write/IncrementalWriter.kt",
     "            count += length",
     "            count += 0",
     "IncrementalWriterTest"),
    # Décision 6 : Pivoter, la rotation lue comme PDFium, et l'outil.
    ("rotation lue comme PdfBox", "pages/DisplayedRotation.kt",
     "        val quarters = degrees(found(page)) / QUARTER_TURN % QUARTERS",
     "        val quarters = if (degrees(found(page)) % QUARTER_TURN == 0) degrees(found(page)) / QUARTER_TURN % QUARTERS else 0",
     "RotationOracleTest#theRotationReadIsTheOnePdfRendererDisplays"),
    ("rotation lue comme PdfBox, en JVM", "pages/DisplayedRotation.kt",
     "        val quarters = degrees(found(page)) / QUARTER_TURN % QUARTERS",
     "        val quarters = if (degrees(found(page)) % QUARTER_TURN == 0) degrees(found(page)) / QUARTER_TURN % QUARTERS else 0",
     "DisplayedRotationTest"),
    ("division arrondie vers le bas", "pages/DisplayedRotation.kt",
     "        val quarters = degrees(found(page)) / QUARTER_TURN % QUARTERS",
     "        val quarters = Math.floorDiv(degrees(found(page)), QUARTER_TURN) % QUARTERS",
     "DisplayedRotationTest"),
    ("réel arrondi au plus proche", "pages/DisplayedRotation.kt",
     "        is COSFloat -> value.floatValue().toInt()",
     "        is COSFloat -> Math.round(value.floatValue())",
     "DisplayedRotationTest"),
    ("entier non saturé", "pages/DisplayedRotation.kt",
     "        is COSInteger -> value.longValue().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()",
     "        is COSInteger -> value.longValue().toInt()",
     "DisplayedRotationTest"),
    ("aucune remontée", "pages/DisplayedRotation.kt",
     "            node = node.getDictionaryObject(COSName.PARENT) as? COSDictionary",
     "            node = null",
     "RotationOracleTest#theRotationReadIsTheOnePdfRendererDisplays"),
    ("remontée par-delà ce qui n'est pas un nombre", "pages/DisplayedRotation.kt",
     "            if (item != null && !pointsToNothing(item)) return if (item is COSObject) item.`object` else item",
     "            if (item != null && !pointsToNothing(item) && (if (item is COSObject) item.`object` else item) is com.tom_roush.pdfbox.cos.COSNumber) return if (item is COSObject) item.`object` else item",
     "RotationOracleTest#theRotationReadIsTheOnePdfRendererDisplays"),
    ("référence vers rien prise pour un nombre nul", "pages/DisplayedRotation.kt",
     "        return target == null || target is COSNull && COSObjectKey(item) !in declared",
     "        return target == null && item.isDirect",
     "RotationOracleTest#theRotationReadIsTheOnePdfRendererDisplays"),
    ("objet déclaré null pris pour rien", "pages/DisplayedRotation.kt",
     "        return target == null || target is COSNull && COSObjectKey(item) !in declared",
     "        return target == null || target is COSNull",
     "RotationOracleTest#theRotationReadIsTheOnePdfRendererDisplays"),
    ("objet déclaré null pris pour rien, en JVM", "pages/DisplayedRotation.kt",
     "        return target == null || target is COSNull && COSObjectKey(item) !in declared",
     "        return target == null || target is COSNull",
     "DisplayedRotationTest"),
    ("rotation demandée remplaçant l'affichée", "pages/Rotate.kt",
     "            Math.floorMod(displayed.of(page) + rotation.degrees, FULL_TURN)",
     "            Math.floorMod(0 * displayed.of(page) + rotation.degrees, FULL_TURN)",
     "RotationOracleTest#eachPageTurnsOnScreenByTheRotationRequested"),
    ("rotation lue après l'écriture des précédentes", "pages/Rotate.kt",
     "            page.setInt(COSName.ROTATE, turned[index])",
     "            page.setInt(COSName.ROTATE, Math.floorMod(displayed.of(page) + rotation.degrees, FULL_TURN))",
     "RotateTest#every rotation is read before any is written"),
    ("page désignée deux fois annoncée deux fois", "pages/Rotate.kt",
     "        PageTree.of(document.documentCatalog.cosObject, checkpoint).pages",
     "        PageTree.of(document.documentCatalog.cosObject, checkpoint).slots",
     "RotateTest#its revision announces each distinct page, and 32 bytes for each"),
    ("rotation écrite sur le parent", "pages/Rotate.kt",
     "            page.setInt(COSName.ROTATE, turned[index])",
     "            (page.getDictionaryObject(COSName.PARENT) as? COSDictionary ?: page).setInt(COSName.ROTATE, turned[index])",
     "RotateTest#an inherited rotation becomes the page's own, and its ancestors do not change"),
    ("progression absente", "pages/Rotate.kt",
     "            scope.progress(index + 1, pages.size)" + NL,
     "",
     "RotateTest#it reports its progress page by page, to a fixed total"),
    ("lecture des rotations sans point d'annulation", "pages/Rotate.kt",
     "        val turned = pages.map { page ->" + NL + "            scope.checkpoint()" + NL,
     "        val turned = pages.map { page ->" + NL,
     "RotateTest#a cancellation stops it at the next page"),
    ("écriture des rotations sans point d'annulation", "pages/Rotate.kt",
     "        pages.forEachIndexed { index, page ->" + NL + "            scope.checkpoint()" + NL,
     "        pages.forEachIndexed { index, page ->" + NL,
     "RotateTest#a cancellation stops it at the next page"),
    ("révision sans ce que /Rotate ajoute", "pages/Rotate.kt",
     "        return Revision(pages, ROTATE_BYTES * pages.size)",
     "        return Revision(pages, 0)",
     "RotateTest#its revision announces each distinct page, and 32 bytes for each"),
    # Décision 7 : la révision bornée. Ce qui a une clé, les porteurs, la règle servie deux fois, la borne.
    ("nombre pris pour un objet à clé", "write/ObjectGraph.kt",
     "                if (key in declared && target !is COSNumber) keyed += target",
     "                if (key in declared) keyed += target",
     "ObjectGraphTest"),
    ("nombre pris pour un objet à clé, à l'écrit", "write/ObjectGraph.kt",
     "                if (key in declared && target !is COSNumber) keyed += target",
     "                if (key in declared) keyed += target",
     "RevisionSizeTest#references to numbers are written as new objects"),
    ("objet non déclaré pris pour un objet à clé", "write/ObjectGraph.kt",
     "                if (key in declared && target !is COSNumber) keyed += target",
     "                if (target !is COSNumber) keyed += target",
     "ObjectGraphTest"),
    ("porteur réduit à l'objet annoncé numéroté", "write/ObjectGraph.kt",
     "                if (container in touched) carriers += owner",
     "                if (container === target && container in touched) carriers += owner",
     "ObjectGraphTest"),
    ("porteur réduit à l'objet annoncé numéroté, à l'enregistrement", "write/ObjectGraph.kt",
     "                if (container in touched) carriers += owner",
     "                if (container === target && container in touched) carriers += owner",
     "RevisionSizeTest#pages written in line in their parent make it written, with each page as a new object"),
    ("tableau numéroté posé directement pris pour une fin de forme", "write/ObjectGraph.kt",
     "                value is COSDictionary && keyOf.containsKey(value) -> Unit",
     "                keyOf.containsKey(value) -> Unit",
     "ObjectGraphTest"),
    ("dictionnaire numéroté posé directement pris dans la forme", "write/ObjectGraph.kt",
     "                value is COSDictionary && keyOf.containsKey(value) -> Unit" + NL,
     "",
     "ObjectGraphTest"),
    ("lien noté vers un dictionnaire", "write/ObjectGraph.kt",
     "            if (target != null && target !is COSDictionary) {",
     "            if (target != null) {",
     "ObjectGraphTest"),
    ("forme reparcourue", "write/ObjectGraph.kt",
     "                if (!seen.add(container)) continue",
     "                seen.add(container)",
     "ObjectGraphTest"),
    ("chemin remonté d'un pas seulement", "write/ObjectGraph.kt",
     "                    between += parent" + NL + "                    pending += parent",
     "                    between += parent",
     "ObjectGraphTest"),
    ("parcours des formes sans point d'annulation", "write/ObjectGraph.kt",
     "            checkpoint()" + NL + "            val seen",
     "            val seen",
     "ObjectGraphTest"),
    ("valeurs des formes sans point d'annulation", "write/ObjectGraph.kt",
     "            checkpoint()" + NL + "            when {",
     "            when {",
     "ObjectGraphTest"),
    ("prévision sans les porteurs", "write/ChangeTracker.kt",
     "        fun predicted(graph: ObjectGraph): Changes = carried(graph, graph.carriers)",
     "        fun predicted(graph: ObjectGraph): Changes = carried(graph, emptySet())",
     "ChangeTrackerTest"),
    ("dictionnaires qui désignent un objet marqué non passés", "write/ChangeTracker.kt",
     "                    dictionaries += path.dictionaries" + NL,
     "",
     "ChangeTrackerTest"),
    ("couverture sans les objets marqués", "write/ChangeTracker.kt",
     "        dictionaries.containsAll(other.dictionaries) && flagged.containsAll(other.flagged)",
     "        dictionaries.containsAll(other.dictionaries)",
     "ChangeTrackerTest"),
    ("couverture sans les dictionnaires passés", "write/ChangeTracker.kt",
     "        dictionaries.containsAll(other.dictionaries) && flagged.containsAll(other.flagged)",
     "        flagged.containsAll(other.flagged)",
     "ChangeTrackerTest"),
    ("changement hors annonce écrit", "write/SavePlan.kt",
     "        check(predicted.covers(changes)) {",
     "        check(changes.keys.size >= 0 || predicted.covers(changes)) {",
     "SavePlanTest#an incremental save that changes what the tool did not announce is a programming error"),
    ("annonce de l'outil ignorée à l'enregistrement", "write/SavePlan.kt",
     "        val before = ObjectGraph.of(document.document, edit.revision.touched, checkpoint)",
     "        val before = ObjectGraph.of(document.document, emptyList(), checkpoint)",
     "SavePlanTest"),
    ("révision comptée sans ce qu'elle fait écrire", "write/SavePlan.kt",
     "                inputBytes plusSaturated WrittenSize.ofRevision(document, graph, predicted, encrypts, checkpoint)",
     "                inputBytes",
     "RevisionSizeTest#a revision of a file with a classic table"),
    ("objet marqué non écrit", "write/WrittenSize.kt",
     "        return !kept.graph.hasKey(target) || (key != null && key in kept.flagged)",
     "        return !kept.graph.hasKey(target)",
     "RevisionSizeTest#a numbered array that changes is written with the page that designates it"),
    ("objet à clé réécrit en révision", "write/WrittenSize.kt",
     "        return !kept.graph.hasKey(target) || (key != null && key in kept.flagged)",
     "        return kept.flagged.size >= 0 || key != null",
     "RevisionSizeTest#what a revision keeps is not counted"),
    ("racines du trailer comptées sans être écrites", "write/WrittenSize.kt",
     "            val roots = carried.dictionaries.toList() + ROOTS.mapNotNull(trailer::getCOSDictionary).filter(size::writes)",
     "            val roots = carried.dictionaries.toList() + ROOTS.mapNotNull(trailer::getCOSDictionary)",
     "RevisionSizeTest#what a revision keeps is not counted"),
    ("une seule table pour un fichier hybride", "write/WrittenSize.kt",
     "            val tables = if (trailer.getLong(COSName.XREF_STM) == -1L) 1 else 2",
     "            val tables = 1",
     "RevisionSizeTest#a revision of a hybrid file writes both tables, and its long identifier twice"),
    ("trailer compté une seule fois", "write/WrittenSize.kt",
     "            return (1..tables).fold(body) { total, _ -> total plusSaturated table }",
     "            return body plusSaturated table",
     "RevisionSizeTest#a revision of a hybrid file writes both tables, and its long identifier twice"),
    ("références suivies en révision", "write/WrittenSize.kt",
     "    private val keepsReferences = existing != null || encrypts",
     "    private val keepsReferences = encrypts",
     "RevisionSizeTest#references to numbers are written as new objects"),
    ("flux chiffré compté sans AES", "write/WrittenSize.kt",
     "    private val streamCipherBytes = if (encrypts) CIPHER_BYTES else 0L",
     "    private val streamCipherBytes = 0L",
     "RevisionSizeTest#a new stream in an encrypted revision counts what AES adds to it"),
    ("chaîne d'une révision chiffrée comptée en clair", "write/WrittenSize.kt",
     "        is COSString -> if (encrypts) 2 * (base.bytes.size + CIPHER_BYTES) + HEX_DELIMITER_BYTES else exact(base)",
     "        is COSString -> exact(base)",
     "RevisionSizeTest#a revision of an AES file writes its strings encrypted"),
    # Relecture de la décision 7 : un flux plus long que son /Length, le /ID d'une révision, l'empreinte par ce qui
    # s'écrit, l'annulation dans un flux.
    ("flux compté par son /Length, à la réécriture complète", "write/WrittenSize.kt",
     "            dictionaryBytes(base) plusSaturated STREAM_BYTES plusSaturated rawBytes(base) plusSaturated streamCipherBytes",
     "            dictionaryBytes(base) plusSaturated STREAM_BYTES plusSaturated base.length plusSaturated streamCipherBytes",
     "LongerThanDeclaredTest#aFullRewriteCountsAllTheStreamHolds"),
    ("flux compté par son /Length, dans une révision", "write/WrittenSize.kt",
     "            dictionaryBytes(base) plusSaturated STREAM_BYTES plusSaturated rawBytes(base) plusSaturated streamCipherBytes",
     "            dictionaryBytes(base) plusSaturated STREAM_BYTES plusSaturated base.length plusSaturated streamCipherBytes",
     "LongerThanDeclaredTest#aRevisionThatRewritesTheStreamCountsAllItHolds"),
    ("taille négative saturée en silence", "write/WrittenSize.kt",
     "    require(this >= 0 && other >= 0)",
     "    require(true)",
     "WrittenSizeTest#a negative size is a programming error"),
    ("/ID d'une révision mesuré tel qu'il est", "write/WrittenSize.kt",
     "            val written = COSDictionary(trailer).apply { setItem(COSName.ID, IncrementalWriter.revisionId(document)) }",
     "            val written = trailer",
     "RevisionSizeTest#an identifier designated by a reference is counted as the revision writes it"),
    ("/ID laissé à PdfBox, référence lue", "write/IncrementalWriter.kt",
     "        if (first == null) trailer.removeItem(COSName.ID) else trailer.setItem(COSName.ID, pair(first, first))",
     "        if (first == null) trailer.removeItem(COSName.ID)",
     "IncrementalWriterTest#a first identifier designated by a reference that PdfBox read is kept"),
    ("/ID laissé à PdfBox, chiffré d'un seul élément", "write/IncrementalWriter.kt",
     "        if (first == null) trailer.removeItem(COSName.ID) else trailer.setItem(COSName.ID, pair(first, first))",
     "        if (first == null) trailer.removeItem(COSName.ID)",
     "IncrementalWriterTest#an encrypted file whose identifier holds a single string stays readable"),
    ("/ID sans cible laissé à PdfBox", "write/IncrementalWriter.kt",
     "        if (first == null) trailer.removeItem(COSName.ID) else trailer.setItem(COSName.ID, pair(first, first))",
     "        if (first != null) trailer.setItem(COSName.ID, pair(first, first))",
     "IncrementalWriterTest#a first identifier designated by a reference that PdfBox did not read is replaced"),
    ("premier élément de /ID non résolu", "write/IncrementalWriter.kt",
     "        val first = id?.takeIf { it.size() > 0 }?.getObject(0) as? COSString",
     "        val first = id?.takeIf { it.size() > 0 }?.get(0) as? COSString",
     "IncrementalWriterTest#a first identifier designated by a reference that PdfBox read is kept"),
    ("chiffré sans /ID traité en clair", "write/IncrementalWriter.kt",
     "        return first ?: COSString(ByteArray(0)).takeIf { document.isEncrypted }",
     "        return first",
     "IncrementalWriterTest#an encrypted file without an identifier stays readable"),
    ("en clair sans /ID, un premier élément vide", "write/IncrementalWriter.kt",
     "        return first ?: COSString(ByteArray(0)).takeIf { document.isEncrypted }",
     "        return first ?: COSString(ByteArray(0))",
     "IncrementalWriterTest#a plain file without an identifier receives a new one"),
    ("réel empreint par sa valeur", "write/WrittenLeaf.kt",
     "        is COSFloat -> leaf.writePDF(output)",
     "        is COSFloat -> output.write(leaf.floatValue().toString().toByteArray())",
     "ChangeTrackerTest#a real written differently is a change, even when it reads the same"),
    ("chaîne empreinte sans sa forme", "write/WrittenLeaf.kt",
     "        is COSString -> COSWriter.writeString(leaf, output)",
     "        is COSString -> output.write(leaf.bytes)",
     "ChangeTrackerTest#a string turned to hexadecimal is a change"),
    ("flux empreint sans point d'annulation", "write/ChangeTracker.kt",
     "                    checkpoint()" + NL + "                    content.update(buffer, 0, read)",
     "                    content.update(buffer, 0, read)",
     "ChangeTrackerTest#each piece of a stream it reads is a checkpoint"),
]]

SUITES = {
    "frontiere": ("FrontierTest", FRONTIER),
    "document": ("DocumentOpenerTest", DOCUMENT),
    "garde": ("GuardOracleTest", GARDE),
    "ecriture": ("ChangeTrackerTest", ECRITURE),
    "place": ("SpaceTest", PLACE),
    "pivoter": ("PdfBoxLossTest", PIVOTER),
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


def unplayable(sabotages: list[Sabotage], suite_class: str, copy: Path) -> list[str]:
    """Les sabotages que le code de [copy] ne permet plus de jouer : leur texte d'origine n'y est pas une seule fois, ou
    leur test n'existe pas. Vus avant toute compilation, plutôt qu'au milieu d'une suite d'une demi-heure."""
    problems = []
    for sabotage in sabotages:
        if (copy / SOURCES / sabotage.file).read_text(encoding="utf-8").count(sabotage.old) != 1:
            problems.append(f"{sabotage.name} : texte d'origine absent ou répété dans {sabotage.file}")
        test = Test.of(sabotage.test, suite_class)
        source_set = "androidTest" if test.where == INSTRUMENTED else "test"
        source = copy / "engine/src" / source_set / "java" / (test.cls.replace(".", "/") + ".kt")
        declared = rf"fun\s+`?{re.escape(test.method or '')}`?\s*\("
        if not source.exists() or (test.method and not re.search(declared, source.read_text(encoding="utf-8"))):
            problems.append(f"{sabotage.name} : test introuvable, {sabotage.test}")
    return problems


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
        problems = unplayable(sabotages, suite_class, copy)
        if problems:
            print(NL.join(problems) + NL + "le banc est à mettre à jour : rien n'est joué")
            return 1
        bench = Bench(serial, copy)
        failures = 0
        for sabotage in sabotages:
            path = copy / SOURCES / sabotage.file
            pristine = path.read_bytes().decode("utf-8")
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
