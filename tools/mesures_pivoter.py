"""Les mesures de Pivoter sur l'appareil (D-061, E3) : ce que disent les fiches de `PartEMeasuresTest`, rapatriées de
`partie-e/mesures/` et de `partie-e/annulations-mesurees/`.

Une fiche porte, pour chaque étape (`CHECK`, `RUN`), les débuts de ses phases, lus dans `StepProgress` (les parts de
production, jamais recopiées ici), et ses segments : chaque valeur de progression, son heure, les points passés,
l'écart le plus long sans point, le plus haut du tas et des pages de la mémoire de travail de PdfBox. Le script en tire :
- **la durée de chaque phase**. Une phase finit quand la progression atteint sa fin. Une phase que le mode saute prend
  0, et son temps va à la suivante qui tourne : les empreintes (`BEFORE`, `AFTER`) d'un enregistrement complet, et la
  recopie (`COPY`) de `run`, quand la copie de `check` est gardée (aucune valeur au milieu de sa part) ;
- **l'écart le plus long entre deux points**, par phase : la phase en cours pendant un segment est celle dont la part
  contient sa valeur ;
- **la mémoire de travail au plus haut** (pages de 4 Kio), d'où `k` et `c` (D-061, E3, point 3), et le tas ;
- **la latence de chaque annulation** : de l'annulation levée au retour de l'étape ;
- **le prix de la copie de l'entrée** (E3.4, `partie-e/copie/`), par livraison (directe, fichier ou tube d'un
  fournisseur) : un coût fixe et un coût par Mio ;
- **la relance de `:pdf`** (E3.4, `partie-e/relance/`) : la durée du plan, à chaud et juste après l'arrêt de `:pdf`.

Chaque cas se mesure trois fois : les durées gardent la médiane, les écarts et la mémoire le plus haut. Le script
ne fixe rien : il dit ce que les mesures proposent, E3.5 décide.

Usage :
  python -I -X utf8 tools/mesures_pivoter.py [<passage des mesures>] [--annulations <passage>] [--copie <passage>]
      [--relance <passage>] [--json <fichier>]
  python -I -X utf8 tools/mesures_pivoter.py --auto-test
Code de sortie : 0 si les fiches se lisent et se tiennent.
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path

TOTAL = 1000
PAGE_BYTES = 4096
MIB = 1024 * 1024
NANOS_PER_MILLI = 1_000_000

# La règle du délai de grâce (D-061, E3.5, point 5) : deux fois l'écart le plus long entre deux points, fois quatre
# pour un appareil plus lent, arrondi à la seconde au-dessus, jamais sous les 5 s du départ.
GRACE_FACTOR = 2 * 4
GRACE_FLOOR_MS = 5_000
MILLIS_PER_SECOND = 1000

# La règle de D-061 (E3, point 3) : `c` vaut quatre fois le plus haut des documents de moins de 1 Mio, `k` quatre fois
# le plus grand rapport des autres, ce plus haut retranché.
SMALL_BYTES = MIB
MARGIN = 4
# Le corpus de mesure (E3.2) : ses cas éprouvent les plafonds, pas le rapport de la mémoire à la taille.
SYNTHETIC = "mesures--"

FULL = "full"
DEVICE_FILE = "appareil.json"
# Le résumé des besoins en tas (E3.3), écrit par le test à côté des fiches prises sous lest.
NEEDS_FILE = "besoins.json"
# La relance de `:pdf` (E3.4), écrite par `RelaunchMeasuresTest` dans son propre passage.
RELAUNCH_FILE = "relance.json"
NOT_FICHES = {DEVICE_FILE, NEEDS_FILE, RELAUNCH_FILE}
# La livraison de l'entrée (E3.4) : ouverte par le processus de mesure lui-même, sauf dans `partie-e/copie/`.
DIRECT = "DIRECT"
BALLAST = "ballast_mib"
# La mesure a manqué de mémoire hors des tâches de ses étapes : la fiche n'a pas d'étape (E3.3).
MEASUREMENT_OUT_OF_MEMORY = "measurement_out_of_memory"
STAGES = ("CHECK", "RUN")
AFTER_THE_END = "après la fin"


class FicheError(Exception):
    """Une fiche qui ne se tient pas : le script s'arrête plutôt que de mesurer de travers."""


@dataclass(frozen=True)
class Phase:
    name: str
    start: int
    end: int

    def holds(self, value: int) -> bool:
        return self.start <= value < self.end


def phases_of(starts: list[dict]) -> list[Phase]:
    """Les phases d'une étape, dans leur ordre : chacune finit où commence la suivante, la dernière au total."""
    ordered = [(entry["phase"], entry["start"]) for entry in starts]
    if [start for _, start in ordered] != sorted(start for _, start in ordered) or not ordered or ordered[0][1] != 0:
        raise FicheError(f"débuts des phases hors d'ordre : {ordered}")
    ends = [start for _, start in ordered[1:]] + [TOTAL]
    return [Phase(name, start, end) for (name, start), end in zip(ordered, ends, strict=True)]


@dataclass
class StageMeasure:
    """Une étape d'une fiche, ses phases rapportées au temps."""

    stage: str
    outcome: str
    nanos: int
    durations: dict[str, int]
    gaps: dict[str, int]
    working_pages: int
    heap: int
    cancelled_at: int | None


def skipped_phases(stage: str, mode: str | None, phases: list[Phase], segments: list[dict]) -> set[str]:
    """Les phases que l'étape a sautées (voir l'en-tête du module)."""
    if stage != "RUN":
        return set()
    skipped = {"BEFORE", "AFTER"} if mode == FULL else set()
    copy = next(phase for phase in phases if phase.name == "COPY")
    if not any(copy.start < segment["value"] < copy.end for segment in segments):
        skipped.add("COPY")
    return skipped


def running_phase(value: int, phases: list[Phase], skipped: set[str]) -> str:
    """La phase en cours après une progression de [value] : celle dont la part la contient, ou la suivante qui tourne."""
    index = next((i for i, phase in enumerate(phases) if phase.holds(value)), None)
    if index is None:
        return AFTER_THE_END
    for phase in phases[index:]:
        if phase.name not in skipped:
            return phase.name
    return AFTER_THE_END


def measure_stage(stage: str, data: dict, starts: list[dict], mode: str | None) -> StageMeasure:
    phases = phases_of(starts)
    segments = data["segments"]
    times = [segment["start_nanos"] for segment in segments]
    if times != sorted(times) or not segments or segments[0]["value"] != 0:
        raise FicheError(f"{stage} : segments hors d'ordre")
    skipped = skipped_phases(stage, mode, phases, segments)
    durations: dict[str, int] = {}
    previous = 0
    carried = 0
    for phase in phases:
        reached = next((segment["start_nanos"] for segment in segments if segment["value"] >= phase.end), None)
        if reached is None:
            # L'étape s'est arrêtée dans cette phase : refusée, annulée, ou tombée.
            durations[f"{phase.name} (interrompue)"] = data["nanos"] - previous + carried
            previous = data["nanos"]
            break
        spent = reached - previous + carried
        previous = reached
        carried = spent if phase.name in skipped else 0
        durations[phase.name] = 0 if phase.name in skipped else spent
    durations[AFTER_THE_END] = data["nanos"] - previous
    gaps: dict[str, int] = {}
    for segment in segments:
        name = running_phase(segment["value"], phases, skipped)
        gaps[name] = max(gaps.get(name, 0), segment["longest_gap_nanos"])
    return StageMeasure(
        stage=stage,
        outcome=data["outcome"],
        nanos=data["nanos"],
        durations=durations,
        gaps=gaps,
        working_pages=max(segment["scratch_pages_max"] for segment in segments),
        heap=max(segment["heap_max"] for segment in segments),
        cancelled_at=data.get("cancelled_at_nanos"),
    )


@dataclass
class Fiche:
    path: Path
    case: str
    input_bytes: int
    max_memory: int
    debuggable: bool
    cancel: dict | None
    working: dict
    mode: str | None
    admitted: bool | None
    delivery: str = DIRECT
    stages: dict[str, StageMeasure] = field(default_factory=dict)


def read_fiche(path: Path) -> Fiche:
    data = json.loads(path.read_text(encoding="utf-8"))
    if data.get(BALLAST, 0):
        raise FicheError(f"{path.name} : prise sous {data[BALLAST]} Mio de lest, ses durées ne valent rien")
    if data.get(MEASUREMENT_OUT_OF_MEMORY):
        raise FicheError(f"{path.name} : la mesure a manqué de mémoire hors de ses étapes, elle n'en a aucune")
    fiche = Fiche(
        path=path,
        case=data["case"],
        input_bytes=data["input_bytes"],
        max_memory=data["max_memory"],
        debuggable=data["debuggable"],
        cancel=data.get("cancel"),
        working=data["working"],
        mode=data.get("mode"),
        admitted=data.get("admitted"),
        delivery=data.get("delivery", DIRECT),
    )
    for stage in STAGES:
        if stage in data:
            fiche.stages[stage] = measure_stage(stage, data[stage], data["starts"][stage], fiche.mode)
    if not fiche.stages:
        raise FicheError(f"{path.name} : aucune étape")
    return fiche


def read_run(folder: Path) -> list[Fiche]:
    fiches = [read_fiche(path) for path in sorted(folder.glob("*.json")) if path.name not in NOT_FICHES]
    if not fiches:
        raise FicheError(f"aucune fiche dans {folder}")
    debuggable = [fiche.path.name for fiche in fiches if fiche.debuggable]
    if debuggable:
        raise FicheError(f"mesures prises dans un APK debuggable : {debuggable[:3]}")
    return fiches


def read_device(folder: Path) -> dict:
    """L'appareil d'un passage, noté par le test : sans lui, une durée ne dit plus d'où elle vient."""
    path = folder / DEVICE_FILE
    if not path.is_file():
        raise FicheError(f"{folder.name} : {DEVICE_FILE} manque")
    return json.loads(path.read_text(encoding="utf-8"))


def describe_device(device: dict) -> str:
    properties = ", ".join(f"{name}={value or '-'}" for name, value in device.items() if name != "compilation")
    return f"{properties} ; compilation : {' | '.join(device.get('compilation', [])) or '-'}"


def millis(nanos: float) -> str:
    return f"{nanos / NANOS_PER_MILLI:,.1f}".replace(",", " ")


@dataclass
class CaseSummary:
    """Les mesures d'un cas, ses répétitions réunies."""

    case: str
    input_bytes: int
    mode: str | None
    durations: dict[str, dict[str, float]]
    gaps: dict[str, dict[str, int]]
    working_pages: int
    heap: int
    ceiling: int | None
    working: dict


def summarize(fiches: list[Fiche]) -> list[CaseSummary]:
    by_case: dict[str, list[Fiche]] = {}
    for fiche in fiches:
        if fiche.cancel is not None:
            raise FicheError(f"{fiche.path.name} : une annulation parmi les mesures")
        by_case.setdefault(fiche.case, []).append(fiche)
    summaries = []
    for case, repeats in sorted(by_case.items()):
        durations: dict[str, dict[str, float]] = {}
        gaps: dict[str, dict[str, int]] = {}
        for stage in STAGES:
            measured = [fiche.stages[stage] for fiche in repeats if stage in fiche.stages]
            if not measured:
                continue
            names = {name for measure in measured for name in measure.durations}
            durations[stage] = {name: statistics.median(m.durations.get(name, 0) for m in measured) for name in names}
            gap_names = {name for measure in measured for name in measure.gaps}
            gaps[stage] = {name: max(m.gaps.get(name, 0) for m in measured) for name in gap_names}
        stages = [stage for fiche in repeats for stage in fiche.stages.values()]
        summaries.append(
            CaseSummary(
                case=case,
                input_bytes=repeats[0].input_bytes,
                mode=repeats[0].mode,
                durations=durations,
                gaps=gaps,
                working_pages=max(stage.working_pages for stage in stages),
                heap=max(stage.heap for stage in stages),
                ceiling=repeats[0].working.get("ceiling"),
                working=repeats[0].working,
            )
        )
    return summaries


def phase_shares(summaries: list[CaseSummary]) -> dict[str, dict[str, float]]:
    """Par étape et par mode, la part de chaque phase dans le temps total des cas faits."""
    shares: dict[str, dict[str, float]] = {}
    for summary in summaries:
        for stage, durations in summary.durations.items():
            if any(name.endswith("(interrompue)") for name in durations):
                continue
            key = stage if stage == "CHECK" else f"RUN {summary.mode}"
            totals = shares.setdefault(key, {})
            for name, nanos in durations.items():
                totals[name] = totals.get(name, 0) + nanos
    return {key: {name: nanos / sum(totals.values()) for name, nanos in totals.items()} for key, totals in shares.items()}


def stream_term(summary: CaseSummary) -> int:
    """Le terme des flux du plafond du document : ce que la formule ajoute à `k` × taille + `c`."""
    working = summary.working
    return summary.ceiling - working["per_input_byte"] * summary.input_bytes - working["base_bytes"]


def proposed_grace_ms(longest_gap_nanos: int) -> int:
    """Le délai de grâce que propose l'écart le plus long, par la règle d'E3.5 ; à comparer à `Frontier.GRACE_MILLIS`."""
    nanos_per_second = NANOS_PER_MILLI * MILLIS_PER_SECOND
    seconds = -(-GRACE_FACTOR * longest_gap_nanos // nanos_per_second)
    return max(GRACE_FLOOR_MS, seconds * MILLIS_PER_SECOND)


def proposed_k_and_c(summaries: list[CaseSummary]) -> dict:
    """`k` et `c` selon la règle de D-061 (E3, point 3), sur les vrais documents ouverts ; le terme des flux
    retranché."""
    opened = [s for s in summaries
              if s.ceiling is not None and s.working_pages > 0 and not s.case.startswith(SYNTHETIC)]
    remainders = [(s, s.working_pages * PAGE_BYTES - stream_term(s)) for s in opened]
    small = [remainder for s, remainder in remainders if s.input_bytes < SMALL_BYTES]
    highest_small = max(small, default=0)
    ratios = [
        (s.case, (remainder - highest_small) / s.input_bytes) for s, remainder in remainders if s.input_bytes >= SMALL_BYTES
    ]
    worst = max(ratios, key=lambda pair: pair[1], default=(None, 0.0))
    return {
        "documents": len(opened),
        "highest_small_bytes": highest_small,
        "c_bytes": MARGIN * highest_small,
        "worst_ratio_case": worst[0],
        "worst_ratio": worst[1],
        "k": MARGIN * max(worst[1], 0.0),
    }


def cancellation_latencies(fiches: list[Fiche]) -> dict[str, dict]:
    """Par étape et phase d'annulation, la latence la plus longue et son cas ; une annulation sans effet est une erreur."""
    latencies: dict[str, dict] = {}
    for fiche in fiches:
        if fiche.cancel is None:
            raise FicheError(f"{fiche.path.name} : une mesure sans annulation parmi les annulations")
        stage = fiche.stages.get(fiche.cancel["stage"])
        if stage is None or stage.cancelled_at is None or stage.outcome != "annulée":
            raise FicheError(f"{fiche.path.name} : l'annulation n'a pas annulé")
        key = f"{fiche.cancel['stage']} {fiche.cancel['phase']}"
        latency = stage.nanos - stage.cancelled_at
        if latency > latencies.get(key, {}).get("nanos", -1):
            latencies[key] = {"nanos": latency, "case": fiche.case}
    return latencies


def copy_prices(fiches: list[Fiche]) -> dict[str, dict]:
    """Par livraison, le prix de la copie de l'entrée et de son empreinte (la phase `COPY` de `check`, E3.4) : la
    médiane des répétitions de chaque document, puis la droite des moindres carrés sur les tailles, un coût fixe et un
    coût par Mio."""
    by_key: dict[tuple[str, str], list[Fiche]] = {}
    for fiche in fiches:
        if "CHECK" not in fiche.stages:
            raise FicheError(f"{fiche.path.name} : une copie sans `check`")
        by_key.setdefault((fiche.delivery, fiche.case), []).append(fiche)
    prices = {}
    for delivery in sorted({delivery for delivery, _ in by_key}):
        points = sorted(
            (repeats[0].input_bytes / MIB,
             statistics.median(f.stages["CHECK"].durations.get("COPY", 0) for f in repeats) / NANOS_PER_MILLI)
            for (each, _), repeats in by_key.items() if each == delivery
        )
        try:
            slope, intercept = statistics.linear_regression(*zip(*points, strict=True))
        except statistics.StatisticsError as error:
            raise FicheError(f"{delivery} : pas de prix par Mio ({error})") from error
        prices[delivery] = {"documents": len(points), "fixed_ms": intercept, "ms_per_mib": slope,
                            "points": [{"mib": mib, "ms": ms} for mib, ms in points]}
    return prices


def relaunches(folder: Path) -> dict[str, dict]:
    """La relance de `:pdf` (E3.4) : la durée du plan vue du client, médiane et la plus longue, sur un `:pdf` vivant
    et juste après son arrêt."""
    path = folder / RELAUNCH_FILE
    if not path.is_file():
        raise FicheError(f"{folder.name} : {RELAUNCH_FILE} manque")
    entries = json.loads(path.read_text(encoding="utf-8"))
    result = {}
    for after_stop, name in ((False, "à chaud"), (True, "après l'arrêt")):
        plans = [entry["check_ms"] for entry in entries if entry["after_stop"] == after_stop]
        if not plans:
            raise FicheError(f"{path.name} : aucun plan {name}")
        result[name] = {"plans": len(plans), "median_ms": statistics.median(plans), "max_ms": max(plans)}
    return result


def report(
    summaries: list[CaseSummary],
    cancels: dict[str, dict] | None,
    devices: dict[str, dict],
    copies: dict[str, dict] | None = None,
    relaunch: dict[str, dict] | None = None,
) -> dict:
    for passage, device in devices.items():
        print(f"Appareil ({passage}) : {describe_device(device)}")
    print()
    summary: dict = {"devices": devices, "cancellations": cancels, "copies": copies, "relaunch": relaunch}
    if summaries:
        summary |= report_measures(summaries)
    if cancels is not None:
        print("\nLatence de l'annulation, la plus longue par étape et phase :")
        for key, value in sorted(cancels.items(), key=lambda item: -item[1]["nanos"]):
            print(f"  {key} : {millis(value['nanos'])} ms ({value['case']})")
    if copies is not None:
        print("\nPrix de la copie de l'entrée et de son empreinte, par livraison :")
        for delivery, price in copies.items():
            print(f"  {delivery} : {price['fixed_ms']:.0f} ms + {price['ms_per_mib']:.1f} ms par Mio "
                  f"({price['documents']} documents)")
    if relaunch is not None:
        print("\nRelance de :pdf, durée du plan vue du client :")
        for name, values in relaunch.items():
            print(f"  {name} : médiane {values['median_ms']} ms, la plus longue {values['max_ms']} ms "
                  f"({values['plans']} plans)")
    return summary


def report_measures(summaries: list[CaseSummary]) -> dict:
    print(f"{len(summaries)} cas mesurés.\n")
    print("Durées (médiane des répétitions), par cas et par étape, en ms :")
    for summary in summaries:
        for stage, durations in summary.durations.items():
            phases = ", ".join(f"{name} {millis(nanos)}" for name, nanos in durations.items() if nanos)
            print(f"  {summary.case} {stage} : {phases}")
    shares = phase_shares(summaries)
    print("\nParts du temps, par étape et mode (cas faits seulement) :")
    for key, parts in sorted(shares.items()):
        print(f"  {key} : " + ", ".join(f"{name} {share:.1%}" for name, share in parts.items()))
    gaps = sorted(
        ((nanos, summary.case, stage, phase) for summary in summaries for stage, by_phase in summary.gaps.items()
         for phase, nanos in by_phase.items()),
        reverse=True,
    )
    print("\nÉcarts les plus longs entre deux points :")
    for nanos, case, stage, phase in gaps[:15]:
        print(f"  {millis(nanos)} ms  {case} {stage} {phase}")
    grace = proposed_grace_ms(gaps[0][0] if gaps else 0)
    print(f"Délai de grâce proposé (deux fois le plus long, fois quatre, à la seconde au-dessus) : "
          f"{grace // MILLIS_PER_SECOND} s")
    working = proposed_k_and_c(summaries)
    if working["documents"]:
        print(f"\nMémoire de travail ({working['documents']} documents ouverts) : plus haut des petits "
              f"{working['highest_small_bytes'] / MIB:.2f} Mio, c proposé {working['c_bytes'] / MIB:.2f} Mio ; "
              f"rapport le plus grand {working['worst_ratio']:.3f} ({working['worst_ratio_case']}), "
              f"k proposé {working['k']:.2f}")
    else:
        print("\nMémoire de travail : sans objet (aucun vrai document ouvert ; le corpus de mesure éprouve les "
              "plafonds)")
    heaviest = max(summaries, key=lambda s: s.heap)
    print(f"Tas au plus haut : {heaviest.heap / MIB:.1f} Mio ({heaviest.case})")
    return {
        "shares": shares,
        "longest_gaps": [{"nanos": n, "case": c, "stage": s, "phase": p} for n, c, s, p in gaps[:50]],
        "grace_ms": grace,
        "working": working,
        "heap_max": {"bytes": heaviest.heap, "case": heaviest.case},
        "cases": [
            {"case": s.case, "input_bytes": s.input_bytes, "mode": s.mode, "durations": s.durations, "gaps": s.gaps,
             "working_pages": s.working_pages, "heap": s.heap}
            for s in summaries
        ],
    }


# --- Auto-test : des fiches écrites à la main, dont chaque résultat se calcule de tête. ---

RUN_STARTS = [  # les parts de `run` : 1, 1, puis 2 pour chacune des six autres (14 en tout)
    {"phase": name, "start": start}
    for name, start in zip(("REREAD", "COPY", "OPEN", "MEASURE", "BEFORE", "MODIFY", "AFTER", "WRITE"),
                           (0, 71, 142, 285, 428, 571, 714, 857), strict=True)
]


def segments(*points: tuple[int, int], gaps: dict[int, int] | None = None) -> list[dict]:
    """Des segments (valeur, heure en ms), l'écart le plus long de chacun (en ms) donné par sa valeur."""
    gaps = gaps or {}
    return [
        {"value": value, "start_nanos": at * NANOS_PER_MILLI, "points": 1,
         "longest_gap_nanos": gaps.get(value, 0) * NANOS_PER_MILLI, "heap_max": 1, "scratch_pages_max": 1}
        for value, at in points
    ]


def stage_data(points: list[dict], total_ms: int) -> dict:
    return {"outcome": "Done", "nanos": total_ms * NANOS_PER_MILLI, "points": 1, "segments": points}


def in_millis(durations: dict[str, int]) -> dict[str, int]:
    return {name: nanos // NANOS_PER_MILLI for name, nanos in durations.items()}


def auto_test() -> int:
    failures = []

    def expect(what: str, seen, wanted) -> None:
        if seen != wanted:
            failures.append(f"{what} : {seen} au lieu de {wanted}")

    def refused(what: str, call, because: str) -> None:
        try:
            call()
            failures.append(f"{what} : accepté")
        except Exception as error:  # noqa: BLE001 -- une autre erreur que la bonne est un échec du test, pas une panne
            if not isinstance(error, FicheError) or because not in str(error):
                failures.append(f"{what} : refusé pour une autre raison ({type(error).__name__} : {error})")

    # Incrémental, la copie gardée : la recopie ne prend rien, l'ouverture compte depuis la fin de la relecture.
    incremental = stage_data(
        segments((0, 0), (71, 10), (142, 10), (285, 50), (428, 60), (571, 80), (650, 90), (714, 100), (857, 120),
                 (900, 125), (1000, 140), gaps={285: 7, 650: 3}),
        145,
    )
    measured = measure_stage("RUN", incremental, RUN_STARTS, "incremental")
    expect("incrémental, durées", in_millis(measured.durations),
           {"REREAD": 10, "COPY": 0, "OPEN": 40, "MEASURE": 10, "BEFORE": 20, "MODIFY": 20, "AFTER": 20, "WRITE": 20,
            AFTER_THE_END: 5})
    expect("incrémental, écart de la mesure", measured.gaps.get("MEASURE"), 7 * NANOS_PER_MILLI)
    expect("incrémental, écart de la modification", measured.gaps.get("MODIFY"), 3 * NANOS_PER_MILLI)

    # Complet : les empreintes sautées donnent leur temps à la modification et à l'écriture.
    full = stage_data(
        segments((0, 0), (71, 10), (142, 10), (285, 50), (428, 60), (600, 85), (714, 100), (870, 110), (1000, 140),
                 gaps={428: 9}),
        140,
    )
    measured = measure_stage("RUN", full, RUN_STARTS, FULL)
    expect("complet, durées", in_millis(measured.durations),
           {"REREAD": 10, "COPY": 0, "OPEN": 40, "MEASURE": 10, "BEFORE": 0, "MODIFY": 40, "AFTER": 0, "WRITE": 40,
            AFTER_THE_END: 0})
    expect("complet, écart après la mesure, rapporté à la modification", measured.gaps.get("MODIFY"), 9 * NANOS_PER_MILLI)
    expect("complet, rien rapporté à une empreinte", "BEFORE" in measured.gaps, False)

    # Une recopie faite (une valeur au milieu de sa part) n'est pas sautée.
    recopied = stage_data(segments((0, 0), (71, 5), (100, 20), (142, 30), (1000, 40)), 40)
    measured = measure_stage("RUN", recopied, RUN_STARTS, "incremental")
    expect("recopie faite", in_millis(measured.durations)["COPY"], 25)

    # Refusé à l'ouverture : la phase interrompue prend le reste.
    interrupted = stage_data(segments((0, 0), (71, 10), (142, 10)), 30)
    measured = measure_stage("RUN", interrupted, RUN_STARTS, None)
    expect("interrompue", in_millis(measured.durations).get("OPEN (interrompue)"), 20)

    # La grâce : arrondie au-dessus, sauf une seconde ronde ; jamais sous le plancher.
    expect("grâce du S9", proposed_grace_ms(2_069_100_000), 17_000)
    expect("grâce ronde", proposed_grace_ms(2_000 * NANOS_PER_MILLI), 16_000)
    expect("grâce au plancher", proposed_grace_ms(100 * NANOS_PER_MILLI), GRACE_FLOOR_MS)
    expect("grâce sans écart", proposed_grace_ms(0), GRACE_FLOOR_MS)

    # Contrôles négatifs : des segments hors d'ordre, des débuts hors d'ordre, arrêtent le script.
    refused("segments hors d'ordre", lambda: measure_stage("RUN", stage_data(segments((0, 10), (71, 5)), 20), RUN_STARTS, None),
            "segments hors d'ordre")
    refused("débuts hors d'ordre", lambda: phases_of([{"phase": "A", "start": 0}, {"phase": "B", "start": 500},
                                                     {"phase": "C", "start": 400}]), "débuts des phases hors d'ordre")

    # `k` et `c` ne viennent que des vrais documents : un cas du corpus de mesure n'y entre pas.
    def opened(case: str, input_bytes: int, pages: int) -> CaseSummary:
        return CaseSummary(case, input_bytes, FULL, {}, {}, pages, 0, 32 * input_bytes,
                           {"per_input_byte": 32, "base_bytes": 0})

    proposed = proposed_k_and_c([opened("reel--grand", 2 * MIB, 1024), opened(SYNTHETIC + "entree", 2 * MIB, 8192)])
    expect("k sans le corpus de mesure", (proposed["documents"], proposed["k"]), (1, MARGIN * 2.0))

    # L'appareil n'est pas une fiche, et un passage sans lui ne se lit pas.
    with tempfile.TemporaryDirectory() as folder:
        (Path(folder) / DEVICE_FILE).write_text('{"ro.build.type": "user"}', encoding="utf-8")
        expect("appareil lu", read_device(Path(folder)), {"ro.build.type": "user"})
        refused("appareil pris pour une fiche", lambda: read_run(Path(folder)), "aucune fiche")
        (Path(folder) / DEVICE_FILE).unlink()
        refused("passage sans appareil", lambda: read_device(Path(folder)), DEVICE_FILE)

    # Un passage sous lest (E3.3) : son résumé n'est pas une fiche, et ses fiches ne se lisent pas.
    with tempfile.TemporaryDirectory() as folder:
        (Path(folder) / NEEDS_FILE).write_text('{"heap_mib": 256, "needs": []}', encoding="utf-8")
        refused("résumé des besoins pris pour une fiche", lambda: read_run(Path(folder)), "aucune fiche")
        (Path(folder) / "mesures--x--lest-64.json").write_text(f'{{"{BALLAST}": 64}}', encoding="utf-8")
        refused("fiche sous lest", lambda: read_run(Path(folder)), "64 Mio de lest")
        (Path(folder) / "mesures--x--lest-64.json").write_text(
            f'{{"{BALLAST}": 0, "{MEASUREMENT_OUT_OF_MEMORY}": true}}', encoding="utf-8")
        refused("fiche sans étape, par manque de mémoire", lambda: read_run(Path(folder)), "hors de ses étapes")

    # Le prix de la copie (E3.4) : la médiane des répétitions, puis la droite sur les tailles, par livraison.
    def copied(case: str, mib: int, delivery: str, copy_ms: int) -> Fiche:
        nanos = copy_ms * NANOS_PER_MILLI
        stage = StageMeasure(stage="CHECK", outcome="Done", nanos=nanos, durations={"COPY": nanos}, gaps={},
                             working_pages=0, heap=0, cancelled_at=None)
        return Fiche(path=Path(case), case=case, input_bytes=mib * MIB, max_memory=1, debuggable=False, cancel=None,
                     working={}, mode=None, admitted=True, delivery=delivery, stages={"CHECK": stage})

    prices = copy_prices([copied("a", 10, "PROVIDED_PIPE", ms) for ms in (110, 120, 500)]
                         + [copied("b", 20, "PROVIDED_PIPE", 220), copied("a", 10, DIRECT, 60),
                            copied("b", 20, DIRECT, 110)])
    expect("prix du tube", (round(prices["PROVIDED_PIPE"]["fixed_ms"]), round(prices["PROVIDED_PIPE"]["ms_per_mib"])),
           (20, 10))
    expect("prix direct", (round(prices[DIRECT]["fixed_ms"]), round(prices[DIRECT]["ms_per_mib"])), (10, 5))
    refused("une seule taille", lambda: copy_prices([copied("a", 10, DIRECT, 60), copied("b", 10, DIRECT, 70)]),
            "pas de prix par Mio")

    # La relance (E3.4) : médiane et plus longue, à chaud et après l'arrêt ; un côté manquant arrête le script.
    with tempfile.TemporaryDirectory() as folder:
        entries = [{"check_ms": ms, "after_stop": False} for ms in (10, 30, 20)]
        (Path(folder) / RELAUNCH_FILE).write_text(json.dumps(entries), encoding="utf-8")
        refused("relance sans arrêt", lambda: relaunches(Path(folder)), "aucun plan après l'arrêt")
        entries += [{"check_ms": ms, "after_stop": True} for ms in (500, 700, 600)]
        (Path(folder) / RELAUNCH_FILE).write_text(json.dumps(entries), encoding="utf-8")
        relaunch = relaunches(Path(folder))
        expect("relance à chaud", (relaunch["à chaud"]["median_ms"], relaunch["à chaud"]["max_ms"]), (20, 30))
        expect("relance après l'arrêt", (relaunch["après l'arrêt"]["median_ms"], relaunch["après l'arrêt"]["max_ms"]),
               (600, 700))
        refused("relance prise pour une fiche", lambda: read_run(Path(folder)), "aucune fiche")

    for failure in failures:
        print(f"ÉCHEC {failure}")
    print(f"auto-test : {len(failures)} échec(s)")
    return 1 if failures else 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("mesures", nargs="?", type=Path)
    parser.add_argument("--annulations", type=Path)
    parser.add_argument("--copie", type=Path)
    parser.add_argument("--relance", type=Path)
    parser.add_argument("--json", type=Path)
    parser.add_argument("--auto-test", action="store_true")
    arguments = parser.parse_args()
    if arguments.auto_test:
        return auto_test()
    passages = {"mesures": arguments.mesures, "annulations": arguments.annulations, "copie": arguments.copie,
                "relance": arguments.relance}
    if not any(passages.values()):
        parser.error("un passage (des mesures, des annulations, de la copie, de la relance), ou --auto-test")
    try:
        devices = {name: read_device(folder) for name, folder in passages.items() if folder}
        summaries = summarize(read_run(arguments.mesures)) if arguments.mesures else []
        cancels = cancellation_latencies(read_run(arguments.annulations)) if arguments.annulations else None
        copies = copy_prices(read_run(arguments.copie)) if arguments.copie else None
        relaunch = relaunches(arguments.relance) if arguments.relance else None
    except FicheError as error:
        print(f"ERREUR {error}")
        return 1
    summary = report(summaries, cancels, devices, copies, relaunch)
    if arguments.json:
        arguments.json.write_text(json.dumps(summary, indent=1, ensure_ascii=False), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
