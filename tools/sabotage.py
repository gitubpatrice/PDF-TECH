#!/usr/bin/env python3
"""Banc de sabotage des gardes du moteur (docs/03-ARCHITECTURE.md §13, R-26 : chaque garde vue échouer).

Chaque garde d'une suite est retirée à son tour, dans une copie du commit courant (`git archive HEAD`) : le test qui
la couvre doit alors échouer. Sans sabotage, chacun de ces tests doit passer (témoins). Un sabotage « NON VU » veut
dire qu'un test vert ne prouve pas ce qu'il dit ; « NON JOUÉ », que le sabotage ne compile plus contre le code (ou que
l'émulateur n'a rien rendu) : c'est le banc qui est à corriger. Un test est instrumenté (joué sur l'émulateur) ou JVM
(les tests unitaires de `:engine`), selon sa classe (TESTS).

Suites :
  - `frontiere` : la frontière avec `:pdf` (§3 ; client, service, `FrontierTest`), dont les noms de PdfBox oubliés
    entre deux tâches (D-060, F4), les entrées et leur copie (`InputsTest`), l'étape sur un document, son plan et son
    exécution (D-056, D-057 ; `DocumentStageTest`) ;
  - `document` : l'ouverture unique et les faits (R-14, R-15, R-16 ; paquet `document`, `DocumentOpenerTest`), dont
    qui a ouvert un document chiffré, et ce qui se rechiffre (D-057 ; `EncryptionFactsTest`, `ReencryptionTest`), et
    le tas épuisé qui l'emporte sur ce que l'étape relève après lui (D-060, F1 à F4 ; `OpenedDocumentTest`), y compris
    sous la forme qu'Android lui donne dans `String.getBytes`, jamais pris pour un fichier mal formé (D-061, E5 ;
    `OutOfMemoryTest`) ;
  - `garde` : la garde des outils qui modifient un document (D-049, D-056 ; `Guard`, `GuardOracleTest`, `GuardTest`) ;
  - `ecriture` : les écrivains recopiés du prototype, l'enregistrement selon la garde et les sorties de l'espace
    (D-057 ; `ChangeTracker`, `FullWriter`, `IncrementalWriter`, `SavePlan`, `Workspace`, `PendingOutput`) ;
  - `place` : la place sur le téléphone (R-20, D-057 partie B, D-059 ; `NotEnoughSpace` avant la copie et avant la
    sortie, la borne de la sortie (`WrittenSize`) et sa limite à l'écriture, le débordement de PdfBox plafonné et
    surveillé, `StorageFull` reconnu à l'`errno` ou constaté par le moteur ; `SpaceTest`, `DiskFullTest`,
    `WrittenSizeTest`, `WatchedScratchTest`, `InputCopyTest`, `AndroidDiskSpaceTest`, et le lest de ces tests,
    `BallastTest`). Ses tests instrumentés lestent ou remplissent le disque : l'émulateur seulement, comme tout le
    banc ;
  - `pivoter` : la partie D de l'étape 2.4 (D-060) : ce que PdfBox perd à l'ouverture, refusé (`UnreadObjects`,
    une référence à une autre génération comprise, le contrôle de `checkPages` ; `PdfBoxLossTest`,
    `UnreadObjectsTest`), le parcours des pages de PdfRenderer (`PageTree`, la racine qui est sa propre page, les
    pages des faits ; `PageTreeTest`, `PageTreeOracleTest`, `DocumentFactsTest`), Pivoter et sa rotation lue comme
    PDFium (`DisplayedRotationTest`, `RotateTest`, `RotationOracleTest`, PdfRenderer pour oracle), l'ajout
    incrémental qui ne rend jamais une sortie vide et garde le premier élément de `/ID`
    (`IncrementalWriterTest`), et la révision bornée : ce qui a une clé, les porteurs de ce qu'un outil annonce, la
    prévision qui contient les changements, l'empreinte par ce qui s'écrit, la borne de la révision, un flux plus
    long que son `/Length` compté entier (`ObjectGraphTest`, `ChangeTrackerTest`, `SavePlanTest`,
    `RevisionSizeTest`, `LongerThanDeclaredTest`) ;
  - `plafonds` : les plafonds typés de la partie D (D-060, décision 3) : la taille de l'entrée avant sa copie, seule
    et avant la place, un tube arrêté à son plafond (`InputCopyTest`, `SpaceTest`) ; ce que compte la structure de la
    copie avant PdfBox, à `check` comme à `run`, les entrées en usage comme PdfBox les lit, les `/N` des flux
    d'objets, le flux de références décodé (ses paramètres lus comme PdfBox, une borne pour toute la chaîne : D-060,
    F1 à F4), le chiffrement nommé dans la chaîne (`ObjectCountTest`, `LimitsTest`,
    `CeilingsTest`) ; les pages avec les refus de la garde, la révision seule avant la place (`CeilingsTest`,
    `SavePlanTest`) ;
  - `progression` : la progression en millièmes de l'étape (D-060, décision 8) : ses phases et leurs parts, rien qui
    recule, une estimation bornée à sa phase (`StepProgressTest`) ; le contrat d'une progression, tenu par la porte de
    la tâche et pour l'outil, la porte qui envoie à la fin de l'intervalle ce qu'elle a retenu, et rien après l'issue
    (`ProgressGateTest`, `FrontierTest`) ; ce que comptent la copie, la relecture, les
    empreintes et l'écriture, octets d'un ajout ou objets d'une réécriture (`InputCopyTest`, `SavePlanTest`,
    `FullWriterTest`) ; le total sur un `Done` (`FrontierTest`) ;
  - `service` : le service réel de `:pdf` et son répartiteur (D-060, décision 9) : la rotation de la demande, la
    modification que la garde juge, les plafonds du bloc de l'outil (`EngineServiceTest`, `ToolsTest`) ; la bombe du
    tas (D-061, E1, point 5) : un manque de mémoire dit pour ce qu'il est, `:pdf` arrêté par le client ;
  - `matrice` : la matrice corpus × Pivoter (D-061, E1 ; `PivoterMatrixTest`), un seul test qui doit voir chacun de
    ses jugements trompé : le mode et les termes que la garde choisit, l'ordre des refus, les dimensions des pages
    tournées, la progression totale, l'espace laissé propre et rien d'écrit hors de lui, cache compris, le manque de
    place jamais vert, le délai d'un cas dépassé (le cas suivant joué par un `:pdf` neuf). Une demi-heure environ.
  - `familles` : un cas par famille de Pivoter (D-061, E1 ; `PivoterFamiliesTest`) : par un tube, la même chose que
    par un fichier ; annulé par le binder du service dès son admission et dans chaque phase, une issue sous la
    seconde, le même `:pdf`, rien de laissé.
  - `coeur` : l'annulation au cœur de chaque phase (D-061, E1, point 4 ; `CancelledInEachPhaseTest`), la tâche dans
    le processus du test : sortie par l'annulation, ni `.part`, ni fichier de PdfBox, ni descripteur laissé ouvert,
    l'empreinte d'un gros flux annulée en son milieu.
  - `revision` : la révision et sa prévision sur tout le corpus (D-061, E1, point 7 ; `SaveSizeOnTheCorpusTest`),
    dans le processus du test : chaque enregistrement que l'oracle dit fait tient dans sa borne, et sa borne n'est
    pas démesurée, en complet comme en ajout ; chaque ajout passe par la prévision de Pivoter.
  - `lest` : le besoin en tas cherché par le lest (D-061, E3.3 ; `HeapNeedTest`), un outil de mesure des tests
    instrumentés : la dichotomie et ses pas, l'essai à vide, chaque fiche lue pour ce qu'elle dit, le lest tenu, la
    marge de deux. Quelques minutes.
  - `livraison` : la livraison de l'entrée et la relance de `:pdf` (D-061, E3.4) : le fournisseur du corpus poussé ne
    sert que lui, en lecture seule, le tube par un tube et chaque octet (`CorpusProviderTest`) ; à la mesure, chaque
    livraison d'un document donne au plan les termes de l'oracle et la même empreinte (`PartEMeasuresTest`), et un plan
    d'après l'arrêt vient d'un `:pdf` neuf (`RelaunchMeasuresTest`). Le corpus réel et le corpus de mesure poussés sur
    l'émulateur. Une demi-heure environ.
  - `sessions` : les sessions de la visionneuse (D-062, B ; `SessionTest`, `SessionSlotsTest`) : un rendu en vol à la
    fois, sous le verrou du processus ; la fermeture en barrière, qui attend le rendu en cours et rend la place à
    l'ouverture qui l'attendait ; la mort du client, l'abandon d'une ouverture et `:pdf` arrêté ; le rendu de la page
    comme PdfRenderer la dessine, sur fond blanc, une région à sa place.

Un test des mesures (`PartEMeasuresTest`, `RelaunchMeasuresTest`) se joue dans l'APK des mesures, non debuggable
(`-Ppdftech.mesures=true`), avec `-e mesures 1`. Une méthode nommée qui se saute (un corpus absent de l'émulateur) ne
dit rien : son sabotage est NON JOUÉ, son témoin ROUGE.

Un sabotage qui ne se voit que jusqu'à une version d'Android (une garde contre un défaut que les suivantes
corrigent, ou contre un défaut qu'elles introduisent, supposé partout) porte la plus haute API qui le montre
(`max_api`) : sur un émulateur plus récent, le banc le nomme sans le jouer ; il se joue sur l'API 26.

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
dans le code, son test présent) ; sinon il s'arrête sans rien jouer. `python3 tools/sabotage.py --jouable` fait cette
vérification pour toutes les suites, sur l'arbre de travail, en quelques secondes et sans émulateur : la CI la passe à
chaque poussée, pour qu'un sabotage que le code a laissé derrière lui se voie tout de suite, et non au prochain banc.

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
# Les outils de mesure de la partie E (D-061, E3) vivent avec les tests instrumentés : certains se sabotent aussi.
TEST_SOURCES = "engine/src/androidTest/java/com/pdftech/pdf_tech/engine"
APK = "engine/build/outputs/apk/androidTest/debug/engine-debug-androidTest.apk"
JVM_RESULTS = "engine/build/test-results/testDebugUnitTest"
NL = chr(10)
INSTRUMENTED, JVM = "instrumenté", "JVM"
# Un test des mesures (D-061, E3) : instrumenté, mais dans l'APK des mesures, non debuggable (`-Ppdftech.mesures=true`),
# et sur demande (`-e mesures 1`) ; sans quoi il se saute, et un sabotage paraîtrait vu par un test qui n'a pas tourné.
MEASURED = "mesuré"

# Chaque classe de test que nomme un sabotage, sous PACKAGE, et où elle tourne.
TESTS = {
    "FrontierTest": ("service.FrontierTest", INSTRUMENTED),
    "EngineProcessTest": ("service.EngineProcessTest", INSTRUMENTED),
    "DocumentStageTest": ("service.DocumentStageTest", INSTRUMENTED),
    "InputsTest": ("service.InputsTest", INSTRUMENTED),
    "DocumentOpenerTest": ("document.DocumentOpenerTest", INSTRUMENTED),
    "ChannelRandomAccessTest": ("document.ChannelRandomAccessTest", JVM),
    "ChannelBytesTest": ("document.ChannelBytesTest", JVM),
    "StructureCheckTest": ("document.StructureCheckTest", JVM),
    "ChannelReadsTest": ("document.ChannelReadsTest", JVM),
    "PasswordPaddingTest": ("document.PasswordPaddingTest", JVM),
    "OpeningRefusalTest": ("document.OpeningRefusalTest", JVM),
    "OpenedDocumentTest": ("document.OpenedDocumentTest", JVM),
    "OutOfMemoryTest": ("document.OutOfMemoryTest", JVM),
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
    "BallastTest": ("write.BallastTest", INSTRUMENTED),
    "PdfBoxLossTest": ("document.PdfBoxLossTest", INSTRUMENTED),
    "UnreadObjectsTest": ("document.UnreadObjectsTest", JVM),
    "PageTreeTest": ("document.PageTreeTest", JVM),
    "PageTreeOracleTest": ("document.PageTreeOracleTest", INSTRUMENTED),
    "DocumentFactsTest": ("document.DocumentFactsTest", JVM),
    "ObjectGraphTest": ("write.ObjectGraphTest", JVM),
    "RevisionSizeTest": ("write.RevisionSizeTest", JVM),
    "LongerThanDeclaredTest": ("write.LongerThanDeclaredTest", INSTRUMENTED),
    "DisplayedRotationTest": ("pages.DisplayedRotationTest", JVM),
    "RotateTest": ("pages.RotateTest", JVM),
    "RotationOracleTest": ("pages.RotationOracleTest", INSTRUMENTED),
    "CeilingsTest": ("service.CeilingsTest", INSTRUMENTED),
    "ObjectCountTest": ("document.ObjectCountTest", JVM),
    "LimitsTest": ("document.LimitsTest", JVM),
    "QuickDiskSpaceTest": ("write.QuickDiskSpaceTest", JVM),
    "SaturatingTest": ("document.SaturatingTest", JVM),
    "StepProgressTest": ("job.StepProgressTest", JVM),
    "ProgressGateTest": ("service.ProgressGateTest", JVM),
    "EngineServiceTest": ("service.EngineServiceTest", INSTRUMENTED),
    "ToolsTest": ("service.ToolsTest", JVM),
    "PivoterMatrixTest": ("service.PivoterMatrixTest", INSTRUMENTED),
    "PivoterFamiliesTest": ("service.PivoterFamiliesTest", INSTRUMENTED),
    "CancelledInEachPhaseTest": ("job.CancelledInEachPhaseTest", INSTRUMENTED),
    "SaveSizeOnTheCorpusTest": ("write.SaveSizeOnTheCorpusTest", INSTRUMENTED),
    "HeapNeedTest": ("measure.HeapNeedTest", INSTRUMENTED),
    "CorpusProviderTest": ("measure.CorpusProviderTest", INSTRUMENTED),
    "PartEMeasuresTest": ("measure.PartEMeasuresTest", MEASURED),
    "RelaunchMeasuresTest": ("service.RelaunchMeasuresTest", MEASURED),
    "SessionTest": ("service.SessionTest", INSTRUMENTED),
    "SessionSlotsTest": ("service.SessionSlotsTest", JVM),
}


class Sabotage(NamedTuple):
    name: str  # ce qui est retiré
    file: str  # sous `sources`
    old: str  # texte d'origine, présent une seule fois
    new: str  # texte saboté
    test: str  # « Classe#méthode » qui doit échouer ; une méthode seule est de la classe de la suite
    sources: str = SOURCES  # le code du moteur, ou celui de ses tests instrumentés (TEST_SOURCES)
    max_api: int = 0  # un défaut d'Android que les versions suivantes corrigent : la plus haute API qui le montre


def shown_on(sabotage: Sabotage, api: int) -> bool:
    """Le défaut que garde [sabotage] existe sous l'API [api] : sinon, son test passe sans rien prouver."""
    return sabotage.max_api == 0 or api <= sabotage.max_api


FRONTIER = [Sabotage(*entry) for entry in [
    # Le manque de mémoire qu'Android déguise dans `String.getBytes` (D-061, E5) : `OutOfMemory`, `:pdf` arrêté.
    ("tas déguisé pris pour une erreur interne", "service/Ends.kt",
     "    thrown.meansOutOfMemory() -> Failure.OutOfMemory" + NL,
     "",
     "aLackOfMemoryInTheFormAndroidGivesItSaysSoAndTheNextJobRunsInAFreshOne"),
    ("chien de garde muet", "client/Abandon.kt",
     "        if (reached == null) link.stop(StopCause.Watchdog)" + NL,
     "",
     "aCancelledJobThatNeverYieldsGetsTheEngineStopped"),
    ("tas épuisé d'une tâche annulée ignoré", "client/EngineJobs.kt",
     "                if (result.exhaustsEngine) link.stop(StopCause.Exhausted)",
     "                result.hashCode()",
     "aCancelledJobThatRunsOutOfMemoryGetsTheEngineStopped"),
    ("tas épuisé effacé par l'annulation", "service/ToolLane.kt",
     "        if (job.isCancelled && !end.exhaustsEngine) JobEnd.Cancelled else end",
     "        if (job.isCancelled) JobEnd.Cancelled else end",
     "aCancelledJobThatRunsOutOfMemoryGetsTheEngineStopped"),
    ("tas épuisé laissé vivant", "client/EngineJobs.kt",
     "                if (result.exhaustsEngine) link.stop(StopCause.Exhausted)",
     "                result.hashCode()",
     "anEngineOutOfMemorySaysSoAndTheNextJobRunsInAFreshOne"),
    # D-062, A : le processus et ses usagers. L'ancien lien délié avant la liaison du neuf garde de deux défauts
    # d'Android : le binder publié du processus arrêté, donné au lien neuf tant qu'un ancien tient le service (toutes
    # versions) ; le service retiré des services à démarrer par une déliaison tardive (Android 8 à 10 seulement).
    ("ancien lien gardé lié, binder de l'arrêté", "client/EngineProcess.kt",
     "        current?.let { if (it.usable) return it else it.close() }",
     "        current?.let { if (it.usable) return it }",
     "EngineProcessTest#aLinkAskedRightAfterAStopStartsAFreshEngineEachTime"),
    ("ancien lien gardé lié, service rayé", "client/EngineProcess.kt",
     "        current?.let { if (it.usable) return it else it.close() }",
     "        current?.let { if (it.usable) return it }",
     "EngineProcessTest#aLinkAskedFromTheDeathNoticeStartsAFreshEngineEachTime", SOURCES, 29),
    ("cause d'un arrêt perdue", "client/EngineConnection.kt",
     "        stopListeners.forEach { it(cause.get()) }",
     "        stopListeners.forEach { it(null) }",
     "EngineProcessTest#theFirstCauseOfAStopIsTheOneEveryUserHears"),
    ("cause perdue pour l'usager prévenu après la mort", "client/EngineConnection.kt",
     "        if (stopped) action(cause.get())",
     "        if (stopped) action(null)",
     "EngineProcessTest#theFirstCauseOfAStopIsTheOneEveryUserHears"),
    ("seconde cause qui écrase la première", "client/EngineConnection.kt",
     "        if (target == 0 || stopped || !this.cause.compareAndSet(null, cause)) return",
     "        this.cause.set(cause)" + NL + "        if (target == 0 || stopped) return",
     "EngineProcessTest#theFirstCauseOfAStopIsTheOneEveryUserHears"),
    ("dernier usager parti sans délier", "client/EngineProcess.kt",
     "        last?.close()" + NL,
     "",
     "aBinderBornOfARebindingSharesTheOneToolLane"),
    ("issue trop grosse perdue", "service/RunningJob.kt",
     "        if (!sent { listener.finished(JobResult(end)) } && listener.asBinder().isBinderAlive) {" + NL
     + "            sent { listener.finished(JobResult(JobEnd.Failed(Failure.Internal))) }" + NL
     + "        }",
     "        sent { listener.finished(JobResult(end)) }",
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
     "    fun submit(job: RunningJob) = EngineRuntime.toolThread.execute {",
     '    private val lane = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "pdf-tool") }' + NL + NL
     + "    fun submit(job: RunningJob) = lane.execute {",
     "aBinderBornOfARebindingSharesTheOneToolLane"),
    ("orphelin jamais arrêté", "service/EngineBinder.kt",
     "        stopAfterGrace { !job.finished }",
     "        job.hashCode()",
     "anEngineLeftWithAStuckJobByADeadAppStopsItself"),
    ("orphelin arrêté même fini", "service/EngineBinder.kt",
     "        stopAfterGrace { !job.finished }",
     "        stopAfterGrace { true }",
     "anEngineLeftWithACooperativeJobByADeadAppLivesOn"),
    ("orphelin jamais annulé", "service/EngineBinder.kt",
     "        job.cancel()" + NL + "        stopAfterGrace",
     "        stopAfterGrace",
     "anEngineLeftWithACooperativeJobByADeadAppLivesOn"),
    # D-061, E4, T1 : un `:pdf` épuisé ne commence plus rien, et s'arrête seul si le client ne le fait pas.
    ("voie épuisée qui commence la tâche suivante", "service/ToolLane.kt",
     "                EngineRuntime.isExhausted -> job.finish(JobEnd.Failed(Failure.EngineStopped))" + NL,
     "",
     "anExhaustedEngineStartsNothingMoreAndStopsItself"),
    ("moteur épuisé qui attend le client", "service/EngineBinder.kt",
     "onExhausted = { stopAfterGrace { true } }",
     "onExhausted = { }",
     "anExhaustedEngineStartsNothingMoreAndStopsItself"),
    # D-061, E4, T3 : un débordement de pile dans l'outil vient du document.
    ("débordement de pile de l'outil dit interne", "service/Ends.kt",
     "    ended(JobEnd.Refused(listOf(Refusal.Unreadable)))",
     "    ended(JobEnd.Failed(Failure.Internal))",
     "aStackOverflowInTheToolRefusesTheDocumentAndTheEngineLivesOn"),
    # D-061, E4, T2a : la tâche finie ou abandonnée annule l'ouverture en cours.
    ("ouverture d'entrée jamais annulée", "client/InputOpener.kt",
     "        cancellation.cancel()" + NL,
     "",
     "InputsTest#anOpeningThatWaitsIsCancelledWithItsJob"),
    # D-061, E4, T5 : le contrôle « lecture seule » remis, tel qu'il était (`/proc/self/fdinfo`).
    ("entrée en écriture refusée", "service/RunningJob.kt",
     "        return inputs.openInput(input).also { opened += it }" + NL,
     "        return inputs.openInput(input).also { descriptor ->" + NL
     + '            check((java.io.File("/proc/self/fdinfo/${descriptor.fd}").readLines().first { it.startsWith("flags:") }'
     + '.substringAfter(":").trim().toInt(8) and 3) == 0)' + NL + "            opened += descriptor" + NL + "        }" + NL,
     "InputsTest#anInputOpenedForWritingIsOnlyRead"),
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
     '        synchronized(this) { check(!closed) { "tâche lancée après la fermeture du client" } }' + NL,
     "",
     "aJobLaunchedAfterCloseIsAProgrammingError"),
    ("attrape-tout retiré", "service/Ends.kt",
     "} catch (failure: Exception) {" + NL
     + "    ended(JobEnd.Failed(failureOf(failure)))" + NL + "}",
     "}",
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
     "        stopListeners.forEach { it(cause.get()) }" + NL + "        close()",
     "        stopListeners.forEach { it(cause.get()) }",
     "anEngineThatDiesFailsTheJobAndTheNextOneStartsAfresh"),
    ("lien mort réutilisé", "client/EngineProcess.kt",
     "        current?.let { if (it.usable) return it else it.close() }",
     "        current?.let { return it }",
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
     "                    ?: Outcome.Done(JudgedPlan(allowed.terms, copy.fingerprint))",
     "                    ?: save(document, allowed, revision, size, StepProgress.ofRun { _, _ -> })"
     ".let { Outcome.Done(JudgedPlan(allowed.terms, copy.fingerprint)) }",
     "DocumentStageTest#aPlanCrossesWithItsTermsAndWritesOnlyTheCopyOfItsInput"),
    ("refus de la garde ignoré", "job/DocumentTask.kt",
     "                    is Verdict.Refused -> Outcome.Refused(verdict.reasons)",
     "                    is Verdict.Refused ->"
     " then(document, Verdict.Allowed(com.pdftech.pdf_tech.engine.document.SaveMode.FULL, PlanTerms()))",
     "DocumentStageTest#aDocumentTheGuardRefusesGetsNoPlan"),
    ("refus de l'ouverture changé", "job/DocumentTask.kt",
     "            is Opening.Refused -> return Outcome.Refused(listOf(opening.reason))",
     "            is Opening.Refused -> return Outcome.Refused(listOf(Refusal.Unreadable))",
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
     + "        return scope.openInput(work.request.input).use { input ->" + NL
     + "            InputCopy.copy(input, workspace, work.limits, progress.meter(Phase.COPY), scope::checkpoint)",
     "        return scope.openInput(work.request.input).use { input ->" + NL
     + "            InputCopy.copy(input, scope.workspace, work.limits, progress.meter(Phase.COPY), scope::checkpoint)",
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
     "        val memory = scope.workspace.memory(working)",
     "        val memory = com.pdftech.pdf_tech.engine.document.PdfMemory(scope.workspace.directory, Long.MAX_VALUE, working, 0)",
     "DocumentStageTest#anOpenDocumentSpillsIntoTheScratchOfItsRequest"),
    ("débordement à la racine de l'espace", "write/Workspace.kt",
     "PdfMemory(scratch, space.allocatableBytes(directory, wanted = ceiling.ceiling), ceiling, mainMemoryBytes)",
     "PdfMemory(directory, space.allocatableBytes(directory, wanted = ceiling.ceiling), ceiling, mainMemoryBytes)",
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
     "val kept = InputCopy.reopen(scope.workspace, fingerprint, progress.meter(Phase.REREAD), scope::checkpoint)",
     "val kept: CopiedInput? = null",
     "DocumentStageTest#aDocumentThatChangedSinceItsPlanIsWrittenAsItWasJudged"),
    ("copie rouverte prise pour celle du plan", "job/InputCopy.kt",
     "                ?.takeIf { it == expected }" + NL + "                ?.let { CopiedInput(it, file.channel) }",
     "                ?.let { CopiedInput(expected, file.channel) }",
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
     '                if (!whole || size != status.st_size) throw InputReadException(IOException("taille changée pendant la copie"))'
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
    # Rien d'un document ne reste à la tâche suivante (D-060, F4).
    ("noms de PdfBox gardés d'une tâche à l'autre", "service/ToolLane.kt",
     "            PdfBoxCaches.clear()",
     "            PdfBoxCaches.hashCode()",
     "theNamesReadByAJobDoNotOutliveIt"),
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
     "    } catch (failure: RuntimeException) {" + NL + "        if (failure.meansOutOfMemory()) throw failure" + NL
     + "        malformed" + NL + "    } catch (expected: StackOverflowError) {",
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
     "            val links = section?.links() ?: return XrefChain(sections, sound = false)",
     "            val links = section?.links() ?: return XrefChain(sections, sound = true)",
     "everySoundFileOpensWithTheFactsItsProducerReadBack"),
    ("chiffrement perdu par la réparation accepté", "document/DocumentFacts.kt",
     "if (encryption == null && StructureCheck.namesEncryption(bytes, chain)) {",
     "if (encryption == null && bytes.length < 0) {",
     "noDamagedFileLetsAnExceptionOut"),
    # D-061, E4, D1 : sur une chaîne saine aussi, PdfBox peut reconstruire, et perdre le /Encrypt d'un flux de références.
    ("chiffrement perdu cherché sur une chaîne cassée seule", "document/DocumentFacts.kt",
     "if (encryption == null && StructureCheck.namesEncryption(bytes, chain)) {",
     "if (encryption == null && !chain.sound && StructureCheck.namesEncryption(bytes, chain)) {",
     "noDamagedFileLetsAnExceptionOut"),
    # D-061, E4, D3 : startxref cherché comme PdfBox le cherche, avant le dernier %%EOF.
    ("startxref d'après le dernier %%EOF suivi", "document/StructureCheck.kt",
     "        if (keyword < 0 || keyword > end) return null",
     "        if (keyword < 0) return null",
     "StructureCheckTest#takes the startxref before the last end of file, and refuses one that follows it"),
    # D-061, E4, D2 : un /Prev ou un /XRefStm de 0 ou moins n'est pas un lien.
    ("lien de 0 ou moins suivi", "document/StructureCheck.kt",
     "            is PdfValue.Integer -> link.value.takeIf { it > 0 }",
     "            is PdfValue.Integer -> link.value",
     "StructureCheckTest#a Prev or an XRefStm of zero or less is no link, as PdfBox reads them"),
    # D-061, E4, D10 : un mot de passe de R2 à R4 que NFKC change ne passe pas à R6.
    ("mot de passe changé par NFKC rechiffré", "document/EncryptionFacts.kt",
     "readAlikeInBothEncodings(password) &&" + NL
     + "            Normalizer.normalize(password.text, Normalizer.Form.NFKC) == password.text",
     "readAlikeInBothEncodings(password)",
     "ReencryptionTest#a password of revisions 2 to 4 that NFKC changes is not re-encrypted from them"),
    # D-061, E4, W1 : un chiffrement que PdfBox ne réécrit pas tel quel.
    ("flux en clair d'une version 4 dits réécrits", "document/EncryptionFacts.kt",
     "return streams != COSName.IDENTITY && encryption.stringFilterName != COSName.IDENTITY && attachments == streams",
     "return encryption.stringFilterName != COSName.IDENTITY && attachments == streams",
     "EncryptionFactsTest#PdfBox writes an encryption as it reads it, unless a filter of version 4 sets something apart"),
    ("chaînes en clair d'une version 4 dites réécrites", "document/EncryptionFacts.kt",
     "return streams != COSName.IDENTITY && encryption.stringFilterName != COSName.IDENTITY && attachments == streams",
     "return streams != COSName.IDENTITY && attachments == streams",
     "EncryptionFactsTest#PdfBox writes an encryption as it reads it, unless a filter of version 4 sets something apart"),
    ("pièces jointes chiffrées à part dites réécrites", "document/EncryptionFacts.kt",
     "return streams != COSName.IDENTITY && encryption.stringFilterName != COSName.IDENTITY && attachments == streams",
     "return streams != COSName.IDENTITY && encryption.stringFilterName != COSName.IDENTITY",
     "EncryptionFactsTest#PdfBox writes an encryption as it reads it, unless a filter of version 4 sets something apart"),
    ("filtres lus avant la version 4", "document/EncryptionFacts.kt",
     "        if (encryption.version < FILTERED_VERSION) return true" + NL,
     "",
     "EncryptionFactsTest#PdfBox writes an encryption as it reads it, unless a filter of version 4 sets something apart"),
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
    # L'espace insécable (0xA0, « € » en PDFDocEncoding) n'a plus de sabotage à elle depuis D-061, E4 (D10) : NFKC la
    # change en espace, et `movesToR6` la refuse donc aussi sans la plage de PRINTABLE_LATIN_1, qui l'exclut pour sa
    # raison propre. Le test qui la refuse reste ; le sabotage de NFKC est vu par « ² » et « ½ ».
    # Un tas épuisé l'emporte sur ce que l'étape relève après lui (§3 ; D-060, F1 à F4).
    ("tas épuisé masqué par le manque relevé", "document/DocumentOpener.kt",
     "            exhausted = error.meansOutOfMemory()",
     "            exhausted = false",
     "OpenedDocumentTest#an exhausted heap prevails over a lack of room swallowed before it"),
    # Un tas épuisé sous la forme qu'Android lui donne dans `String.getBytes` (D-061, E5) : reconnu dans toute la
    # chaîne des causes, à sa seule forme, et jamais pris pour un fichier mal formé ni masqué par le manque relevé.
    ("tas déguisé masqué par le manque relevé", "document/DocumentOpener.kt",
     "            exhausted = error.meansOutOfMemory()",
     "            exhausted = error is OutOfMemoryError",
     "OpenedDocumentTest#a heap exhausted in the form Android gives it prevails as well"),
    ("tas déguisé pris pour un fichier mal formé", "document/DocumentOpener.kt",
     "        if (failure.meansOutOfMemory()) throw failure" + NL,
     "",
     "OutOfMemoryTest#a lack of memory in disguise is not a malformed file"),
    ("forme déguisée du manque oubliée", "document/OutOfMemory.kt",
     "    cause is OutOfMemoryError || cause.isDisguisedOutOfMemory()",
     "    cause is OutOfMemoryError",
     "OutOfMemoryTest#a lack of memory in either form anywhere in the chain means the heap is exhausted"),
    ("manque enveloppé ignoré", "document/OutOfMemory.kt",
     "internal fun Throwable.meansOutOfMemory(): Boolean = causes().any { cause ->",
     "internal fun Throwable.meansOutOfMemory(): Boolean = listOf(this).any { cause ->",
     "OutOfMemoryTest#a lack of memory in either form anywhere in the chain means the heap is exhausted"),
    ("forme déguisée sans la native", "document/OutOfMemory.kt",
     "thrower != null && thrower.isNativeMethod && thrower.className",
     "thrower != null && thrower.className",
     "OutOfMemoryTest#only a null pointer thrown by a native of CharsetUtils is a lack of memory in disguise"),
    ("forme déguisée de toute native", "document/OutOfMemory.kt",
     " && thrower.className == CHARSET_UTILS",
     "",
     "OutOfMemoryTest#only a null pointer thrown by a native of CharsetUtils is a lack of memory in disguise"),
    ("forme déguisée de toute exception", "document/OutOfMemory.kt",
     "return this is NullPointerException && thrower != null",
     "return thrower != null",
     "OutOfMemoryTest#only a null pointer thrown by a native of CharsetUtils is a lack of memory in disguise"),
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
    # D-061, E4, W1 : un chiffrement que PdfBox ne réécrit pas tel quel, refusé quel que soit qui l'a ouvert.
    ("chiffrement que PdfBox ne réécrit pas admis", "document/Guard.kt",
     "        if (facts.encryption?.writable == false) add(Refusal.UnknownEncryption)" + NL,
     "",
     "GuardTest#an encryption that PdfBox does not write as it reads it is refused, whoever opened the document"),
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
    # L'empreinte par blocs (D-061, E2 : le corpus réel l'a montrée coûteuse octet par octet).
    ("empreinte sans son dernier bloc", "write/ChangeTracker.kt",
     "            flush()" + NL + "            return digest.digest()",
     "            return digest.digest()",
     "sees a change at the end of a form longer than a block"),
    ("feuille plus longue qu'un bloc hors de l'empreinte", "write/ChangeTracker.kt",
     "                digest.update(source, offset, length)",
     "                source.hashCode()",
     "sees a change at the end of a leaf longer than a block"),
    ("nombres écrits l'un sur l'autre dans le bloc", "write/ChangeTracker.kt",
     "                block[count++] = (value ushr shift).toByte()",
     "                block[count] = (value ushr shift).toByte()",
     "a reference to another object is a change"),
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
     '        return PendingOutput(File(outputs, ".${file.name}$PART"), target, file, limitBytes, checkpoint)',
     "        return PendingOutput(target, target, file, limitBytes, checkpoint)",
     "WorkspaceTest"),
    ("sortie abandonnée gardée", "write/PendingOutput.kt",
     "            if (!committed) part.delete()",
     "            if (!committed) part.hashCode()",
     "WorkspaceTest"),
    ("ancien .part prolongé", "write/PendingOutput.kt",
     "BufferedOutputStream(FileOutputStream(part), BUFFER_BYTES)",
     "BufferedOutputStream(FileOutputStream(part, true), BUFFER_BYTES)",
     "WorkspaceTest"),
    ("dictionnaires passés dans l'ordre de leurs adresses", "write/ChangeTracker.kt",
     "            val dictionaries = orderedIdentitySet<COSDictionary>()",
     "            val dictionaries = com.pdftech.pdf_tech.engine.document.identitySet<COSDictionary>()",
     "passes the changed dictionaries in the order of their numbers"),
    ("objets changés pris dans l'ordre du dépôt de PdfBox", "write/ChangeTracker.kt",
     "            for (key in keys.sorted()) {",
     "            for (key in keys) {",
     "passes the changed dictionaries in the order of their numbers"),
]]

PLACE = [Sabotage(*entry) for entry in [
    # Ce qui ne tiendra pas est refusé d'avance (R-20) : la copie, puis la sortie, à `check` et à `run`.
    ("copie faite sans sa place", "job/InputCopy.kt",
     "                missing > 0 -> Copying.NoRoom(missing)",
     "                missing < 0 -> Copying.NoRoom(missing)",
     "aCopyThatDoesNotFitIsRefusedAloneAndNothingIsCopied"),
    ("sortie non mesurée au plan", "job/DocumentTask.kt",
     "                refusedBySize(size, scope.workspace::missingBytes)",
     "                refusedBySize(size) { 0L }",
     "anOutputThatDoesNotFitIsRefusedByThePlanWhichWritesOnlyTheCopy"),
    ("sortie non mesurée à l'exécution", "job/DocumentTask.kt",
     "                            refusedBySize(size, scope.workspace::makeRoom)",
     "                            refusedBySize(size) { 0L }",
     "anOutputThatNoLongerFitsAtTheRunIsRefusedBeforeTheToolRuns"),
    ("révision de l'outil non comptée", "job/DocumentTask.kt",
     "        SavePlan.measure(opened, allowed.mode, copy.fingerprint.size, revision, scope::checkpoint)",
     "        SavePlan.measure(opened, allowed.mode, copy.fingerprint.size, Revision(emptyList(), 0), scope::checkpoint)",
     "anOutputNoDiskCanHoldIsRefusedByThePlan"),
    ("place mesurée sans le disque", "write/Workspace.kt",
     "    fun missingBytes(bytes: Long): Long = (bytes - space.allocatableBytes(directory, wanted = bytes)).coerceAtLeast(0)",
     "    fun missingBytes(bytes: Long): Long = 0 * (bytes - space.allocatableBytes(directory, wanted = bytes)).coerceAtLeast(0)",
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
     "            val outputBytes = inputBytes plusSaturated revisionBytes",
     "            val outputBytes = revisionBytes",
     "SavePlanTest#an incremental save counts its input, the revision of what the tool announces and what it adds"),
    ("révision non comptée dans la borne", "write/SavePlan.kt",
     "SaveSize.ofRewrite(written.bytes plusSaturated revision.addedBytes, written.objects)",
     "SaveSize.ofRewrite(written.bytes, written.objects)",
     "SavePlanTest#a full save counts what the writer writes and the revision the tool announces"),
    ("révision de l'outil non comptée dans un ajout", "write/SavePlan.kt",
     "                SaveSize.ofRevision(inputBytes, written plusSaturated revision.addedBytes)",
     "                SaveSize.ofRevision(inputBytes, written)",
     "SavePlanTest#an incremental save counts its input, the revision of what the tool announces and what it adds"),
    ("réécriture d'un chiffré comptée en clair", "write/SavePlan.kt",
     "val written = WrittenSize.ofFullSave(document, encrypts, checkpoint)",
     "val written = WrittenSize.ofFullSave(document, false, checkpoint)",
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
    ("somme qui déborde", "document/Saturating.kt",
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
     "scope.workspace.newOutput(OUTPUT, size.outputBytes, scope::checkpoint).use { output ->",
     "scope.workspace.newOutput(OUTPUT, Long.MAX_VALUE, scope::checkpoint).use { output ->",
     "anOutputBeyondItsCountIsAnInternalFailureThatLeavesNoOutput"),
    # Le débordement de PdfBox plafonné et surveillé (D-059) : jamais au-delà de la place, et tout manque relevé.
    ("débordement sans plafond", "write/Workspace.kt",
     "PdfMemory(scratch, space.allocatableBytes(directory, wanted = ceiling.ceiling), ceiling, mainMemoryBytes)",
     "PdfMemory(scratch, Long.MAX_VALUE, ceiling, mainMemoryBytes)",
     "WorkspaceTest"),
    ("ouverture qui entame la réserve d'Android", "write/Workspace.kt",
     "PdfMemory(scratch, space.allocatableBytes(directory, wanted = ceiling.ceiling), ceiling, mainMemoryBytes)",
     "PdfMemory(scratch, Long.MAX_VALUE, ceiling, mainMemoryBytes)",
     "anOpeningThatOverflowsBeyondTheRoomStopsAtItsCeiling"),
    ("aucune place lue comme sans plafond", "document/PdfMemory.kt",
     "        val storage = minOf(ceiling.ceiling, room).coerceAtLeast(1)",
     "        val storage = minOf(ceiling.ceiling, room)",
     "WatchedScratchTest#with no room at all the first buffer is a full disk"),
    ("tampons non surveillés", "document/WatchedScratch.kt",
     "    override fun createBuffer(): RandomAccess = Buffer(watching { super.createBuffer() }, this)",
     "    override fun createBuffer(): RandomAccess = watching { super.createBuffer() }",
     "WatchedScratchTest#a buffer that outgrows the ceiling is a full disk, and stays noted once the error is swallowed"),
    ("plafond atteint pris pour une erreur", "document/WatchedScratch.kt",
     "            failure.message != SCRATCH_FULL -> throw failure",
     "            failure.message != null -> throw failure",
     "WatchedScratchTest#a buffer that outgrows the ceiling is a full disk, and stays noted once the error is swallowed"),
    ("disque plein de l'analyse pris pour un refus", "document/WatchedScratch.kt",
     "            failure.meansDiskFull() -> DiskFullException(failure)" + NL,
     "",
     "DocumentOpenerTest#aDiskThatFillsDuringTheAnalysisIsAFullDiskNeverARefusal"),
    ("manque de place oublié", "document/WatchedScratch.kt",
     "        if (shortage == null) shortage = named",
     "        if (shortage == null) named.hashCode()",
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
    # Le chemin rapide de la place (D-061, E3.5) : Android n'est demandé que si la place n'est pas sûrement là.
    ("marge du chemin rapide oubliée", "write/DiskSpace.kt",
     "        private fun surely(usableBytes: Long) = usableBytes - MARGIN_BYTES",
     "        private fun surely(usableBytes: Long) = usableBytes",
     "QuickDiskSpaceTest#a byte short, Android judges"),
    ("réservation toujours demandée à Android", "write/DiskSpace.kt",
     "        if (surely(volume.usableBytes(file)) < bytes || !volume.allocated(file, bytes)) android.reserve(file, bytes)",
     "        android.reserve(file, bytes)",
     "QuickDiskSpaceTest#with what is wanted and the margin free, Android is never asked"),
    ("allocation refusée tenue pour faite", "write/DiskSpace.kt",
     "|| !volume.allocated(file, bytes)) android.reserve(file, bytes)",
     "|| !volume.allocated(file, bytes).or(true)) android.reserve(file, bytes)",
     "QuickDiskSpaceTest#an allocation the disk refuses is judged by Android"),
    ("allocation du noyau d'un octet", "write/DiskSpace.kt",
     "        Os.posix_fallocate(file, 0, bytes)",
     "        Os.posix_fallocate(file, 0, 1)",
     "AndroidDiskSpaceTest#withRoomAReservationIsAllocatedByTheKernelAloneBelowWhatAndroidCounts"),
    ("place libre comptée en blocs", "write/DiskSpace.kt",
     "        Os.fstatvfs(file).run { f_bavail * f_frsize }",
     "        Os.fstatvfs(file).run { f_bavail }",
     "AndroidDiskSpaceTest#withRoomAReservationIsAllocatedByTheKernelAloneBelowWhatAndroidCounts"),
    ("mémoire de travail qui ne veut rien du disque", "write/Workspace.kt",
     "space.allocatableBytes(directory, wanted = ceiling.ceiling)",
     "space.allocatableBytes(directory, wanted = 0)",
     "WorkspaceTest#the workspace tells the disk how much it wants"),
    ("espaces dans le cache", "write/Workspace.kt",
     '        fun rootIn(context: Context): File = File(context.noBackupFilesDir, "work")',
     '        fun rootIn(context: Context): File = File(context.cacheDir, "work")',
     "AndroidDiskSpaceTest#theWorkspacesLiveOutsideTheCacheAndroidEmpties"),
    # Le disque plein en cours de route est l'échec StorageFull (§7), reconnu à l'errno ou constaté par le moteur.
    ("disque plein pris pour une erreur interne", "service/Ends.kt",
     "    thrown.meansDiskFull() -> Failure.StorageFull",
     '    thrown.message == "disque plein" -> Failure.StorageFull',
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

# Le lest des tests de la place (D-061, E5) : un disque rempli à un instant ne le reste pas, Android rend de la place
# en plein test (vu sur l'API 34 : PdfBox achevait son analyse, un témoin de `place` rouge) ; le lest la reprend.
PLACE += [Sabotage(*entry, sources=TEST_SOURCES) for entry in [
    ("disque gardé plein sans reprendre la place rendue", "write/Disk.kt",
     "            fillDisk(ownPart)" + NL,
     "",
     "BallastTest#aDiskKeptFullTakesBackTheRoomGivenBack"),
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
     "        return reference.`object` == null && position < 0L",
     "        return reference.`object` == null",
     "anEmptyObjectIsNullForEveryReaderAndOpens"),
    ("objet vide pris pour un objet non lu, en JVM", "document/UnreadObjects.kt",
     "        return reference.`object` == null && position < 0L",
     "        return reference.`object` == null",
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
    # D-061, E4, D11 : une référence à une génération que la table ne déclare pas, que PDFium lit par son numéro.
    ("référence à une autre génération laissée passer", "document/UnreadObjects.kt",
     "?: return reference.objectNumber in declaredNumbers.value",
     "?: return false",
     "UnreadObjectsTest#a reference to a generation the table does not declare for its number is found"),
    ("référence à une autre génération ouverte", "document/UnreadObjects.kt",
     "?: return reference.objectNumber in declaredNumbers.value",
     "?: return false",
     "PdfBoxLossTest#aReferenceToAnotherGenerationOfAnObjectIsUnreadable"),
    ("référence à un numéro non déclaré comptée perdue", "document/UnreadObjects.kt",
     "?: return reference.objectNumber in declaredNumbers.value",
     "?: return true",
     "UnreadObjectsTest#an object the table does not declare is null by the norm, and no loss"),
    ("membre de flux d'objets non lu laissé passer", "document/UnreadObjects.kt",
     "        return reference.`object` == null && position < 0L",
     "        return false",
     "UnreadObjectsTest#a reference to a member of an object stream that PdfBox did not read is found"),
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
    # D-061, E4, D9 : la racine sans tableau /Kids, l'unique page que PdfRenderer affiche.
    ("racine sans /Kids laissée sans page", "document/PageTree.kt",
     "if (kids == null) listOfNotNull(root.takeIf(::isLonePage)) else",
     "if (kids == null) emptyList() else",
     "PageTreeTest#a root without kids is the only page"),
    ("racine sans /Kids laissée sans page, à l'écran", "document/PageTree.kt",
     "if (kids == null) listOfNotNull(root.takeIf(::isLonePage)) else",
     "if (kids == null) emptyList() else",
     "PageTreeOracleTest#everyPageRendererOpensIsOneTheEngineReads"),
    ("racine sans /Kids jamais tournée", "document/PageTree.kt",
     "if (kids == null) listOfNotNull(root.takeIf(::isLonePage)) else",
     "if (kids == null) emptyList() else",
     "RotationOracleTest#aRootThatIsItsOwnPageTurnsOnScreen"),
    ("racine sans /Kids tenue à son /Count", "document/PageTree.kt",
     "!root.containsKey(COSName.KIDS) || root.getInt",
     "root.getInt",
     "PageTreeTest#a root without kids is the only page"),
    ("racine au /Kids faux sans /Count lu", "document/PageTree.kt",
     "|| root.getInt(COSName.COUNT) in 1 until PDFIUM_PAGE_LIMIT",
     "|| true",
     "PageTreeTest#a root whose kids are not an array is the only page when its count is positive"),
    ("/Count de la racine sans le plafond de PDFium", "document/PageTree.kt",
     "root.getInt(COSName.COUNT) in 1 until PDFIUM_PAGE_LIMIT",
     "root.getInt(COSName.COUNT) >= 1",
     "PageTreeTest#a root whose kids are not an array is the only page when its count is positive"),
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
     "        val before = ObjectGraph.of(document.document, edit.revision.touched, scope::checkpoint)",
     "        val before = ObjectGraph.of(document.document, emptyList(), scope::checkpoint)",
     "SavePlanTest"),
    ("révision comptée sans ce qu'elle fait écrire", "write/SavePlan.kt",
     "                val written = WrittenSize.ofRevision(document, graph, predicted, encrypts, checkpoint)",
     "                val written = 0L",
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
    ("taille négative saturée en silence", "document/Saturating.kt",
     "    require(this >= 0 && other >= 0) { \"une taille négative : $this + $other\" }",
     "    require(true) { \"une taille négative : $this + $other\" }",
     "SaturatingTest#a negative size is a programming error"),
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

# Le PdfRenderer d'Android 11 à 15 ne voit pas la révision d'une page compressée d'un fichier hybride (D-061, E4) :
# l'oracle le dit ([HiddenRevisions], code des tests). Ses pages se voient sur l'API 34. Le défaut supposé partout ne
# se voit que sur un Android qui ne l'a pas : jusqu'à l'API 29 (vu sur l'API 26 et le S9, le 2026-12-16).
REVISION_SHOWN = "RotationOracleTest#aRotationAddedByARevisionTurnsOnScreenWhereverPdfRendererReadsTheRevision"
PIVOTER += [Sabotage(*entry, sources=TEST_SOURCES) for entry in [
    ("page compressée d'un hybride non cachée", "pages/HiddenRevisions.kt",
     "page.cosObject in compressed",
     "page.cosObject in emptySet<COSBase>()",
     REVISION_SHOWN),
    ("page compressée cachée sous une table en flux", "pages/HiddenRevisions.kt",
     "            if (cos.isXRefStream) return emptySet()" + NL,
     "",
     REVISION_SHOWN),
    ("entrées compressées d'un flux de références oubliées", "pages/HiddenRevisions.kt",
     "                stored += number",
     "                Unit",
     REVISION_SHOWN),
    ("défaut de PdfRenderer supposé nulle part", "pages/HiddenRevisions.kt",
     "= Build.VERSION.SDK_INT in FIRST_AFFECTED..LAST_AFFECTED",
     "= false",
     REVISION_SHOWN),
]]
PIVOTER += [Sabotage("défaut de PdfRenderer supposé partout", "pages/HiddenRevisions.kt",
                     "= Build.VERSION.SDK_INT in FIRST_AFFECTED..LAST_AFFECTED",
                     "= true",
                     REVISION_SHOWN, sources=TEST_SOURCES, max_api=29)]

PLAFONDS = [Sabotage(*entry) for entry in [
    # La taille de l'entrée, avant la copie, seule et avant la place (D-060, décision 3, phase 1).
    ("taille de l'entrée ignorée avant la copie", "job/InputCopy.kt",
     "            sizeRefusal(limits.inputBytes)?.let { return Copying.TooLarge(listOf(it)) }" + NL,
     "",
     "InputCopyTest#aFileOverItsCeilingIsRefusedBeforeItIsCopied"),
    ("taille de l'entrée lue après la place", "job/InputCopy.kt",
     "            sizeRefusal(limits.inputBytes)?.let { return Copying.TooLarge(listOf(it)) }" + NL
     + "            val missing = reserve(workspace)",
     "            val missing = reserve(workspace)" + NL
     + "            if (missing <= 0) sizeRefusal(limits.inputBytes)?.let { return Copying.TooLarge(listOf(it)) }",
     # Depuis la décision 4, le chemin de la structure rejuge la taille (`admission`) : l'issue ne change pas, seule
     # la réservation faite pour rien la trahit.
     "InputCopyTest#aFileOverItsCeilingIsRefusedBeforeItIsCopied"),
    ("plafond atteint refusé", "document/Limits.kt",
     "    fun refusal(value: Long): Refusal.TooLarge? = exceeded.takeIf { value > ceiling }",
     "    fun refusal(value: Long): Refusal.TooLarge? = exceeded.takeIf { value >= ceiling }",
     "InputCopyTest#aFileAtItsCeilingIsCopied"),
    ("tube lu au-delà de son plafond", "job/InputCopy.kt",
     "                if (!copyAll(limit.ceiling, ::readWhenReady)) return null",
     "                if (!copyAll(limit.ceiling * 4, ::readWhenReady)) return null",
     "InputCopyTest#anEndlessPipeIsReadNoFurtherThanItsCeiling"),
    ("structure non lue faute de place", "job/InputCopy.kt",
     "            val refusals = if (missing > 0) structureRefusals(limits) else emptyList()",
     "            val refusals = emptyList<Refusal.TooLarge>()",
     "InputCopyTest#aDocumentThatDoesNotFitIsRefusedForItsStructureRatherThanForRoom"),
    # La structure de la copie, avant PdfBox, à `check` comme à `run` (phase 2).
    ("structure de la copie non jugée", "job/DocumentTask.kt",
     "            is Admission.Refused -> return Outcome.Refused(admission.reasons)",
     "            is Admission.Refused -> Limit(com.pdftech.pdf_tech.engine.contract.LimitKind.WORKING_BYTES, Long.MAX_VALUE)",
     "CeilingsTest#tooManyObjectsAreRefusedByThePlan"),
    ("taille de la copie gardée non rejugée", "document/Limits.kt",
     "        inputBytes.refusal(size)?.let { return Admission.Refused(listOf(it)) }",
     "        // La taille de la copie n'est pas rejugée.",
     "CeilingsTest#theSizeOfTheCopyIsJudgedAgainAtTheRun"),
    ("chiffré tenu à son plafond, en clair aussi", "document/Limits.kt",
     "            ?.takeIf { StructureCheck.namesEncryption(source, count.chain) }",
     "            ?.takeIf { true }",
     "CeilingsTest#aClearDocumentIsNotHeldToTheCeilingOfAnEncryptedOne"),
    ("chiffrement d'une chaîne cassée non cherché", "document/StructureCheck.kt",
     "chain.namesEncryption ?: namedAnywhere(source)",
     "chain.namesEncryption ?: false",
     "LimitsTest#a broken chain looks for the encryption in the whole file"),
    # Les pages, avec les refus de la garde ; la révision, seule, avant la place (phase 3).
    ("pages lues sans leur plafond", "job/DocumentTask.kt",
     "                when (val verdict = work.limits.withPages(guarded, document.facts.pages)) {",
     "                when (val verdict = guarded) {",
     "CeilingsTest#tooManyPagesAreRefusedWithWhatTheGuardRefuses"),
    ("pages non comptées", "document/Limits.kt",
     "        val tooMany = pages.refusal(pageCount.toLong()) ?: return verdict",
     "        val tooMany = pages.refusal(0) ?: return verdict",
     "LimitsTest#the pages are refused with what the guard refuses"),
    ("pages refusées sans la garde", "document/Limits.kt",
     "        return Verdict.Refused((verdict as? Verdict.Refused)?.reasons.orEmpty() + tooMany)",
     "        return Verdict.Refused(listOf(tooMany))",
     "LimitsTest#the pages are refused with what the guard refuses"),
    ("pages admises par la garde non plafonnées", "document/Limits.kt",
     "        return Verdict.Refused((verdict as? Verdict.Refused)?.reasons.orEmpty() + tooMany)",
     "        return (verdict as? Verdict.Refused)?.let { Verdict.Refused(it.reasons + tooMany) } ?: verdict",
     "LimitsTest#the pages are refused with what the guard refuses"),
    ("révision refusée faute de place", "job/DocumentTask.kt",
     "        work.limits.revisionBytes.refusal(size.revisionBytes)?.let { return Outcome.Refused(listOf(it)) }" + NL,
     "",
     "CeilingsTest#aRevisionOverItsCeilingIsRefusedAloneBeforeTheRoomItNeeds"),
    ("révision plafonnée sur la sortie entière", "job/DocumentTask.kt",
     "        work.limits.revisionBytes.refusal(size.revisionBytes)",
     "        work.limits.revisionBytes.refusal(size.outputBytes)",
     "CeilingsTest#aRevisionOverItsCeilingIsRefusedAloneBeforeTheRoomItNeeds"),
    ("révision non plafonnée à l'exécution", "job/DocumentTask.kt",
     "                            refusedBySize(size, scope.workspace::makeRoom)",
     "                            refusedBySize(SaveSize.ofRewrite(size.outputBytes, size.writeUnits), scope.workspace::makeRoom)",
     "CeilingsTest#theRevisionIsMeasuredAgainAtTheRun"),
    ("révision comptée dans une réécriture", "write/SavePlan.kt",
     "SaveSize(outputBytes, revisionBytes = 0, writeUnits = objects)",
     "SaveSize(outputBytes, revisionBytes = outputBytes, writeUnits = objects)",
     "SavePlanTest#a full save counts what the writer writes and the revision the tool announces"),
    # Le compte des objets : les entrées comme PdfBox les lit (`COSParser`, `PDFXrefStreamParser`), les `/N`.
    ("entrée n à la position 0 comptée", "document/StructureCheck.kt",
     "                'n'.code -> if (first > 0) entries.filed(number++, offset = first) else entries.free(number++)",
     "                'n'.code -> entries.filed(number++, offset = first)",
     "ObjectCountTest#counts the entries in use of a classic table as COSParser reads them"),
    ("entrée libre comptée", "document/StructureCheck.kt",
     "                'f'.code -> entries.free(number++)",
     "                'f'.code -> entries.filed(number++, offset = 1)",
     "ObjectCountTest#counts the entries in use of a classic table as COSParser reads them"),
    ("sous-section prise pour la fin", "document/StructureCheck.kt",
     "                    number = first" + NL + "                    continue",
     "                    return true",
     "ObjectCountTest#counts the entries in use of a classic table as COSParser reads them"),
    ("Size de la dernière section ignoré", "document/ObjectCount.kt",
     "            val size = (chain.sections.firstOrNull()?.dictionary?.get(SIZE) as? PdfValue.Integer)?.value ?: 0",
     "            val size = 0L",
     "ObjectCountTest#counts the entries in use of a classic table as COSParser reads them"),
    ("sections non additionnées", "document/ObjectCount.kt",
     "            val read = chain.sound && chain.sections.all { tally.read(source, it) }",
     "            val read = chain.sound && chain.sections.take(1).all { tally.read(source, it) }",
     "ObjectCountTest#adds the entries of every section of the chain"),
    ("chaîne cassée comptée", "document/ObjectCount.kt",
     "            val read = chain.sound && chain.sections.all { tally.read(source, it) }",
     "            val read = chain.sections.all { tally.read(source, it) }",
     "ObjectCountTest#a broken chain counts only the Size of its last section"),
    ("membres des flux d'objets non comptés", "document/ObjectCount.kt",
     "            val inStreams = if (read && tally.wantsMore) tally.streamMembers(source) else 0",
     "            val inStreams = 0L",
     "ObjectCountTest#counts the members of each object stream once, by its N"),
    ("flux d'objets lu où la plus ancienne section le place", "document/ObjectCount.kt",
     "            if (at >= 0 && offsets[at] == NOT_FILED) offsets[at] = filedOffsets[each]",
     "            if (at >= 0) offsets[at] = filedOffsets[each]",
     "ObjectCountTest#reads an object stream where the newest section puts it"),
    ("XRefStm suivi après Prev", "document/StructureCheck.kt",
     "listOf(XREF_STREAM, PREV)",
     "listOf(PREV, XREF_STREAM)",
     "ObjectCountTest#reads the XRefStm of a section before the section it follows"),
    ("N lu sans troncature", "document/ObjectCount.kt",
     "        return declared?.value?.toInt()?.coerceAtLeast(0)?.toLong() ?: 0",
     "        return declared?.value?.coerceAtLeast(0) ?: 0",
     "ObjectCountTest#reads N as PdfBox does, a direct integer cut to an int"),
    ("N négatif retranché", "document/ObjectCount.kt",
     "        return declared?.value?.toInt()?.coerceAtLeast(0)?.toLong() ?: 0",
     "        return declared?.value?.toInt()?.toLong() ?: 0",
     "ObjectCountTest#reads N as PdfBox does, a direct integer cut to an int"),
    ("compte poursuivi au-delà du seuil", "document/ObjectCount.kt",
     "    override val wantsMore: Boolean get() = inUse <= enough",
     "    override val wantsMore: Boolean get() = true",
     "ObjectCountTest#stops counting past its threshold"),
    ("compte sans point d'annulation", "document/ObjectCount.kt",
     "        if (++read % CHECKPOINT_ENTRIES == 0L) checkpoint()",
     "        ++read",
     "ObjectCountTest#offers a checkpoint every 4096 entries"),
    ("chiffrement d'une section ancienne ignoré", "document/StructureCheck.kt",
     "get() = sections.any { ENCRYPT in it.dictionary }.takeIf { sound }",
     "get() = sections.take(1).any { ENCRYPT in it.dictionary }.takeIf { sound }",
     "ObjectCountTest#names the encryption of any section of the chain"),
    ("chiffrement dit sur une chaîne cassée", "document/StructureCheck.kt",
     "get() = sections.any { ENCRYPT in it.dictionary }.takeIf { sound }",
     "get() = sections.any { ENCRYPT in it.dictionary }",
     "ObjectCountTest#a broken chain counts only the Size of its last section"),
    # D-061, E4, D5 : le Flate de PdfBox saute l'en-tête zlib sans le lire, puis décode en brut.
    ("en-tête zlib exigé", "document/XrefStreamEntries.kt",
     "    private val inflater = Inflater(true)",
     "    private val inflater = Inflater()",
     "ObjectCountTest#skips the zlib header unread, as PdfBox does"),
    ("en-tête zlib décodé comme des données", "document/XrefStreamEntries.kt",
     "            repeat(ZLIB_HEADER_BYTES) { input.read() }" + NL,
     "",
     "ObjectCountTest#skips the zlib header unread, as PdfBox does"),
    # D-061, E4, D6 : une position négative est hors du fichier.
    ("position négative lue", "document/StructureCheck.kt",
     "        if (at < 0 || at >= source.length) return END",
     "        if (at >= source.length) return END",
     "ObjectCountTest#a position past the sign bit lies outside the file"),
    # Le flux de références décodé comme PdfBox le décode, et seulement ce qu'écrivent les producteurs.
    ("prédicteur ignoré", "document/XrefStreamEntries.kt",
     "        return { raw -> predictor.wrap(FlateInput(raw).buffered(DECODED_BLOCK_BYTES)) }",
     "        return { raw -> FlateInput(raw).buffered(DECODED_BLOCK_BYTES) }",
     "ObjectCountTest#reads a cross-reference stream whatever the encoding producers write"),
    ("Paeth lu comme Up", "document/XrefStreamEntries.kt",
     "                tag == PAETH -> paeth(left, above, aboveLeft)",
     "                tag == PAETH -> above",
     "ObjectCountTest#reads a cross-reference stream whatever the encoding producers write"),
    ("Sub lu comme aucun filtre", "document/XrefStreamEntries.kt",
     "                tag == SUB -> left",
     "                tag == SUB -> 0",
     "ObjectCountTest#reads a cross-reference stream whatever the encoding producers write"),
    ("Up lu comme aucun filtre", "document/XrefStreamEntries.kt",
     "                tag == UP -> above",
     "                tag == UP -> 0",
     "ObjectCountTest#reads a cross-reference stream whatever the encoding producers write"),
    ("moyenne lue comme Up", "document/XrefStreamEntries.kt",
     "                tag == AVERAGE -> (left + above) / 2",
     "                tag == AVERAGE -> above",
     "ObjectCountTest#reads a cross-reference stream whatever the encoding producers write"),
    ("lignes de largeur nulle non lues", "document/XrefStreamEntries.kt",
     "        if (row.isEmpty() && data.read() < 0) return",
     "        if (row.isEmpty()) return",
     "ObjectCountTest#reads every zero-width row unless the data is empty"),
    ("données vides lues", "document/XrefStreamEntries.kt",
     "        if (row.isEmpty() && data.read() < 0) return",
     "        if (row.isEmpty() && data.read() < -1) return",
     "ObjectCountTest#reads every zero-width row unless the data is empty"),
    ("type de largeur nulle pris pour libre", "document/XrefStreamEntries.kt",
     "                val type = if (widths[0] == 0) 1 else field(0)",
     "                val type = field(0)",
     "ObjectCountTest#reads every zero-width row unless the data is empty"),
    ("flux Flate coupé jeté", "document/XrefStreamEntries.kt",
     "                if (read < 0) ended = true else inflater.setInput(compressed, 0, read)",
     "                if (read < 0) throw java.io.EOFException() else inflater.setInput(compressed, 0, read)",
     "ObjectCountTest#a cut Flate stream counts the rows decoded before the cut"),
    ("filtre inconnu suivi", "document/XrefStreamEntries.kt",
     "            is PdfValue.Name -> filter.name == FLATE || return null",
     "            is PdfValue.Name -> filter.name == FLATE",
     "ObjectCountTest#does not follow a stream it does not decode, and keeps to its Size"),
    ("paramètres indirects pris pour aucun", "document/XrefStreamEntries.kt",
     "        if (parameters == PdfValue.Other || shape == PdfValue.Other) return null",
     "        if (shape == PdfValue.Other) return null",
     "ObjectCountTest#does not follow a stream it does not decode, and keeps to its Size"),
    # Les paramètres du filtre lus comme `Filter.getDecodeParams` (D-060, R3 de F1 à F4).
    ("forme de filtre indirecte prise pour aucune", "document/XrefStreamEntries.kt",
     "        if (parameters == PdfValue.Other || shape == PdfValue.Other) return null",
     "        if (parameters == PdfValue.Other) return null",
     "ObjectCountTest#does not follow a stream it does not decode, and keeps to its Size"),
    ("élément de paramètres indirect pris pour aucun", "document/XrefStreamEntries.kt",
     "                PdfValue.Other -> null",
     "                PdfValue.Other -> emptyMap()",
     "ObjectCountTest#does not follow a stream it does not decode, and keeps to its Size"),
    ("/DP ignoré", "document/XrefStreamEntries.kt",
     "        val parameters = dictionary[DP] ?: dictionary[DECODE_PARMS] ?: return emptyMap()",
     "        val parameters = dictionary[DECODE_PARMS] ?: return emptyMap()",
     "ObjectCountTest#reads the parameters of the filter as PdfBox does"),
    ("/DecodeParms lu avant /DP", "document/XrefStreamEntries.kt",
     "        val parameters = dictionary[DP] ?: dictionary[DECODE_PARMS] ?: return emptyMap()",
     "        val parameters = dictionary[DECODE_PARMS] ?: dictionary[DP] ?: return emptyMap()",
     "ObjectCountTest#reads the parameters of the filter as PdfBox does"),
    ("/F ignoré pour la forme des filtres", "document/XrefStreamEntries.kt",
     "        val shape = dictionary[F] ?: dictionary[FILTER]",
     "        val shape = dictionary[FILTER]",
     "ObjectCountTest#reads the parameters of the filter as PdfBox does"),
    ("dictionnaire appliqué sous un tableau de filtres", "document/XrefStreamEntries.kt",
     "            shape is PdfValue.Name && parameters is PdfValue.Dictionary -> parameters.entries",
     "            parameters is PdfValue.Dictionary -> parameters.entries",
     "ObjectCountTest#reads the parameters of the filter as PdfBox does"),
    ("tableau de paramètres appliqué sous un nom", "document/XrefStreamEntries.kt",
     "            shape is PdfValue.Array && parameters is PdfValue.Array -> when",
     "            parameters is PdfValue.Array -> when",
     "ObjectCountTest#reads the parameters of the filter as PdfBox does"),
    # La mémoire de travail (D-060, décision 4) : un plafond relatif à la taille, que PdfBox reçoit en entier, nommé
    # refus quand il borne avant la place, relevé à l'ouverture, au plan et à l'enregistrement.
    ("plafond relatif jamais donné à PdfBox", "write/Workspace.kt",
     "PdfMemory(scratch, space.allocatableBytes(directory, wanted = ceiling.ceiling), ceiling, mainMemoryBytes)",
     "PdfMemory(scratch, space.allocatableBytes(directory, wanted = ceiling.ceiling), Limit(ceiling.kind, Long.MAX_VALUE), mainMemoryBytes)",
     "CeilingsTest#aDecompressionBombIsRefusedByThePlanForItsWorkingMemory"),
    ("mémoire principale hors du plafond", "document/PdfMemory.kt",
     "        val main = minOf(mainMemoryBytes, ceiling.ceiling)",
     "        val main = mainMemoryBytes",
     # Les sondes tournent sans mémoire principale, où ce sabotage ne change rien : la bombe de `CeilingsTest` y reste
     # refusée. Ce test l'ouvre sous la mémoire principale de la production, où `MemoryUsageSetting` relèverait le
     # stockage à elle.
     "DocumentOpenerTest#aBombIsRefusedForItsCeilingUnderTheMainMemoryOfProduction"),
    ("plafond relatif qui ne borne jamais", "document/PdfMemory.kt",
     "        ceilingBinds = ceiling.ceiling <= room",
     "        ceilingBinds = false",
     "CeilingsTest#aDecompressionBombIsRefusedByThePlanForItsWorkingMemory"),
    ("plafond relatif qui borne toujours", "document/PdfMemory.kt",
     "        ceilingBinds = ceiling.ceiling <= room",
     "        ceilingBinds = true",
     "SpaceTest#anOpeningThatOverflowsBeyondTheRoomStopsAtItsCeiling"),
    ("plafond égal à la place pris pour elle", "document/PdfMemory.kt",
     "        ceilingBinds = ceiling.ceiling <= room",
     "        ceilingBinds = ceiling.ceiling < room",
     "WatchedScratchTest#a ceiling equal to the room binds"),
    ("plafond nommé avant le disque plein", "document/WatchedScratch.kt",
     "            failure.meansDiskFull() -> DiskFullException(failure)" + NL
     + "            failure.message != SCRATCH_FULL -> throw failure" + NL
     + "            memory.ceilingBinds -> TooLargeException(memory.ceiling.exceeded, failure)",
     "            memory.ceilingBinds -> TooLargeException(memory.ceiling.exceeded, failure)" + NL
     + "            failure.meansDiskFull() -> DiskFullException(failure)" + NL
     + "            failure.message != SCRATCH_FULL -> throw failure",
     "DocumentOpenerTest#aDiskThatFillsDuringTheAnalysisIsAFullDiskNeverARefusal"),
    ("refus de mémoire laissé à l'échec", "job/DocumentTask.kt",
     "            Outcome.Refused(listOf(exceeded.exceeded))",
     "            throw exceeded",
     "CeilingsTest#aDecompressionBombIsRefusedByThePlanForItsWorkingMemory"),
    ("manque avalé au plan non relevé", "document/DocumentOpener.kt",
     "                checkReads()" + NL + "                checkRoom()",
     "                checkReads()",
     "CeilingsTest#aWorkingMemoryOutgrownDuringThePlanIsRefusedEvenIfSwallowed"),
    ("flux comptés sans la passe", "document/Limits.kt",
     "Admission.Admitted(working.of(size, count.filed))",
     "Admission.Admitted(working.of(size, null))",
     "LimitsTest#an admitted document is given the ceiling of its working memory"),
    ("flux non bornés par la taille", "document/Limits.kt",
     "        val streams = minOf(filed ?: Long.MAX_VALUE, inputBytes / MIN_STREAM_BYTES)",
     "        val streams = filed ?: (inputBytes / MIN_STREAM_BYTES)",
     "LimitsTest#the working ceiling grows with the size and the streams of a document"),
    ("flux comptés un octet chacun", "document/Limits.kt",
     "plusSaturated (streams timesSaturated PAGE_BYTES))",
     "plusSaturated streams)",
     "LimitsTest#the working ceiling grows with the size and the streams of a document"),
    ("flux comptés un octet chacun, de bout en bout", "document/Limits.kt",
     "plusSaturated (streams timesSaturated PAGE_BYTES))",
     "plusSaturated streams)",
     "CeilingsTest#thousandsOfSmallStreamsFitTheWorkingMemoryThatCountsThem"),
    ("produit qui déborde", "document/Saturating.kt",
     "    return if (other != 0L && this > Long.MAX_VALUE / other) Long.MAX_VALUE else this * other",
     "    return this * other",
     "SaturatingTest#sums and products stop at the largest Long instead of overflowing"),
    ("produit négatif saturé en silence", "document/Saturating.kt",
     "    require(this >= 0 && other >= 0) { \"une taille négative : $this × $other\" }",
     "    require(true) { \"une taille négative : $this × $other\" }",
     "SaturatingTest#a negative size is a programming error"),
    ("borne de décodage du flux de références ignorée", "document/XrefStreamEntries.kt",
     "        decodesTooMuch = !budget.spend(row.size)",
     "        decodesTooMuch = false",
     "ObjectCountTest#decodes a cross-reference stream no further than its bound"),
    ("borne de décodage atteinte prise pour dépassée", "document/XrefStreamEntries.kt",
     "        return remaining >= 0",
     "        return remaining > 0",
     "ObjectCountTest#decodes a cross-reference stream no further than its bound"),
    ("borne de décodage par flux, pas pour la chaîne", "document/ObjectCount.kt",
     "section.isStream -> when (XrefStreamEntries.read(source, section.dictionary, entries, this, decoding)) {",
     "section.isStream -> when (XrefStreamEntries.read(source, section.dictionary, entries, this, DecodingBudget(decodedBytes))) {",
     "ObjectCountTest#bounds the decoding of the whole chain, not of each stream"),
    ("décodage excessif pris pour une table non suivie", "document/ObjectCount.kt",
     "                    decodesTooMuch = true",
     "                    decodesTooMuch = false",
     "LimitsTest#a cross-reference stream that decodes beyond any working ceiling is refused with the others"),
    # Les plafonds selon le tas (D-061, E3.5).
    ("plafonds en simple proportion du tas", "document/Limits.kt",
     "        val share = (heapBytes - Limits.HEAP_RESERVE_BYTES).coerceAtLeast(0)" + NL
     + "        val whole = Limits.REFERENCE_HEAP_BYTES - Limits.HEAP_RESERVE_BYTES",
     "        val share = heapBytes" + NL + "        val whole = Limits.REFERENCE_HEAP_BYTES",
     "LimitsTest#the ceilings follow the heap below the reference only"),
    ("plafonds abaissés arrondis vers le haut", "document/Limits.kt",
     "ceiling % whole * share / whole)",
     "(ceiling % whole * share + whole - 1) / whole)",
     "LimitsTest#the ceilings follow the heap below the reference only"),
    ("plafonds qui montent au-dessus de la référence", "document/Limits.kt",
     "        if (heapBytes >= Limits.REFERENCE_HEAP_BYTES) return this",
     "        if (heapBytes > 2 * Limits.REFERENCE_HEAP_BYTES) return this",
     "LimitsTest#the ceilings follow the heap below the reference only"),
    ("plafond abaissé à zéro", "document/Limits.kt",
     "ceiling % whole * share / whole).coerceAtLeast(1)",
     "ceiling % whole * share / whole)",
     "LimitsTest#a heap under the reserve keeps ceilings of one, and huge ceilings do not overflow"),
    # La règle éprouvée contre les besoins mesurés : seul ce test sait ce que coûte un plafond.
    ("réserve du tas réduite de moitié", "document/Limits.kt",
     "    const val HEAP_RESERVE_BYTES = 24 * MIB",
     "    const val HEAP_RESERVE_BYTES = 12 * MIB",
     "LimitsTest#each measured need, lowered with its ceiling, keeps the margin of two on every heap"),
    ("plafond d'objets monté sans mesure", "document/Limits.kt",
     "        objects = 150_000,",
     "        objects = 200_000,",
     "LimitsTest#each measured need, lowered with its ceiling, keeps the margin of two on every heap"),
    ("borne de décodage prise au plafond du document", "document/Limits.kt",
     "    private fun largestWorking(size: Long) = working.of(size, filed = objects.ceiling)",
     "    private fun largestWorking(size: Long) = working.of(size, filed = null)",
     "LimitsTest#a cross-reference stream that decodes beyond any working ceiling is refused with the others"),
]]

# La progression en millièmes de l'étape (D-060, décision 8) : ses phases et leurs parts, le contrat d'une progression
# (porte de la tâche et adaptateur de l'outil), ce que compte chaque phase, le total sur un `Done`.
PROGRESSION = [Sabotage(*entry) for entry in [
    ("recul ou redite envoyés", "job/StepProgress.kt",
     "        if (value > reported) {",
     "        if (value != reported) {",
     "nothing goes back, and a value already reported is not reported again"),
    ("estimation hors de sa phase", "job/StepProgress.kt",
     "(done.coerceIn(0, total).toDouble() / total)",
     "(done.toDouble() / total)",
     "a count beyond its estimate stays within its phase"),
    ("total nul pris pour une phase à faire", "job/StepProgress.kt",
     "val value = if (total <= 0) end else",
     "val value = if (total <= 0) start else",
     "an empty total gives the whole phase"),
    ("phase hors de l'étape acceptée", "job/StepProgress.kt",
     "        val start = checkNotNull(starts[phase]) { \"phase $phase hors de l'étape\" }",
     "        val start = starts[phase] ?: 0",
     "a phase outside the step is a programming error"),
    ("total de l'étape redit", "job/StepProgress.kt",
     "        if (reported < TOTAL) {",
     "        if (true) {",
     "a done step reports its total once"),
    ("parts de check égales", "job/StepProgress.kt",
     "listOf(Phase.COPY to 1, Phase.OPEN to 92, Phase.MEASURE to 7)",
     "listOf(Phase.COPY to 1, Phase.OPEN to 1, Phase.MEASURE to 1)",
     "check shares its total between the copy, the opening and the measures as measured"),
    ("ouverture de run à part égale", "job/StepProgress.kt",
     "            Phase.OPEN to 62,",
     "            Phase.OPEN to 8,",
     "run shares its total between its eight phases as measured"),
    ("Done sans son total", "job/DocumentTask.kt",
     "also { if (it is Outcome.Done) progress.complete() }",
     "also { if (it is Outcome.Done) progress.hashCode() }",
     "FrontierTest#aDoneRunEndsAtItsTotalInEachSaveMode"),
    ("outil hors de son contrat", "job/DocumentTask.kt",
     "            if (rule.admit(done, total)) progress.advance(Phase.MODIFY, done.toLong(), total.toLong())",
     "            progress.advance(Phase.MODIFY, done.toLong(), total.toLong())",
     "FrontierTest#aProgressBeyondItsTotalIsAProgrammingError"),
    ("redite envoyée par la porte", "service/ProgressGate.kt",
     "        if (!rule.admit(done, total) || closed) return",
     "        rule.admit(done, total)" + NL + "        if (closed) return",
     "ProgressGateTest#the same unit twice is sent once"),
    # La porte retient ce que l'intervalle arrête, et l'envoie à sa fin ; rien après l'issue.
    ("retenue jamais envoyée", "service/ProgressGate.kt",
     "            if (held == null) time.later(last + intervalMillis - now) { flush(after = last) }" + NL,
     "",
     "ProgressGateTest#a unit held back by the interval is sent at its end"),
    ("un rendez-vous par retenue", "service/ProgressGate.kt",
     "            if (held == null) time.later(last + intervalMillis - now) { flush(after = last) }",
     "            time.later(last + intervalMillis - now) { flush(after = last) }",
     "ProgressGateTest#units held back in one interval are sent once, as the latest"),
    ("vieux rendez-vous tenu", "service/ProgressGate.kt",
     "        if (sentAt == after) sendNow(done, total, time.now())",
     "        sendNow(done, total, time.now())",
     "ProgressGateTest#a meeting planned before a later send sends nothing early"),
    ("retenue gardée à la fermeture", "service/ProgressGate.kt",
     "        closed = true" + NL + "        held = null",
     "        closed = true",
     "ProgressGateTest#nothing is sent once the gate is closed"),
    ("porte rouverte par une progression", "service/ProgressGate.kt",
     "        if (!rule.admit(done, total) || closed) return",
     "        if (!rule.admit(done, total)) return",
     "ProgressGateTest#nothing is sent once the gate is closed"),
    ("porte laissée ouverte à l'issue", "service/RunningJob.kt",
     "        progress.close()" + NL,
     "",
     "FrontierTest#aProgressHeldBackIsNeverSentAfterTheOutcome"),
    ("progression en recul admise", "job/ProgressRule.kt",
     "        check(done >= this.done) { \"progression en recul : ${this.done} puis $done\" }",
     "",
     "ProgressGateTest#a progress that goes back is a programming error"),
    ("total changé admis", "job/ProgressRule.kt",
     "        check(this.total == UNSET || total == this.total) { \"total changé : ${this.total} puis $total\" }",
     "",
     "ProgressGateTest#a total that changes is a programming error"),
    ("progression au-delà de son total admise", "job/ProgressRule.kt",
     "        check(total >= 0 && done in 0..total) { \"progression $done sur $total\" }",
     "        check(total >= 0 && done >= 0) { \"progression $done sur $total\" }",
     "ProgressGateTest#units outside their total are a programming error"),
    ("copie non comptée", "job/InputCopy.kt",
     "                if (regular) meter.advance(size, status.st_size)" + NL,
     "",
     "InputCopyTest#aCopyAndItsRereadingCountTheirBytesUpToTheLast"),
    ("tube compté sur une taille qu'il ne dit pas", "job/InputCopy.kt",
     "                if (regular) meter.advance(size, status.st_size)",
     "                meter.advance(size, status.st_size)",
     "InputCopyTest#anEndlessPipeIsReadNoFurtherThanItsCeiling"),
    ("relecture non comptée", "job/InputCopy.kt",
     "                meter.advance(size, length)" + NL,
     "",
     "InputCopyTest#aCopyAndItsRereadingCountTheirBytesUpToTheLast"),
    ("empreinte d'avant tue", "write/SavePlan.kt",
     "        scope.fingerprinted()" + NL,
     "",
     "SavePlanTest#an incremental save reports its fingerprints, then the bytes it writes up to the last"),
    ("octets d'un ajout comptés en partie", "write/IncrementalWriter.kt",
     "            count += length" + NL + "            written(count)",
     "            count += length",
     "SavePlanTest#an incremental save reports its fingerprints, then the bytes it writes up to the last"),
    ("écriture d'un ajout comptée sur sa révision", "write/SavePlan.kt",
     "            return SaveSize(outputBytes, revisionBytes, writeUnits = outputBytes)",
     "            return SaveSize(outputBytes, revisionBytes, writeUnits = revisionBytes)",
     "SavePlanTest#an incremental save counts its input, the revision of what the tool announces and what it adds"),
    ("objets d'une réécriture non comptés", "write/FullWriter.kt",
     "            if (bytes === COSWriter.OBJ) written(++objects)",
     "            if (bytes === COSWriter.OBJ) objects++",
     "FullWriterTest#it counts each object it writes, as the bound counted them and as the table describes them"),
    ("objets comptés à chaque écriture", "write/FullWriter.kt",
     "            if (bytes === COSWriter.OBJ) written(++objects)",
     "            written(++objects)",
     "FullWriterTest#it counts each object it writes, as the bound counted them and as the table describes them"),
    ("objets de la borne pris aux racines", "write/WrittenSize.kt",
     "            return FullSaveSize(bytes, objects = size.queued.size.toLong())",
     "            return FullSaveSize(bytes, objects = roots.size.toLong())",
     "SavePlanTest#a full save reports the objects it writes, up to those its bound counted"),
]]

# Le service réel et son répartiteur (D-060, décision 9). Le manifeste, hors des sources du banc, a le contrôle négatif
# de sa garde (tools/check-guards-negative-control.py) ; `EngineServiceTest` regarde le processus où il tourne.
HEAP_BOMB = "aDocumentThatExhaustsTheHeapFailsAndTheNextTaskRunsInAFreshEngine"
SERVICE = [Sabotage(*entry) for entry in [
    ("rotation de la demande figée", "service/Tools.kt",
     "            Rotate(request.rotation),",
     "            Rotate(com.pdftech.pdf_tech.engine.contract.Rotation.QUARTER),",
     "eachRotationTurnsEveryPageByWhatItAsksInThePdfProcess"),
    ("modification de Pivoter non dite à la garde", "service/Tools.kt",
     "            Modification(setOf(ModificationKind.ROTATE)),",
     "            Modification(emptySet()),",
     "aDocumentWhoseRightsForbidAssemblingIsRefusedAtThePlan"),
    ("Pivoter hors de ses plafonds", "service/Tools.kt",
     "            rotate,",
     "            com.pdftech.pdf_tech.engine.document.ToolLimits(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE,"
     " Long.MAX_VALUE, Long.MAX_VALUE, Limits.ROTATE.working),",
     "ToolsTest#Pivoter is judged as a rotation and held to the ceilings of Pivoter"),
    ("Pivoter aux plafonds de la référence, quel que soit le tas", "service/Tools.kt",
     "    private val rotate = Limits.ROTATE.forHeap(heapBytes)",
     "    private val rotate = Limits.ROTATE.forHeap(heapBytes).let { Limits.ROTATE }",
     "ToolsTest#on a smaller heap, Pivoter is held to its lowered ceilings"),
    # La bombe du tas (D-061, E1, point 5) : le chemin du manque de mémoire, par PdfBox dans le vrai service.
    ("tas épuisé pris pour un fichier mal formé", "document/DocumentOpener.kt",
     "    } catch (expected: StackOverflowError) {\n        malformed",
     "    } catch (expected: VirtualMachineError) {\n        malformed",
     HEAP_BOMB),
    ("tas épuisé dit interne", "service/Ends.kt",
     "    ended(JobEnd.Failed(Failure.OutOfMemory))",
     "    ended(JobEnd.Failed(Failure.Internal))",
     HEAP_BOMB),
    ("tas épuisé laissé vivant, par PdfBox", "client/EngineJobs.kt",
     "                if (result.exhaustsEngine) link.stop(StopCause.Exhausted)",
     "                result.hashCode()",
     HEAP_BOMB),
]]

# Chaque sabotage d'une partie de ce que juge la matrice, un seul test : la matrice entière doit le voir. Celle du
# corpus versionné, qui couvre chaque famille ; le corpus réel n'a pas à tout couvrir, et peut manquer à l'émulateur.
MATRIX = "everyCaseOfTheVersionedCorpusEndsAsAnOutcomeTheOracleAdmits"
MATRICE = [Sabotage(*entry) for entry in [
    ("signé réécrit au lieu d'un ajout", "document/Guard.kt",
     "            signatures.signed -> Verdict.Allowed(SaveMode.INCREMENTAL,",
     "            signatures.signed -> Verdict.Allowed(SaveMode.FULL,",
     MATRIX),
    ("historique gardé non dit", "document/Guard.kt",
     "                PlanTerms(consequences = setOf(Consequence.HistoryKept) + lost),",
     "                PlanTerms(consequences = lost),",
     MATRIX),
    ("refus dans le désordre", "document/Guard.kt",
     "        return if (reasons.isEmpty()) allowed(facts) else Verdict.Refused(reasons)",
     "        return if (reasons.isEmpty()) allowed(facts) else Verdict.Refused(reasons.reversed())",
     MATRIX),
    ("première page seule tournée", "pages/Rotate.kt",
     "            page.setInt(COSName.ROTATE, turned[index])",
     "            if (index == 0) page.setInt(COSName.ROTATE, turned[index])",
     MATRIX),
    ("dernière unité retenue par la porte", "service/ProgressGate.kt",
     "        if (done == total || last == null || now - last >= intervalMillis) {",
     "        if (last == null || now - last >= intervalMillis) {",
     MATRIX),
    ("partie de la sortie laissée dans out/", "write/PendingOutput.kt",
     "        if (!part.renameTo(target)) throw IOException(\"sortie impossible à nommer\")",
     "        if (!part.copyTo(target).exists()) throw IOException(\"sortie impossible à nommer\")",
     MATRIX),
    ("sortie écrite aussi hors de l'espace", "write/PendingOutput.kt",
     "        committed = true",
     "        committed = true" + NL +
     "        target.copyTo(File(target.parentFile!!.parentFile!!.parentFile!!, target.name), overwrite = true)",
     MATRIX),
    # Le cache reste regardé, hors du seul dossier qu'ART y écrit lui-même (E3.3) : out/ → espace → work →
    # no_backup → dossier de l'appli, dont cache/ est un enfant.
    ("sortie écrite aussi dans le cache", "write/PendingOutput.kt",
     "        committed = true",
     "        committed = true" + NL +
     "        target.copyTo(File(generateSequence(target, File::getParentFile).elementAt(5), \"cache/\" + target.name),"
     " overwrite = true)",
     MATRIX),
    ("place toujours manquante", "write/DiskSpace.kt",
     "        surely(volume.usableBytes(directory)).takeIf { it >= wanted } ?: android.allocatableBytes(directory, wanted)",
     "        0L",
     MATRIX),
    ("Pivoter bloqué sur un long document", "pages/Rotate.kt",
     "        val pages = pagesOf(document, scope::checkpoint)",
     "        val pages = pagesOf(document, scope::checkpoint).also { if (it.size > 200) Thread.sleep(60_000) }",
     MATRIX),
]]
# La page dont PdfRenderer ne voit pas la révision (D-061, E4) garde ses dimensions : p6/signe-hybride, tourné d'un
# quart de tour, ne se voit tourner qu'hors d'Android 11 à 15. Le banc se joue sur l'API 34.
MATRICE += [Sabotage(*entry, sources=TEST_SOURCES) for entry in [
    ("révision cachée attendue tournée", "service/PivoterMatrixTest.kt",
     "index in hidden -> page.also {",
     "index in emptySet<Int>() -> page.also {",
     MATRIX),
    # La page 1 de p6/signe-hybride, compressée dans sa section hybride, la signature l'a redéfinie en clair : le
    # PDFium d'Android 11 à 15 garde la première déclaration, PdfBox la dernière.
    ("première déclaration compressée oubliée", "pages/HiddenRevisions.kt",
     "cos.xrefTable.keys.filter { it.number in stored }",
     "cos.xrefTable.filterValues { it < 0 }.keys",
     MATRIX),
]]

# Les familles (D-061, E1) : le tube, puis l'annulation par le binder du service, chacune son test ; ceux du corpus
# versionné, qui a chaque famille (le corpus réel n'en a qu'une, et peut manquer à l'émulateur).
PIPES = "throughAPipeEachVersionedFamilyEndsAsThroughAFile"
CANCELS = "eachVersionedFamilyCancelledAtEachPhaseEndsWithinASecondAndLeavesNothingBehind"
FAMILLES = [Sabotage(*entry) for entry in [
    ("tube amputé du dernier octet de chaque morceau plein", "job/InputCopy.kt",
     "            return reading { Os.read(descriptor, buffer, 0, buffer.size) }",
     "            return reading { Os.read(descriptor, buffer, 0, buffer.size) }"
     ".let { if (it == buffer.size) it - 1 else it }",
     PIPES),
    ("annulation ignorée par le service", "service/EngineBinder.kt",
     "    override fun cancel(id: Long) = table.cancel(id)",
     "    override fun cancel(id: Long) = Unit",
     CANCELS),
    ("annulation qui arrête :pdf", "service/EngineBinder.kt",
     "    override fun cancel(id: Long) = table.cancel(id)",
     "    override fun cancel(id: Long) = Process.killProcess(Process.myPid())",
     CANCELS),
    ("issue d'une annulation retardée", "service/ToolLane.kt",
     "        if (job.isCancelled && !end.exhaustsEngine) JobEnd.Cancelled else end",
     "        if (job.isCancelled && !end.exhaustsEngine) JobEnd.Cancelled.also { Thread.sleep(1_500) } else end",
     CANCELS),
    ("point d'annulation muet", "service/RunningJob.kt",
     "        if (cancelled.get()) throw JobCancelledException()",
     "        cancelled.get()",
     CANCELS),
    ("partie de la sortie laissée par une annulation", "write/PendingOutput.kt",
     "            if (!committed) part.delete()",
     "            if (!committed) part.exists()",
     CANCELS),
]]

# L'annulation au cœur de chaque phase (D-061, E1, point 4) : ce qu'une tâche annulée ferme et efface.
HEART = "eachCaseCancelledInTheHeartOfEachPhaseLeavesByTheCancellationAndLeavesNothingBehind"
COEUR = [Sabotage(*entry) for entry in [
    ("copie laissée ouverte avant l'ouverture", "job/DocumentTask.kt",
     "            is Copying.Copied -> copying.input.use { copy ->",
     "            is Copying.Copied -> copying.input.let { copy ->",
     HEART),
    ("copie laissée ouverte par un refus d'avant PdfBox", "job/DocumentTask.kt",
     "            is Copying.Copied -> copying.input.use { copy ->",
     "            is Copying.Copied -> copying.input.let { copy ->",
     "aDocumentRefusedBeforePdfBoxLeavesNothingOpen"),
    ("copie gardée laissée ouverte par sa relecture", "job/InputCopy.kt",
     "            if (reopened == null) file.close()",
     "            if (reopened == null) Unit",
     HEART),
    ("copie interrompue laissée ouverte", "job/InputCopy.kt",
     "                file.close()\n                part.delete()",
     "                part.delete()",
     HEART),
    ("copie interrompue laissée dans input/", "job/InputCopy.kt",
     "                file.close()\n                part.delete()",
     "                file.close()\n                part.exists()",
     HEART),
    # Pas de sabotage de la mémoire de travail que ferme l'ouverture : PdfBox la donne à son document dès la
    # construction de l'analyseur, et ferme celui-ci sur toute exception de l'analyse (`PDFParser.parse`, relu par
    # javap). Sa fermeture par l'ouverture est une seconde garde, que rien ne peut voir (D-061).
    ("annulation avalée par l'ouverture", "document/DocumentOpener.kt",
     "            checkpoint()\n            reads.failure?.let { throw it }",
     "            reads.failure?.let { throw it }",
     HEART),
    ("empreinte d'un flux sans point d'annulation", "write/ChangeTracker.kt",
     "                while (read >= 0) {\n                    checkpoint()\n",
     "                while (read >= 0) {\n",
     HEART),
    ("partie de la sortie laissée par une annulation", "write/PendingOutput.kt",
     "            if (!committed) part.delete()",
     "            if (!committed) part.exists()",
     HEART),
    ("écriture d'une réécriture complète sans point d'annulation", "write/PendingOutput.kt",
     "            checkpoint()\n            if (length > limitBytes - written)",
     "            if (length > limitBytes - written)",
     HEART),
    ("écriture d'une sortie sans point d'annulation", "write/PendingOutput.kt",
     "            checkpoint()\n            if (length > limitBytes - written)",
     "            if (length > limitBytes - written)",
     "WorkspaceTest#an output checks for cancellation before each write and its count"),
    ("annulation d'une écriture après son compte", "write/PendingOutput.kt",
     "            checkpoint()\n            if (length > limitBytes - written) throw OutputOverrunException(limitBytes)\n"
     "            written += length",
     "            if (length > limitBytes - written) throw OutputOverrunException(limitBytes)\n"
     "            written += length\n            checkpoint()",
     "WorkspaceTest#an output checks for cancellation before each write and its count"),
]]

CORPUS_SIZES = "SaveSizeOnTheCorpusTest"

REVISION = [Sabotage(*entry) for entry in [
    ("révision comptée sans les objets qu'elle récrit", "write/SavePlan.kt",
     "SaveSize.ofRevision(inputBytes, written plusSaturated revision.addedBytes)",
     "SaveSize.ofRevision(inputBytes, revision.addedBytes)",
     CORPUS_SIZES),
    ("révision comptée comme une réécriture complète", "write/SavePlan.kt",
     "val written = WrittenSize.ofRevision(document, graph, predicted, encrypts, checkpoint)",
     "val written = WrittenSize.ofFullSave(document, encrypts, checkpoint).bytes",
     CORPUS_SIZES),
    ("flux compté sans ses données", "write/WrittenSize.kt",
     "dictionaryBytes(base) plusSaturated STREAM_BYTES plusSaturated rawBytes(base) plusSaturated streamCipherBytes",
     "dictionaryBytes(base) plusSaturated STREAM_BYTES plusSaturated streamCipherBytes",
     CORPUS_SIZES),
    ("marge d'un objet décuplée", "write/WrittenSize.kt",
     "private const val OBJECT_BYTES = 104L",
     "private const val OBJECT_BYTES = 1_040L",
     CORPUS_SIZES),
    ("annonce de Pivoter vide", "pages/Rotate.kt",
     "return Revision(pages, ROTATE_BYTES * pages.size)",
     "return Revision(emptyList(), ROTATE_BYTES * pages.size)",
     CORPUS_SIZES),
]]

# Le besoin en tas cherché par le lest (D-061, E3.3) : un outil de mesure, sous TEST_SOURCES, que trompe un essai mal
# lu ou une dichotomie fausse. Le lest du service, lui, se garde à la mesure : un lest que le tas échantillonné ne
# compte pas trouble l'essai (le sabotage « lest non tenu accepté » montre que cette garde est lue).
LEST = [Sabotage(*entry, sources=TEST_SOURCES) for entry in [
    # Une étape arrêtée par le manque de mémoire qu'Android déguise (D-061, E5) a manqué de mémoire, pas troublé l'essai.
    ("tas déguisé pris pour un trouble de l'essai", "measure/Fiche.kt",
     "        thrown.meansOutOfMemory() -> OUT_OF_MEMORY" + NL,
     "",
     "aStageStoppedByALackOfMemoryInDisguiseRanOutOfMemory"),
    ("dichotomie hors des pas du lest", "measure/HeapNeed.kt",
     "val middle = (passing + failing) / 2 / STEP_MIB * STEP_MIB",
     "val middle = (passing + failing) / 2",
     "aHeapThatIsNotAMultipleOfTheStepIsSearchedUpToItsUpperStep"),
    ("recherche arrêtée à deux pas", "measure/HeapNeed.kt",
     "while (failing - passing > STEP_MIB) {",
     "while (failing - passing > 2 * STEP_MIB) {",
     "eachNeedIsFoundWithinOneStepAboveItInAtMostSevenTrialsOnA256MibHeap"),
    ("sans essai à vide", "measure/HeapNeed.kt",
     "when (val first = trial(0)) {",
     "when (val first: Trial = Trial.Passed) {",
     "aDocumentThatFailsWithoutBallastIsBeyondTheHeap"),
    ("lest refusé pris pour un trouble", "measure/HeapNeed.kt",
     "fiche.optBoolean(Fiche.BALLAST_REFUSED) -> Trial.OutOfMemory",
     "false -> Trial.OutOfMemory",
     "aFicheSaysWhatTheTrialGave"),
    ("manque de mémoire de la mesure pris pour un trouble", "measure/HeapNeed.kt",
     "fiche.optBoolean(Fiche.MEASUREMENT_OUT_OF_MEMORY) -> Trial.OutOfMemory",
     "false -> Trial.OutOfMemory",
     "aFicheSaysWhatTheTrialGave"),
    ("lest non tenu accepté", "measure/HeapNeed.kt",
     "heap < ballast -> Trial.Disturbed(",
     "false -> Trial.Disturbed(",
     "aBallastTheSampledHeapDoesNotCountWasNotHeldAndDisturbsTheTrial"),
    ("manque de mémoire pris pour un trouble", "measure/HeapNeed.kt",
     "Fiche.OUT_OF_MEMORY in outcomes -> Trial.OutOfMemory",
     "false -> Trial.OutOfMemory",
     "aFicheSaysWhatTheTrialGave"),
    ("marge de deux stricte", "measure/HeapNeed.kt",
     "override fun holds(margin: Int): Boolean = margin * needMiB <= heapMiB",
     "override fun holds(margin: Int): Boolean = margin * needMiB < heapMiB",
     "theMarginOfTwoHoldsUpToHalfTheHeapAndTheWholeHeapUpToIt"),
    ("marge de deux pour tout document", "measure/HeapNeed.kt",
     "override fun holds(margin: Int): Boolean = margin * needMiB <= heapMiB",
     "override fun holds(margin: Int): Boolean = 2 * needMiB <= heapMiB",
     "theMarginOfTwoHoldsUpToHalfTheHeapAndTheWholeHeapUpToIt"),
]]

# La livraison de l'entrée et la relance de `:pdf` (D-061, E3.4) : le fournisseur du corpus, ce qu'il sert et comment
# (`CorpusProviderTest`, l'APK ordinaire) ; puis les mesures (l'APK des mesures) : la copie de chaque livraison, qui
# doit voir un tube tronqué, une empreinte qui dépend de la livraison et des termes du plan faux, et la relance, qui
# doit voir un plan d'après l'arrêt fait par le même `:pdf`.
COPY_FINGERPRINT = "PartEMeasuresTest#eachDeliveryOfADocumentGivesItsPlanTheSameFingerprint"
PROVIDER = "measure/CorpusProvider.kt"
TRUNCATED_PIPE = ("FileInputStream(file).use { it.copyTo(FileOutputStream(write.fileDescriptor), CHUNK_BYTES) }",
                  "FileOutputStream(write.fileDescriptor).write(file.readBytes().let { it.copyOf(it.size - 1) })")
LIVRAISON = [Sabotage(*entry, sources=TEST_SOURCES) for entry in [
    ("fournisseur hors du corpus poussé", PROVIDER,
     "roots.none { file.startsWith(it) } ||",
     "false ||",
     "aNameThatLeavesThePushedCorpusIsRefusedByEachProvidedWay"),
    ("livraisons du fournisseur ouvertes en direct", PROVIDER,
     "checkNotNull(context.contentResolver.openFileDescriptor(CorpusProvider.uri(context, way, name), \"r\"))",
     "checkNotNull(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))",
     "aNameThatLeavesThePushedCorpusIsRefusedByEachProvidedWay"),
    ("fournisseur en écriture", PROVIDER,
     "if (mode != \"r\") throw",
     "if (false) throw",
     "onlyReadingIsServed"),
    ("tube servi en fichier", PROVIDER,
     "Delivery.PROVIDED_PIPE -> streamed(file)",
     "Delivery.PROVIDED_PIPE -> ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)",
     "eachDeliveryGivesTheBytesOfTheFileThePipeThroughAPipe"),
    ("tube sans son dernier octet", PROVIDER, *TRUNCATED_PIPE,
     "eachDeliveryGivesTheBytesOfTheFileThePipeThroughAPipe"),
    ("tube sans son dernier octet, à la mesure", PROVIDER, *TRUNCATED_PIPE, COPY_FINGERPRINT),
    ("empreinte qui dépend de la livraison", "measure/MeasureService.kt",
     "\"${plan.fingerprint.size} ${plan.fingerprint.sha256}\"",
     "\"${plan.fingerprint.size} ${plan.fingerprint.sha256} ${request.conditions.delivery}\"",
     COPY_FINGERPRINT),
    ("relance sans arrêt de :pdf", "service/RelaunchMeasuresTest.kt",
     "if (afterStop) stopEngine()",
     "if (afterStop) Unit",
     "RelaunchMeasuresTest#eachPlanAfterAStoppedPdfIsMadeByAFreshPdf"),
]] + [
    # Le plan de chaque livraison jugé par ses termes (`PivoterOracle.plans`) : la garde qui tait l'historique gardé.
    Sabotage("historique gardé non dit, à la copie", "document/Guard.kt",
             "                PlanTerms(consequences = setOf(Consequence.HistoryKept) + lost),",
             "                PlanTerms(consequences = lost),",
             COPY_FINGERPRINT),
]

SESSIONS = [Sabotage(*entry) for entry in [
    # B3 : les places, pesées sur la JVM.
    ("place prise au-delà de la capacité", "service/SessionSlots.kt",
     "        (taken < capacity).also { free -> if (free) taken++ }",
     "        true.also { taken++ }",
     "SessionSlotsTest#a full table is refused once the wait is over"),
    ("ouverture qui n'attend pas de place", "service/SessionSlots.kt",
     "        while (taken >= capacity && left > 0 && !cancelled()) left = changed.awaitNanos(left)" + NL,
     "",
     "SessionSlotsTest#an opening that waits takes the place given back"),
    ("place rendue sans réveiller l'attente", "service/SessionSlots.kt",
     "        changed.signalAll()" + NL,
     "",
     "SessionSlotsTest#an opening that waits takes the place given back"),
    ("annulation non relue dans l'attente", "service/SessionSlots.kt",
     " && !cancelled()) left",
     ") left",
     "SessionSlotsTest#a cancelled opening stops waiting as soon as it is woken"),
    ("réveil sans effet", "service/SessionSlots.kt",
     "    fun wake() = lock.withLock { changed.signalAll() }",
     "    fun wake() = Unit",
     "SessionSlotsTest#a cancelled opening stops waiting as soon as it is woken"),
    ("place rendue deux fois", "service/SessionSlots.kt",
     "        check(taken > 0) { \"place rendue sans avoir été prise\" }" + NL,
     "",
     "SessionSlotsTest#a place given back without being taken is a programming error"),
    # B3, B8 : la place d'une session, de `:pdf` à l'appli.
    ("place jamais rendue", "service/ServedSession.kt",
     "        if (place) EngineRuntime.sessions.give()" + NL,
     "",
     "closingTwiceEndsTheSessionOnce"),
    ("libération que le client n'entend pas", "client/ClientSession.kt",
     "        listener.released.invokeOnCompletion { end(loss = null) }" + NL,
     "",
     "closingTwiceEndsTheSessionOnce"),
    ("ouverture annulée laissée à attendre", "service/ServedSession.kt",
     "        EngineRuntime.sessions.wake()" + NL,
     "",
     "anOpeningCancelledWhileWaitingForAPlaceEndsAtOnce"),
    ("ouverture abandonnée sans annulation", "client/Abandon.kt",
     "    if (!end.isCompleted) link.cancel(id)" + NL,
     "",
     "anOpeningCancelledWhileWaitingForAPlaceEndsAtOnce"),
    ("chien de garde muet d'une ouverture", "client/Abandon.kt",
     "        if (reached == null) link.stop(StopCause.Watchdog)" + NL,
     "",
     "anOpeningStuckAfterItsCancelStopsTheEngine"),
    ("session d'une ouverture abandonnée laissée ouverte", "client/EngineSessions.kt",
     "                    (opening as? SessionOpening.Opened)?.discard()" + NL,
     "",
     "anOpeningAbandonedAsItsSessionOpensClosesIt"),
    # B7, B8 : un rendu à la fois, sous le verrou du processus ; la fermeture en barrière.
    ("second rendu en vol accepté", "service/ServedSession.kt",
     "        !rendering.compareAndSet(false, true) -> RenderResult.Busy" + NL,
     "",
     "aSecondRenderInFlightIsRefused"),
    ("rendu hors du verrou du processus", "service/ServedSession.kt",
     "            EngineRuntime.renderLock.withLock { renderedNow(page, frame) }",
     "            renderedNow(page, frame)",
     "aSessionClosedDuringASlowRenderWaitsForItThenGivesItsPlace"),
    ("document fermé sans attendre le rendu", "service/ServedSession.kt",
     "        EngineRuntime.renderLock.withLock {" + NL + "            document?.close()",
     "        run {" + NL + "            document?.close()",
     "aSessionClosedDuringASlowRenderWaitsForItThenGivesItsPlace"),
    ("rendu reçu d'une session fermée", "service/ServedSession.kt",
     "        val open = document?.takeIf { state.get() == State.OPEN } ?: return RenderResult.Ended",
     "        val open = document ?: return RenderResult.Ended",
     "aRenderWaitingItsTurnWhenItsSessionClosesEndsWithoutAnImage"),
    # La seconde fermeture, reçue pendant que la libération attend le rendu en cours : elle la referait.
    ("fermeture reçue deux fois, libérée deux fois", "service/ServedSession.kt",
     "        if (state.compareAndSet(State.OPEN, State.CLOSING)) thread.execute",
     "        if (state.get() != State.RELEASED) thread.execute",
     "closingTwiceDuringARenderReleasesTheSessionOnce"),
    ("binder qui retient sa session libérée", "service/ServedSession.kt",
     "        binder.letGo()" + NL,
     "",
     "aReleasedSessionIsLetGoByItsBinder"),
    ("réponse vide qui lève chez l'appli", "client/ClientSession.kt",
     "remote.render(page, frame)?.result",
     "remote.render(page, frame).result",
     "anEmptyReplyIsAnUnrenderablePage"),
    # B8 : la mort du client.
    ("mort du client jamais surveillée", "service/ServedSession.kt",
     "        listener.asBinder().linkToDeath(clientDeath, 0)" + NL,
     "",
     "theDeathOfTheClientReleasesItsSession"),
    ("mort du client qui ne ferme pas", "service/ServedSession.kt",
     "        cancel()" + NL + "        close()" + NL,
     "        cancel()" + NL,
     "theDeathOfTheClientReleasesItsSession"),
    ("session libérée qui arrête :pdf", "service/ServedSession.kt",
     "        stopAfterGrace { !released }",
     "        stopAfterGrace { true }",
     "theDeathOfTheClientReleasesItsSession"),
    # B1 : `:pdf` arrêté finit les sessions de l'appli.
    ("arrêt de :pdf que la session n'entend pas", "client/ClientSession.kt",
     "        val watch = link.whenStopped { end(SessionLoss.EngineStopped) }",
     "        val watch = link.whenStopped { }",
     "aStoppedEngineEndsItsSessions"),
    # B7 : la page comme PdfRenderer la dessine.
    ("fond transparent", "raster/PageRaster.kt",
     "            image.eraseColor(Color.WHITE)" + NL,
     "",
     "eachPageRendersAsPdfRendererDrawsIt"),
    ("page à sa taille d'origine", "raster/PageRaster.kt",
     "                    setScale(plan.scale, plan.scale)" + NL,
     "",
     "eachPageRendersAsPdfRendererDrawsIt"),
    ("région sans son décalage", "raster/PageRaster.kt",
     "                    postTranslate(plan.dx, plan.dy)" + NL,
     "",
     "aRegionRendersThatPartOfThePage"),
]]

SUITES = {
    "frontiere": ("FrontierTest", FRONTIER),
    "document": ("DocumentOpenerTest", DOCUMENT),
    "garde": ("GuardOracleTest", GARDE),
    "ecriture": ("ChangeTrackerTest", ECRITURE),
    "place": ("SpaceTest", PLACE),
    "pivoter": ("PdfBoxLossTest", PIVOTER),
    "plafonds": ("CeilingsTest", PLAFONDS),
    "progression": ("StepProgressTest", PROGRESSION),
    "service": ("EngineServiceTest", SERVICE),
    "matrice": ("PivoterMatrixTest", MATRICE),
    "familles": ("PivoterFamiliesTest", FAMILLES),
    "coeur": ("CancelledInEachPhaseTest", COEUR),
    "revision": (CORPUS_SIZES, REVISION),
    "lest": ("HeapNeedTest", LEST),
    "livraison": ("CorpusProviderTest", LIVRAISON),
    "sessions": ("SessionTest", SESSIONS),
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


# Ce que dit un sabotage, selon que son test a échoué (False), passé (True) ou rien dit (None : la copie sabotée ne
# compile pas, ou l'émulateur ne rend pas de résultat). Les deux derniers sont des défauts, mais pas du même ordre :
# NON VU, le test ne prouve pas ce qu'il dit ; NON JOUÉ, le sabotage ne suit plus le code, et le banc est à corriger.
VERDICTS = {False: "vu", True: "NON VU", None: "NON JOUÉ (voir ci-dessus)"}


class Bench:
    def __init__(self, serial: str, copy: Path) -> None:
        self.serial = serial
        self.copy = copy
        self.adb = str(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / "adb")
        self.gradlew = str(copy / ("gradlew.bat" if os.name == "nt" else "gradlew"))
        self.api = int(run([self.adb, "-s", serial, "shell", "getprop", "ro.build.version.sdk"]).stdout.strip())

    def judge(self, test: Test, install: bool = True) -> bool | None:
        """Vrai si [test] passe sur la copie, faux s'il échoue, None si rien ne se lit : une copie qui ne compile pas
        n'est pas un test qui échoue."""
        if test.where == JVM:
            return self.jvm(test)
        if install and not self.install(measured=test.where == MEASURED):
            return None
        return self.instrumented(test)

    def install(self, measured: bool = False) -> bool:
        """Compile l'APK de test de la copie, celui des mesures si [measured], et l'installe. Faux sur un échec : l'APK
        précédent serait jugé."""
        build = [self.gradlew, "-q", ":engine:assembleDebugAndroidTest"] + (["-Ppdftech.mesures=true"] if measured else [])
        for args, cwd in ((build, self.copy),
                          ([self.adb, "-s", self.serial, "install", "-r", "-t", str(self.copy / APK)], None)):
            result = run(args, cwd=cwd)
            if result.returncode != 0:
                print(result.stdout[-2000:], result.stderr[-2000:])
                return False
        return True

    def instrumented(self, test: Test) -> bool | None:
        target = test.cls if test.method is None else f"{test.cls}#{test.method}"
        asked = ["-e", "mesures", "1"] if test.where == MEASURED else []
        output = run([self.adb, "-s", self.serial, "shell", "am", "instrument", "-w", "-r", *asked,
                      "-e", "class", target, RUNNER]).stdout
        if "FAILURES!!!" in output or re.search(r"^INSTRUMENTATION_STATUS_CODE: -2$", output, re.MULTILINE):
            return False
        # Une méthode nommée qui se saute (une hypothèse non tenue : un corpus absent de l'émulateur) n'a rien dit.
        if test.method is not None and re.search(r"^INSTRUMENTATION_STATUS_CODE: -4$", output, re.MULTILINE):
            print(output[-3000:])
            return None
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
        if (copy / sabotage.sources / sabotage.file).read_text(encoding="utf-8").count(sabotage.old) != 1:
            problems.append(f"{sabotage.name} : texte d'origine absent ou répété dans {sabotage.file}")
        test = Test.of(sabotage.test, suite_class)
        source_set = "test" if test.where == JVM else "androidTest"
        source = copy / "engine/src" / source_set / "java" / (test.cls.replace(".", "/") + ".kt")
        declared = rf"fun\s+`?{re.escape(test.method or '')}`?\s*\("
        if not source.exists() or (test.method and not re.search(declared, source.read_text(encoding="utf-8"))):
            problems.append(f"{sabotage.name} : test introuvable, {sabotage.test}")
    return problems


def all_playable(repo: Path) -> int:
    """`--jouable` : chaque sabotage de chaque suite se joue encore sur l'arbre de [repo], sans compiler (la CI, à chaque
    poussée). Le contrôle négatif d'abord : un texte d'origine absent et un test absent doivent être vus."""
    broken = [Sabotage("témoin injouable", "service/Tools.kt", "texte absent du code", "", "EngineServiceTest#absent")]
    if len(unplayable(broken, "EngineServiceTest", repo)) != 2:
        print("contrôle négatif : un sabotage injouable passe pour jouable")
        return 1
    problems = [problem for suite_class, sabotages in SUITES.values() for problem in unplayable(sabotages, suite_class, repo)]
    count = sum(len(sabotages) for _, sabotages in SUITES.values())
    print(NL.join(problems) + NL + "le banc est à mettre à jour" if problems else f"{count} sabotages, tous jouables")
    return 1 if problems else 0


def main() -> int:
    if sys.argv[1:] == ["--jouable"]:
        return all_playable(Path(__file__).resolve().parent.parent)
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
            path = copy / sabotage.sources / sabotage.file
            pristine = path.read_bytes().decode("utf-8")
            if not shown_on(sabotage, bench.api):
                print(f"{sabotage.name:42} {sabotage.test:62} invisible sous l'API {bench.api} "
                      f"(à jouer sous l'API {sabotage.max_api} au plus)", flush=True)
                continue
            path.write_bytes(pristine.replace(sabotage.old, sabotage.new).encode("utf-8"))
            try:
                passed = bench.judge(Test.of(sabotage.test, suite_class))
            finally:
                path.write_bytes(pristine.encode("utf-8"))
            print(f"{sabotage.name:42} {sabotage.test:62} {VERDICTS[passed]}", flush=True)
            failures += 0 if passed is False else 1
        # Les témoins, sur la copie intacte : ceux de l'APK ordinaire, puis ceux de l'APK des mesures.
        witnesses = sorted({sabotage.test for sabotage in sabotages})
        for measured in (False, True):
            tests = [test for test in witnesses if (Test.of(test, suite_class).where == MEASURED) == measured]
            if tests and not bench.install(measured):
                return 1
            for test in tests:
                green = bench.judge(Test.of(test, suite_class), install=False) is True
                print(f"{'(témoin)':42} {test:62} {'vert' if green else 'ROUGE'}", flush=True)
                failures += 0 if green else 1
        run([bench.gradlew, "--stop"], cwd=copy)
    print(f"{len(sabotages)} sabotages, {failures} défaut(s)")
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
