#!/usr/bin/env python3
"""Banc de sabotage de la frontière avec `:pdf` (docs/03-ARCHITECTURE.md §3, R-26).

Chaque garde du code de la frontière est retirée à son tour, dans une copie du commit courant (`git archive
HEAD`) : le test instrumenté qui la couvre (`FrontierTest`) doit alors échouer. Sans sabotage, chacun de ces tests
doit passer (témoins). Un sabotage « NON VU » veut dire qu'un test vert ne prouve pas ce qu'il dit.

Une garde contre une course (deux fils, deux processus) ne se voit pas à coup sûr : son test se rejoue jusqu'à
`RACE_TRIES` fois, le sabotage est vu dès un échec, et le témoin doit passer à chaque fois. Une course que
l'émulateur ne montre pas reste « NON VU » ici : la preuve vient alors d'un appareil réel, à écrire au journal.

À relancer quand la frontière change (client, service, `FrontierTest`), avant la PR. Il compile une fois par
sabotage : une demi-heure environ.

Usage
-----
    python3 tools/sabotage-frontiere.py <numéro de l'émulateur>

L'émulateur est nommé exprès, jamais déduit (`emulator-5554`…) : l'APK de test s'y installe, et ses tests y tuent
des processus. Un téléphone est refusé : le banc ne touche pas aux données d'un appareil réel. `ANDROID_HOME` doit
pointer sur le SDK.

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

TEST = "com.pdftech.pdf_tech.engine.service.FrontierTest"
RUNNER = "com.pdftech.pdf_tech.engine.test/androidx.test.runner.AndroidJUnitRunner"
SOURCES = "engine/src/main/java/com/pdftech/pdf_tech/engine"
APK = "engine/build/outputs/apk/androidTest/debug/engine-debug-androidTest.apk"
NL = chr(10)
RACE_TRIES = 5


class Sabotage(NamedTuple):
    name: str  # ce qui est retiré
    file: str  # sous SOURCES
    old: str  # texte d'origine, présent une seule fois
    new: str  # texte saboté
    test: str  # test de FrontierTest qui doit échouer
    tries: int = 1  # plus d'un pour une course


SABOTAGES = [Sabotage(*entry) for entry in [
    ("chien de garde muet", "client/EngineJobs.kt",
     "            if (result == null || result.exhaustsEngine) link.kill()",
     "            if (result != null && result.exhaustsEngine) link.kill()",
     "aCancelledJobThatNeverYieldsGetsTheEngineStopped"),
    ("tas épuisé d'une tâche annulée ignoré", "client/EngineJobs.kt",
     "            if (result == null || result.exhaustsEngine) link.kill()",
     "            if (result == null) link.kill()",
     "aCancelledJobThatRunsOutOfMemoryGetsTheEngineStopped"),
    ("tas épuisé effacé par l'annulation", "service/ToolLane.kt",
     "        if (job.isCancelled && !end.exhaustsEngine) JobEnd.Cancelled else end",
     "        if (job.isCancelled) JobEnd.Cancelled else end",
     "aCancelledJobThatRunsOutOfMemoryGetsTheEngineStopped"),
    ("tas épuisé laissé vivant", "client/EngineJobs.kt",
     "            if (result.exhaustsEngine) link.kill()",
     "            result.hashCode()",
     "anEngineOutOfMemorySaysSoAndTheNextJobRunsInAFreshOne"),
    ("lien neuf avant que le système oublie", "client/EngineConnection.kt",
     "            while (systemKnows(pid)) delay(POLL_MILLIS)",
     "            delay(0)",
     "aLinkWhoseEngineIsStoppedWaitsUntilTheSystemForgetsIt"),
    ("lien neuf sans attente, après un plantage", "client/EngineJobs.kt",
     "        current()?.awaitGone()" + NL,
     "",
     "aJobLaunchedRightAfterACrashRunsInAFreshEngine", RACE_TRIES),
    ("lien neuf sans attente, après un arrêt", "client/EngineJobs.kt",
     "        current()?.awaitGone()" + NL,
     "",
     "anEngineOutOfMemorySaysSoAndTheNextJobRunsInAFreshOne", RACE_TRIES),
    ("annulation en file laissée à la voie", "service/RunningJob.kt",
     "        if (stage.compareAndSet(Stage.WAITING, Stage.ENDED)) report(JobEnd.Cancelled)",
     "        stage.get()",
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
     "    fun muteProgress() {" + NL + "        onProgress = null" + NL,
     "    fun muteProgress() {" + NL,
     "aMutedListenerPassesNoMoreProgress"),
    ("écouteur fini qui écoute encore", "client/JobListener.kt",
     "        onProgress = null" + NL + "        onFinished = null" + NL,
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
    ("refus changé en échec", "client/Wire.kt",
     "    is JobEnd.Refused -> Outcome.Refused(reasons)",
     "    is JobEnd.Refused -> Outcome.Failed(Failure.Internal)",
     "aRefusalCrossesWithItsReasons"),
    ("lien gardé après la mort de :pdf", "client/EngineConnection.kt",
     "        stopListeners.forEach { it() }" + NL + "        close()",
     "        stopListeners.forEach { it() }",
     "anEngineThatDiesFailsTheJobAndTheNextOneStartsAfresh"),
    ("lien mort réutilisé", "client/EngineJobs.kt",
     "            current()?.takeUnless { it.stopped } ?: EngineConnection(context, service).also { connection = it }",
     "            current() ?: EngineConnection(context, service).also { connection = it }",
     "anEngineThatDiesFailsTheJobAndTheNextOneStartsAfresh"),
]]


def run(args: list[str], cwd: Path | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(args, cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace")


class Bench:
    def __init__(self, serial: str, copy: Path) -> None:
        self.serial = serial
        self.copy = copy
        self.adb = str(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / "adb")
        self.gradlew = str(copy / ("gradlew.bat" if os.name == "nt" else "gradlew"))

    def install(self) -> bool:
        """Compile l'APK de test de la copie et l'installe. Faux sur un échec : l'APK précédent serait jugé."""
        for args, cwd in (([self.gradlew, "-q", ":engine:assembleDebugAndroidTest"], self.copy),
                          ([self.adb, "-s", self.serial, "install", "-r", "-t", str(self.copy / APK)], None)):
            result = run(args, cwd=cwd)
            if result.returncode != 0:
                print(result.stdout[-2000:], result.stderr[-2000:])
                return False
        return True

    def passes(self, method: str) -> bool | None:
        """Vrai si le test passe, faux s'il échoue, None si le résultat ne se lit pas."""
        output = run([self.adb, "-s", self.serial, "shell", "am", "instrument", "-w", "-r",
                      "-e", "class", f"{TEST}#{method}", RUNNER]).stdout
        if "OK (1 test)" in output:
            return True
        if "FAILURES!!!" in output and "Tests run: 1," in output:
            return False
        print(output[-3000:])
        return None


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    serial = sys.argv[1]
    if not re.fullmatch(r"emulator-\d+", serial):
        print(f"{serial} : un émulateur seulement (emulator-NNNN). Le banc installe un APK et tue des processus.")
        return 2
    repo = Path(__file__).resolve().parent.parent
    # Sous build/ (ignoré par Git), sur le disque du dépôt : la copie compile, et le dossier temporaire du système
    # peut être sur un disque plein. Un démon Gradle peut retenir un fichier sous Windows : le ménage n'échoue pas.
    scratch = repo / "build"
    scratch.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="sabotage-frontiere-", dir=scratch, ignore_cleanup_errors=True) as temp:
        copy = Path(temp)
        archive = subprocess.run(["git", "archive", "HEAD"], cwd=repo, capture_output=True, check=True).stdout
        with tarfile.open(fileobj=io.BytesIO(archive)) as tar:
            tar.extractall(copy, filter="data")
        bench = Bench(serial, copy)
        failures = 0
        for sabotage in SABOTAGES:
            path = copy / SOURCES / sabotage.file
            pristine = path.read_bytes().decode("utf-8")
            if pristine.count(sabotage.old) != 1:
                print(f"{sabotage.name:42} texte d'origine introuvable : le banc est à mettre à jour")
                failures += 1
                continue
            path.write_bytes(pristine.replace(sabotage.old, sabotage.new).encode("utf-8"))
            try:
                seen = bench.install() and any(
                    bench.passes(sabotage.test) is False for _ in range(sabotage.tries))
            finally:
                path.write_bytes(pristine.encode("utf-8"))
            print(f"{sabotage.name:42} {sabotage.test:62} {'vu' if seen else 'NON VU'}", flush=True)
            failures += 0 if seen else 1
        if not bench.install():
            return 1
        tries = {}
        for sabotage in SABOTAGES:
            tries[sabotage.test] = max(tries.get(sabotage.test, 1), sabotage.tries)
        for test in sorted(tries):
            green = all(bench.passes(test) is True for _ in range(tries[test]))
            print(f"{'(témoin)':42} {test:62} {'vert' if green else 'ROUGE'}", flush=True)
            failures += 0 if green else 1
        run([bench.gradlew, "--stop"], cwd=copy)
    print(f"{len(SABOTAGES)} sabotages, {failures} défaut(s)")
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
