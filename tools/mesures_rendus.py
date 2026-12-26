"""Les mesures de l'échéance d'un rendu (D-062, B.3, point 2) : ce que disent les fiches de `RenderMeasuresTest`,
rapatriées de `partie-e/rendus/`.

`classement.json` donne, pour chaque document des deux corpus, l'issue de son ouverture, sa durée vue de l'appli, et la
durée du rendu de chacune de ses pages à un million de pixels. `candidats.json`, les pages les plus lentes du classement
rendues une fois au plafond de pixels. `rendus.json`, les plus lentes de ces candidates, rendues au plafond trois fois
chacune : l'appel seul, le rendu natif seul, et l'appel sous concurrence (le verrou tenu par une autre session, qui rend
au plafond la plus lente des pages seules). `ouverture.json`, cette page la plus lente rendue trois fois derrière
l'ouverture du document ouvert le plus lentement, et cette ouverture faite seule par PdfRenderer. Le script en tire, par
page :
- la médiane et le plus long de chaque mesure ;
- l'envoi et la réception : l'appel seul moins le rendu natif, en médianes ;
- l'attente : l'appel sous concurrence moins l'appel seul, en médianes.
Et la valeur que propose la règle de B7 : quatre fois le plus long appel, seul, sous concurrence ou derrière une
ouverture, arrondi à la seconde au-dessus. Le script ne fixe rien : B.3.2 décide.

Les durées ne valent que sur un vrai téléphone : un système de build `user`, sans vérification JNI. `--essai` lit
quand même le passage d'un émulateur, pour éprouver la chaîne, et le dit.

Usage :
  python -I -X utf8 tools/mesures_rendus.py <passage> [--essai] [--json <fichier>]
  python -I -X utf8 tools/mesures_rendus.py --auto-test
Code de sortie : 0 si les fiches se lisent et se tiennent.
"""

from __future__ import annotations

import argparse
import json
import math
import statistics
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path

DEVICE_FILE = "appareil.json"
RANKING_FILE = "classement.json"
CANDIDATES_FILE = "candidats.json"
FICHES_FILE = "rendus.json"
OPENING_FILE = "ouverture.json"
REPEATS = 3
RENDERED = "Rendered"
DONE = "Done"
NANOS_PER_MILLI = 1_000_000
MILLIS_PER_SECOND = 1000
# La règle de B7 (D-062) : quatre fois le plus long appel entier, sur l'appareil le plus lent mesuré.
FACTOR = 4
SHOWN = 10
MEASURES = ("alone_nanos", "native_nanos", "concurrent_nanos")
BEHIND = ("behind_nanos", "held", "native_opening_nanos")
CHECKJNI = ("dalvik.vm.checkjni", "ro.kernel.android.checkjni")


class FicheError(Exception):
    """Une fiche qui ne se tient pas : le script s'arrête plutôt que de mesurer de travers."""


@dataclass(frozen=True)
class Capped:
    """Une page mesurée au plafond : ses trois mesures, en nanosecondes."""

    document: str
    page: int
    pixels: int
    alone: list[int]
    native: list[int]
    concurrent: list[int]

    @property
    def transfer(self) -> float:
        return statistics.median(self.alone) - statistics.median(self.native)

    @property
    def wait(self) -> float:
        return statistics.median(self.concurrent) - statistics.median(self.alone)


@dataclass(frozen=True)
class Behind:
    """Une page rendue derrière l'ouverture d'un document : ses appels, la marque vue avant chacun, l'ouverture seule."""

    document: str
    page: int
    opening_document: str
    calls: list[int]
    held: list[bool]
    native_opening: list[int]


def read_json(run: Path, name: str):
    path = run / name
    if not path.is_file():
        raise FicheError(f"{name} absent de {run} : une durée doit dire d'où elle vient")
    return json.loads(path.read_text(encoding="utf-8"))


def field(fiche: dict, key: str, where: str):
    """La valeur de [key] dans [fiche], refusée si elle manque."""
    if key not in fiche:
        raise FicheError(f"{where} : {key} manque")
    return fiche[key]


def repeated(fiche: dict, key: str, where: str) -> list:
    """Les [REPEATS] valeurs de [key] dans [fiche], refusées s'il en manque ou en trop."""
    values = field(fiche, key, where)
    if len(values) != REPEATS:
        raise FicheError(f"{where} : {len(values)} valeurs de {key} au lieu de {REPEATS}")
    return values


def where_of(fiche: dict, name: str) -> str:
    return f"{name}, {field(fiche, 'document', name)} p. {field(fiche, 'page', name)}"


def capped_of(fiche: dict) -> Capped:
    """Une fiche de `rendus.json`, refusée si une mesure manque ou si un appel n'a pas rendu d'image."""
    where = where_of(fiche, FICHES_FILE)
    if any(issue != RENDERED for issue in repeated(fiche, "issues", where)):
        raise FicheError(f"{where} : un appel au plafond sans image ({fiche['issues']})")
    return Capped(fiche["document"], fiche["page"], field(fiche, "pixels", where),
                  *(repeated(fiche, key, where) for key in MEASURES))


def behind_of(fiches: list) -> Behind:
    """La fiche unique de `ouverture.json`."""
    if len(fiches) != 1:
        raise FicheError(f"{OPENING_FILE} : {len(fiches)} fiches au lieu d'une")
    fiche = fiches[0]
    where = where_of(fiche, OPENING_FILE)
    return Behind(fiche["document"], fiche["page"], field(fiche, "opening_document", where),
                  *(repeated(fiche, key, where) for key in BEHIND))


def candidates_of(fiches: list) -> list[tuple[int, str, int]]:
    """Les pages de `candidats.json`, de la plus lente au plafond à la moins lente ; chacune doit avoir rendu son image."""
    candidates = []
    for fiche in fiches:
        where = where_of(fiche, CANDIDATES_FILE)
        if field(fiche, "issue", where) != RENDERED:
            raise FicheError(f"{where} : rendue au plafond sans image ({fiche['issue']})")
        candidates.append((field(fiche, "nanos", where), fiche["document"], fiche["page"]))
    if not candidates:
        raise FicheError(f"{CANDIDATES_FILE} sans page")
    return sorted(candidates, reverse=True)


def check_device(device: dict, trial: bool) -> list[str]:
    """Ce qui fausse les durées sur [device] : refusé, sauf pour un essai, où c'est seulement dit."""
    faults = []
    if device.get("ro.build.type") != "user":
        faults.append(f"système de build {device.get('ro.build.type', '?')}, pas user")
    faults += [f"{key} = {device[key]}" for key in CHECKJNI if device.get(key) in ("1", "true")]
    if faults and not trial:
        raise FicheError(f"{DEVICE_FILE} : {' ; '.join(faults)} : les durées ne valent rien (--essai pour éprouver)")
    return faults


def longest_call(capped: list[Capped], behind: Behind) -> int:
    """Le plus long appel entier mesuré : seul, sous concurrence, ou derrière une ouverture."""
    return max([value for page in capped for value in page.alone + page.concurrent] + behind.calls)


def proposed_millis(longest: int) -> int:
    """La règle de B7 : quatre fois le plus long appel, arrondi à la seconde au-dessus."""
    return math.ceil(FACTOR * longest / NANOS_PER_MILLI / MILLIS_PER_SECOND) * MILLIS_PER_SECOND


def ms(nanos: float) -> str:
    return f"{nanos / NANOS_PER_MILLI:8.0f}"


def openings_of(ranking: list) -> list[tuple[int, str, str]]:
    """Les ouvertures du classement, de la plus lente à la moins lente : durée, document, issue."""
    return sorted(((field(document, "opening_nanos", document.get("document", RANKING_FILE)),
                    document["document"], document["outcome"]) for document in ranking), reverse=True)


def report(run: Path, trial: bool = False) -> dict:
    faults = check_device(read_json(run, DEVICE_FILE), trial)
    ranking = read_json(run, RANKING_FILE)
    candidates = candidates_of(read_json(run, CANDIDATES_FILE))
    capped = [capped_of(fiche) for fiche in read_json(run, FICHES_FILE)]
    if not capped:
        raise FicheError(f"{FICHES_FILE} sans page mesurée")
    behind = behind_of(read_json(run, OPENING_FILE))
    pages = sorted(((page["nanos"], document["document"], page["page"], page["issue"])
                    for document in ranking for page in document["pages"]), reverse=True)
    openings = openings_of(ranking)
    not_opened = [(document, outcome) for _, document, outcome in openings if outcome != DONE]
    measured = next((nanos for nanos, document, _ in openings if document == behind.opening_document), None)
    if measured is None:
        raise FicheError(f"{OPENING_FILE} : {behind.opening_document} absent de {RANKING_FILE}")
    slower_refusals = [(nanos, document) for nanos, document, outcome in openings
                       if outcome != DONE and nanos > measured]
    warnings = [f"essai : {fault}" for fault in faults]
    warnings += [f"ouverture refusée plus lente que celle mesurée ({ms(measured).strip()} ms) : {document}, "
                 f"{ms(nanos).strip()} ms" for nanos, document in slower_refusals]
    if not all(behind.held):
        warnings.append(f"marque de l'ouverture de {behind.opening_document} manquée {behind.held.count(False)} fois")

    print(f"Classement : {len(ranking)} documents, {len(pages)} pages, {len(not_opened)} non ouverts")
    for nanos, document, page, issue in pages[:SHOWN]:
        print(f"  {ms(nanos)} ms  {document} p. {page} ({issue})")
    print("Ouvertures les plus lentes, vues de l'appli :")
    for nanos, document, outcome in openings[:SHOWN]:
        print(f"  {ms(nanos)} ms  {document} ({outcome})")
    print("Candidates au plafond, une fois :")
    for nanos, document, page in candidates:
        print(f"  {ms(nanos)} ms  {document} p. {page}")
    print("Au plafond (ms, médiane / plus long) :        seul          natif   concurrence   envoi  attente")
    for page in capped:
        cells = "".join(f" {ms(statistics.median(values))} /{ms(max(values))}"
                        for values in (page.alone, page.native, page.concurrent))
        print(f"  {page.document} p. {page.page} ({page.pixels} px){cells} {ms(page.transfer)} {ms(page.wait)}")
    print(f"Derrière l'ouverture de {behind.opening_document} (ms, médiane / plus long) : "
          f"{behind.document} p. {behind.page} {ms(statistics.median(behind.calls))} /{ms(max(behind.calls))} ; "
          f"ouverture native {ms(statistics.median(behind.native_opening))} /{ms(max(behind.native_opening))}")
    longest = longest_call(capped, behind)
    proposed = proposed_millis(longest)
    print(f"Règle de B7 : {FACTOR} × {ms(longest).strip()} ms → {proposed} ms")
    for warning in warnings:
        print(f"ATTENTION {warning}")
    return {
        "proposed_millis": proposed,
        "longest_nanos": longest,
        "not_opened": not_opened,
        "warnings": warnings,
        "capped": [page.__dict__ | {"transfer_nanos": page.transfer, "wait_nanos": page.wait} for page in capped],
        "behind": behind.__dict__,
    }


def auto_test() -> int:
    failures = []
    millis = NANOS_PER_MILLI

    def fiche(concurrent: list[int], issues: list[str] | None = None) -> dict:
        return {"document": "a.pdf", "page": 0, "pixels": 16, "alone_nanos": [300 * millis, 320 * millis, 310 * millis],
                "native_nanos": [200 * millis] * 3, "concurrent_nanos": concurrent,
                "issues": [RENDERED] * 3 if issues is None else issues}

    def opening(calls: list[int], held: list[bool] | None = None) -> dict:
        return {"document": "a.pdf", "page": 0, "opening_document": "c.pdf", "behind_nanos": calls,
                "held": [True] * 3 if held is None else held, "native_opening_nanos": [50 * millis] * 3}

    def write_run(folder: Path, fiches: list[dict], behind: dict | None = None, device: dict | None = None,
                  refused_opening: int = 10, candidates: list[dict] | None = None) -> Path:
        folder.mkdir()
        if device != {}:
            (folder / DEVICE_FILE).write_text(json.dumps(device or {"ro.build.type": "user"}), encoding="utf-8")
        ranking = [{"document": "a.pdf", "outcome": DONE, "opening_nanos": 20,
                    "pages": [{"document": "a.pdf", "page": 0, "nanos": 5, "issue": RENDERED}]},
                   {"document": "b.pdf", "outcome": "Refused", "opening_nanos": refused_opening, "pages": []},
                   {"document": "c.pdf", "outcome": DONE, "opening_nanos": 30, "pages": []}]
        if candidates is None:
            candidates = [{"document": "a.pdf", "page": 0, "nanos": 400 * millis, "issue": RENDERED}]
        (folder / RANKING_FILE).write_text(json.dumps(ranking), encoding="utf-8")
        (folder / CANDIDATES_FILE).write_text(json.dumps(candidates), encoding="utf-8")
        (folder / FICHES_FILE).write_text(json.dumps(fiches), encoding="utf-8")
        (folder / OPENING_FILE).write_text(json.dumps([behind or opening([400 * millis] * 3)]), encoding="utf-8")
        return folder

    def refused(what: str, run: Path, because: str, trial: bool = False) -> None:
        try:
            report(run, trial)
            failures.append(f"{what} : accepté")
        except FicheError as error:
            if because not in str(error):
                failures.append(f"{what} : refusé pour une autre raison ({error})")

    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        # 4 × 1 001 ms = 4 004 ms, arrondi à 5 s ; la médiane de l'envoi, 310 − 200 ms ; l'attente, 700 − 310 ms.
        summary = report(write_run(root / "juste", [fiche([600 * millis, 700 * millis, 1001 * millis])]))
        if summary["proposed_millis"] != 5000:
            failures.append(f"règle : {summary['proposed_millis']} au lieu de 5000")
        page = summary["capped"][0]
        if (page["transfer_nanos"], page["wait_nanos"]) != (110 * millis, 390 * millis):
            failures.append(f"envoi et attente : {page['transfer_nanos']}, {page['wait_nanos']}")
        if summary["not_opened"] != [("b.pdf", "Refused")]:
            failures.append(f"non ouverts : {summary['not_opened']}")
        if summary["warnings"]:
            failures.append(f"avertissements sans raison : {summary['warnings']}")
        # Une seconde pile : 4 × 1 000 ms ne s'arrondit pas plus haut.
        if report(write_run(root / "pile", [fiche([1000 * millis] * 3)]))["proposed_millis"] != 4000:
            failures.append("règle : une seconde pile arrondie au-dessus")
        # La règle prend le plus long de tous les appels : derrière une ouverture, ou seul.
        behind = report(write_run(root / "ouverture", [fiche([millis] * 3)], opening([1500 * millis] + [millis] * 2)))
        if behind["proposed_millis"] != 6000:
            failures.append(f"règle sans l'appel derrière l'ouverture : {behind['proposed_millis']}")
        alone = fiche([millis] * 3) | {"alone_nanos": [millis, 2001 * millis, millis]}
        if report(write_run(root / "seul", [alone], opening([millis] * 3)))["proposed_millis"] != 9000:
            failures.append("règle sans l'appel seul")
        # Ce qui se lit mais se dit : la marque manquée, une ouverture refusée plus lente que celle mesurée.
        missed = report(write_run(root / "manquee", [fiche([millis] * 3)], opening([millis] * 3, [True, False, True]),
                                  refused_opening=40))["warnings"]
        if len(missed) != 2 or "manquée 1 fois" not in missed[1] or "b.pdf" not in missed[0]:
            failures.append(f"avertissements : {missed}")
        # L'appareil : un émulateur ou la vérification JNI faussent les durées.
        refused("sans l'appareil", write_run(root / "muet", [fiche([millis] * 3)], device={}), DEVICE_FILE)
        refused("un émulateur", write_run(root / "emu", [fiche([millis] * 3)], device={"ro.build.type": "userdebug"}),
                "pas user")
        refused("la vérification JNI", write_run(root / "jni", [fiche([millis] * 3)],
                                                 device={"ro.build.type": "user", "dalvik.vm.checkjni": "true"}),
                "checkjni")
        trial = report(write_run(root / "essai", [fiche([millis] * 3)], device={"ro.build.type": "userdebug"}), True)
        if not any("essai" in warning for warning in trial["warnings"]):
            failures.append("essai sans le dire")
        # Les fiches : une image, une clé ou une mesure qui manque.
        refused("un appel sans image", write_run(root / "vide", [fiche([millis] * 3, [RENDERED, "Ended", RENDERED])]),
                "sans image")
        refused("une issue qui manque", write_run(root / "issues", [fiche([millis] * 3, [RENDERED] * 2)]),
                "valeurs de issues")
        refused("une mesure qui manque", write_run(root / "court", [fiche([millis] * 2)]), "au lieu de 3")
        without = fiche([millis] * 3)
        del without["native_nanos"]
        refused("une clé qui manque", write_run(root / "cle", [without]), "native_nanos manque")
        refused("aucune page", write_run(root / "rien", []), "sans page")
        refused("une candidate sans image", write_run(root / "candidate", [fiche([millis] * 3)], candidates=[
            {"document": "a.pdf", "page": 0, "nanos": millis, "issue": "Ended"}]), "sans image")
        refused("derrière l'ouverture, court", write_run(root / "derriere", [fiche([millis] * 3)],
                                                        opening([millis] * 2)), "behind_nanos")
    for failure in failures:
        print(f"ÉCHEC {failure}")
    print("auto-test : " + ("ÉCHEC" if failures else "tout passe"))
    return 1 if failures else 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("run", nargs="?", type=Path, help="le dossier d'un passage, rapatrié de partie-e/rendus/")
    parser.add_argument("--essai", action="store_true", help="lit aussi le passage d'un émulateur, et le dit")
    parser.add_argument("--json", type=Path, help="écrit le résumé dans ce fichier")
    parser.add_argument("--auto-test", action="store_true")
    arguments = parser.parse_args()
    if arguments.auto_test:
        return auto_test()
    if arguments.run is None:
        parser.error("un passage, ou --auto-test")
    try:
        summary = report(arguments.run, arguments.essai)
    except FicheError as error:
        print(f"fiches refusées : {error}")
        return 1
    if arguments.json:
        arguments.json.write_text(json.dumps(summary, indent=1, ensure_ascii=False), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
