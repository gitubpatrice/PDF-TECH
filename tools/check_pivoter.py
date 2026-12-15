"""La relecture sur PC des sorties de Pivoter (D-061, E2), sans PdfBox : qpdf (pikepdf) lit la structure et le
chiffrement, PDFium (pypdfium2, le lecteur de PdfRenderer) la rotation et le rendu, pyHanko les signatures ; les
révisions se lisent dans les octets (tools/pdf_sections.py).

Ce qu'il juge, dans un passage de la matrice rapatrié de l'appareil (`out/partie-e/matrice/<appareil>-<heure>/` :
`fiches.json`, et pour chaque cas `entree.pdf`, `sortie.pdf`) :
- la fiche égale l'oracle (`corpus/pivoter.json`) : l'issue, ses termes ou ses refus dans leur ordre, le mode ; elle
  ne porte aucun problème, et l'entrée exportée est celle du corpus. Un test de l'appareil cassé ne peut donc pas
  cacher un écart ;
- chaque sortie, contre son entrée, selon l'oracle : qpdf l'ouvre sans erreur ; mêmes pages ; la rotation que lit
  PDFium est celle de l'entrée plus la demandée ; **rien d'autre ne change**, sur le graphe atteint depuis `/Root` et
  `/Info`, comparé chemin par chemin (les flux décodés), et sur des listes lisibles (signets, `/Info`, XMP,
  annotations, boîtes, champs, destinations) ; le rendu de chaque page égale celui de l'entrée tournée par qpdf
  (`Judged.turned_source` ; 32 niveaux par canal ; 50 pages tirées au sort au-delà, la graine écrite) ; le chiffrement attendu (`none`, `kept`,
  `reencrypted`) ; les droits d'usage ; en ajout, une seule révision de plus, qui ne récrit que les pages et n'y
  change que `/Rotate`, les objets que l'outil annonce (`--revision`, la fiche du point 7 d'E1), chaque signature
  telle qu'elle était dans l'entrée ; en complet, aucune révision d'avant ni sentinelle, aucune signature intacte ;
- par un tube, la même sortie que par un fichier, une fois déchiffrée (`--tubes`, un passage des familles).

Un passage joue une part du corpus (D-061, E2) : le corpus versionné, ou le corpus réel (`matrice-reel/`,
`familles-reel/`), dont les faits sont dans `corpus/reel-facts.json`. Il doit en jouer tous les cas, et aucun autre.
L'entrée exportée d'un cas réel se compare à l'empreinte de `corpus/reel.json` ; celle d'une famille réelle se lit
dans le corpus réel téléchargé (`--reel`). Un fichier réel chiffré n'a pas de propriétaire connu : son rôle ne se juge
pas.

Usage :
  python -I -X utf8 tools/check_pivoter.py <passage de la matrice> [--revision <passage>] [--tubes <passage>]
      [--corpus corpus] [--reel corpus-reel] [--graine N]
Code de sortie : 0 si tout passe.

Repris du prototype (`pdf_tech_kotlin_proto/tools/check_p6.py`, P6) : la lecture des révisions (`pdf_sections.py`),
le contrôle de la révision ajoutée (`check_added_revision`), du chiffrement, des signatures et des sentinelles, le rendu
de `check_p3.py`. Le graphe comparé chemin par chemin est neuf : `check_p6.py` réduisait une référence du catalogue à
sa présence, et un `/StructTreeRoot` ou un `/Names` changés y passaient (D-061).
"""
from __future__ import annotations

import argparse
import contextlib
import hashlib
import io
import json
import logging
import random
import re
import sys
import time
import warnings
import zlib
from collections import Counter
from dataclasses import dataclass, field
from decimal import Decimal
from pathlib import Path

import numpy as np
import pikepdf
import pypdfium2 as pdfium
from asn1crypto import pem, x509
from PIL import Image

warnings.filterwarnings("ignore", message="DSA is deprecated")  # émis par pyHanko à l'import ; sans objet ici
# pikepdf prévient qu'un mot de passe était inutile : une sortie en clair là où l'oracle la veut chiffrée, que
# `check_encryption` refuse par `is_encrypted`.
warnings.filterwarnings("ignore", message="A password was provided, but no password was needed")
from pyhanko.pdf_utils.reader import PdfFileReader  # noqa: E402
from pyhanko.sign.validation import validate_pdf_signature  # noqa: E402
from pyhanko_certvalidator import ValidationContext  # noqa: E402

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
from fetch_corpus_reel import FACTS as REAL_FACTS  # noqa: E402
from fetch_corpus_reel import MANIFEST as REAL_MANIFEST  # noqa: E402
from fetch_corpus_reel import PREFIX as REAL_PREFIX  # noqa: E402
from pdf_sections import StructureError, last_startxref, sections, startxref_repaired  # noqa: E402

logging.getLogger("pyhanko").setLevel(logging.CRITICAL)  # son analyse des révisions parle beaucoup ; on lit son verdict
# PDFium sans XFA prévient à chaque formulaire XFA (limites/) ; PdfRenderer n'a pas XFA non plus : c'est ce rendu-là.
logging.getLogger("pypdfium2").setLevel(logging.ERROR)

ORACLE = "pivoter.json"
FACTS = "FACTS.json"
PLAN = "p6/plan.json"
FICHES = "fiches.json"
TUBES = "tubes.json"
INPUT, OUTPUT = "entree.pdf", "sortie.pdf"
BY_FILE, BY_PIPE = "fichier.pdf", "tube.pdf"
DEGREES = {"QUARTER": 90, "HALF": 180, "THREE_QUARTERS": 270}
RENDER_PPI = 100
PIXEL_LEVELS = 32  # la barre de P6 : aucun pixel à plus de 32 niveaux sur un canal
SAMPLED_PAGES = 50
REAL_DIGITS = 4  # un réel récrit par PdfBox peut changer au-delà (COSFloat) : comparé arrondi, comme en P6
WRONG_PASSWORD = "mauvais-mot-de-passe"
PERMISSIONS = ("accessibility", "extract", "modify_annotation", "modify_assembly", "modify_form", "modify_other",
               "print_lowres", "print_highres")
# Ce qu'une section de références ajoute à son trailer, table classique ou en flux (ISO 32000, 7.5.5 et 7.5.8).
TRAILER_SECTION_KEYS = {"/Prev", "/Size", "/ID", "/Type", "/W", "/Index", "/Length", "/Filter", "/DecodeParms"}
USAGE_RIGHTS = ("/UR3", "/UR")
MAX_DIFFERENCES = 20  # par sortie : au-delà, le premier écart suffit à juger


class Motif:
    """Le motif de chaque refus : un sabotage du juge doit être refusé pour le sien (tools/sabotage_juge_pivoter.py)."""

    FICHE = "fiche"
    ISSUE = "issue"
    ENTREE = "entree"
    QPDF = "qpdf"
    PAGES = "pages"
    LECTEUR = "lecteur"
    ROTATION = "rotation"
    OBJETS = "objets"
    SIGNETS = "signets"
    INFO = "info"
    XMP = "xmp"
    ANNOTATIONS = "annotations"
    BOITES = "boites"
    CHAMPS = "champs"
    DESTINATIONS = "destinations"
    RENDU = "rendu"
    CHIFFREMENT = "chiffrement"
    DROITS = "droits"
    METHODE = "methode"
    MOTS_DE_PASSE = "mots-de-passe"
    DROITS_USAGE = "droits-usage"
    PREFIXE = "prefixe"
    REVISION = "revision"
    REVISION_OBJETS = "revision-objets"
    REVISION_CLES = "revision-cles"
    IDENTIQUE = "identique"
    ANNONCE = "annonce"
    SIGNATURES = "signatures"
    ANCIENNE = "ancienne-revision"
    SENTINELLE = "sentinelle"
    TUBE = "tube"


# --- Le rapport ---------------------------------------------------------------------------------------------------


@dataclass(frozen=True)
class Problem:
    label: str
    motif: str
    message: str


@dataclass
class Report:
    problems: list[Problem] = field(default_factory=list)
    notes: list[str] = field(default_factory=list)

    def check(self, ok: bool, label: str, motif: str, message: str) -> bool:
        if not ok:
            self.problems.append(Problem(label, motif, message))
        return ok

    def note(self, label: str, message: str) -> None:
        self.notes.append(f"{label} : {message}")

    def merge(self, other: Report) -> None:
        self.problems += other.problems
        self.notes += other.notes

    def motifs(self) -> set[str]:
        return {p.motif for p in self.problems}


# --- Le corpus et l'oracle ----------------------------------------------------------------------------------------


@dataclass(frozen=True)
class Passwords:
    user: str
    owner: str | None  # inconnu pour un fichier réel (reel-facts.json), sauf s'il est l'utilisateur

    @property
    def strongest(self) -> str:
        """Le mot de passe qui ouvre avec le plus de droits connus : le propriétaire, sinon l'utilisateur."""
        return self.user if self.owner is None else self.owner


@dataclass(frozen=True)
class Case:
    id: str
    input: str  # chemin dans le corpus
    password: str | None
    rotation: str
    expected: dict
    pages: int | None
    renderer: dict  # l'oracle : PdfRenderer (PDFium, sans mot de passe) ouvre-t-il l'entrée, la sortie ?

    @property
    def mode(self) -> str:
        return self.expected["mode"]

    @property
    def degrees(self) -> int:
        return DEGREES[self.rotation]

    @property
    def real(self) -> bool:
        """Du corpus réel (D-061, E2) : son entrée n'est pas dans le dépôt, mais dans corpus-reel/."""
        return self.input.startswith(REAL_PREFIX)

    def consequence(self, name: str) -> bool:
        return name in self.expected.get("consequences", [])


@dataclass(frozen=True)
class Corpus:
    root: Path
    real_folder: Path  # où tools/fetch_corpus_reel.py a téléchargé le corpus réel
    cases: dict[str, Case]
    families: dict[str, str]
    facts: dict[str, dict]  # FACTS.json, puis reel-facts.json
    real_digests: dict[str, str]  # l'empreinte SHA-256 de chaque fichier réel, par son nom dans l'oracle (reel.json)
    certificate: x509.Certificate  # la racine de confiance des signatures de p6/
    sentinels: dict[str, list[str]]

    @staticmethod
    def load(root: Path, real_folder: Path) -> Corpus:
        oracle = json.loads((root / ORACLE).read_text(encoding="utf-8"))
        cases = {c["id"]: Case(c["id"], c["input"], c["password"], c["rotation"], c["expected"], c["pages"],
                               c["pdfium"]) for c in oracle["cases"]}
        plan = json.loads((root / PLAN).read_text(encoding="utf-8"))
        _, _, der = pem.unarmor((root / plan["certificate"]).read_bytes())
        facts = {name: entry for path in (FACTS, REAL_FACTS)
                 for name, entry in json.loads((root / path).read_text(encoding="utf-8"))["files"].items()}
        digests = {REAL_PREFIX + item["name"]: item["sha256"]
                   for item in json.loads((root / REAL_MANIFEST).read_text(encoding="utf-8"))["files"]}
        return Corpus(root, real_folder, cases, oracle["families"], facts, digests, x509.Certificate.load(der),
                      plan["sentinels"])

    def input_of(self, case: Case) -> Path:
        """L'entrée de [case] sur ce PC : dans le dépôt, ou dans corpus-reel/."""
        return self.real_folder / case.input.removeprefix(REAL_PREFIX) if case.real else self.root / case.input

    def is_input(self, case: Case, data: bytes) -> bool:
        """[data] est l'entrée de [case] : celle du dépôt, ou le fichier réel que fixe son empreinte dans reel.json."""
        if case.real:
            return hashlib.sha256(data).hexdigest() == self.real_digests[case.input]
        return data == self.input_of(case).read_bytes()

    def of_part(self, real: bool) -> tuple[dict[str, Case], dict[str, str]]:
        """Les cas et les familles du corpus versionné, ou du réel : un passage n'en joue qu'un (D-061, E2)."""
        cases = {id_: case for id_, case in self.cases.items() if case.real == real}
        return cases, {family: id_ for family, id_ in self.families.items() if id_ in cases}

    def judged(self, case: Case, source: Path, output: Path, label: str | None = None) -> Judged:
        """Une sortie à juger, avec ce que les faits disent de son entrée : abîmée ou non, ses signatures, et ses deux
        mots de passe si elle est chiffrée."""
        facts = self.facts[case.input]
        encryption = facts.get("encryption")
        passwords = Passwords(encryption["user"] or "", encryption["owner"]) if encryption else None
        return Judged(case, label or case.id, source, output, passwords, bool(facts["damaged"]),
                      facts.get("signatures"))


# --- La fiche, face à l'oracle ------------------------------------------------------------------------------------
# La fiche écrit l'issue telle que Kotlin l'imprime (`toString`) ; l'oracle, dans les mots de tools/make_corpus_p6.py.
# La traduction est celle d'`OracleVerdicts` (engine/src/androidTest), dans l'autre sens.

SIMPLE_REFUSALS = {"unreadable": "Unreadable", "password_required": "PasswordRequired",
                   "wrong_password": "WrongPassword", "certificate_encryption": "CertificateEncryption",
                   "unknown_encryption": "UnknownEncryption", "repair_needs_both_passwords": "RepairNeedsBothPasswords",
                   "repair_cannot_keep_passwords": "RepairCannotKeepPasswords"}


def kotlin_refusal(reason: dict) -> str:
    name = reason["reason"]
    if name in SIMPLE_REFUSALS:
        return SIMPLE_REFUSALS[name]
    if name == "permission":
        right = reason["permission"]
        return f"RightDenied(right={'PRINT' if right == 'print_lowres' else right.upper()})"
    if name == "certification":
        return f"Certified(allowed={reason['allowed']})"
    if name == "signature_lock":
        return f"SignatureLocked(allowed={reason['allowed']})"
    if name == "locked_field":
        return f"LockedField(field={reason['field']})"
    raise ValueError(f"motif inconnu de l'oracle : {name}")


def camel(name: str) -> str:
    return "".join(part.capitalize() for part in name.split("_"))


def check_fiche(fiche: dict, case: Case, folder: Path, corpus: Corpus, report: Report) -> None:
    label = case.id
    report.check(not fiche["problems"] and fiche["unplayed"] is None, label, Motif.FICHE,
                 f"la fiche porte {fiche['problems'] or fiche['unplayed']}")
    expected = case.expected
    if expected["mode"] == "refused":
        outcome = f"Refused(reasons=[{', '.join(kotlin_refusal(r) for r in expected['reasons'])}])"
        report.check(fiche["outcome"] == outcome, label, Motif.ISSUE, f"{fiche['outcome']}, attendu {outcome}")
    else:
        report.check(fiche["outcome"].startswith("Done(") and fiche["mode"] == expected["mode"]
                     and fiche["consequences"] == sorted(camel(c) for c in expected["consequences"])
                     and fiche["notices"] == sorted(camel(n) for n in expected["notices"]), label, Motif.ISSUE,
                     f"{fiche['outcome']}, {fiche['mode']}, {fiche['consequences']}, {fiche['notices']} ; "
                     f"attendu {expected}")
    exported = folder / INPUT
    report.check(exported.exists() and corpus.is_input(case, exported.read_bytes()), label, Motif.ENTREE,
                 "l'entrée exportée n'est pas celle du corpus")
    report.check((folder / OUTPUT).exists() == (expected["mode"] != "refused"), label, Motif.ISSUE,
                 "une sortie sans Done, ou un Done sans sortie")


# --- Une sortie, face à son entrée --------------------------------------------------------------------------------


@dataclass
class Judged:
    """Une sortie et de quoi la juger : son cas, son entrée, les mots de passe de l'entrée."""

    case: Case
    label: str
    source: Path
    output: Path
    passwords: Passwords | None
    damaged: bool
    signatures: int | None  # FACTS.json : combien l'entrée en porte ; inconnu pour une entrée abîmée

    @property
    def password(self) -> str:
        return self.case.password or ""

    def read(self, path: Path) -> bytes:
        """La sortie telle qu'écrite ; l'entrée au startxref faux, ramenée à sa dernière table (`startxref_repaired`),
        pour qpdf comme pour pyHanko. La sortie n'est jamais reprise : un startxref faux y est un défaut."""
        data = path.read_bytes()
        repaired = startxref_repaired(data) if path == self.source else None
        return data if repaired is None else repaired

    def open(self, path: Path, password: str | None = None) -> pikepdf.Pdf:
        return pikepdf.open(io.BytesIO(self.read(path)), password=self.password if password is None else password)

    def pdfium(self, path: Path) -> pdfium.PdfDocument:
        """Ouvert par PDFium avec le mot de passe du cas ; sans lui, par l'utilisateur de FACTS.json : PDFium n'essaie
        jamais un mot de passe vide comme mot de passe propriétaire (`limites/chiffre-proprietaire-vide.pdf`). L'entrée
        abîmée que PDFium refuse (`tronque-*.pdf`, l'oracle le dit) lui est donnée réparée par qpdf."""
        password = self.password or (self.passwords.user if self.passwords else None)
        if path == self.source and not self.case.renderer["input"] and self.passwords is None:
            with self.open(path) as pdf:
                buffer = io.BytesIO()
                pdf.save(buffer)
            return pdfium.PdfDocument(buffer.getvalue())
        return pdfium.PdfDocument(self.read(path), password=password or None)

    def turned_source(self) -> pdfium.PdfDocument:
        """L'entrée, la référence du rendu : chaque page reçoit par qpdf, en mémoire et en clair, le /Rotate attendu
        (celui que PDFium lit, plus la rotation demandée), puis passe à PDFium. Rendue ainsi, elle suit le chemin de la
        sortie. Le paramètre de rotation du rendu compose la page autrement : sur de vrais fichiers, des images se
        rééchantillonnent et des bords se lissent autrement, et même une rotation par qpdf différait de milliers de
        pixels (D-061, E2)."""
        rotations = rotations_by_pdfium(self, self.source)
        with self.open(self.source) as pdf:
            for page, rotation in zip(pdf.pages, rotations, strict=True):
                page.obj.Rotate = (rotation + self.case.degrees) % 360
            buffer = io.BytesIO()
            pdf.save(buffer, encryption=False)
        return pdfium.PdfDocument(buffer.getvalue())


def judge_output(corpus: Corpus, case: Case, source: Path, output: Path, announced: list[str] | None = None,
                 label: str | None = None, seed: int = 0) -> Report:
    """Tous les contrôles d'une sortie de [case], écrite depuis [source] ; [announced], les objets que l'outil
    annonce (`n g`), pour un ajout."""
    report = Report()
    judged = corpus.judged(case, source, output, label)
    try:
        with judged.open(output) as pdf:
            problems = pdf.check_pdf_syntax()
    except pikepdf.PasswordError:
        report.check(False, judged.label, Motif.MOTS_DE_PASSE, "le mot de passe du cas n'ouvre pas la sortie")
        return report
    except Exception as error:  # noqa: BLE001 - toute erreur de lecture est un échec, nommé
        report.check(False, judged.label, Motif.QPDF, f"qpdf ne lit pas la sortie ({error})")
        return report
    report.check(not problems, judged.label, Motif.QPDF, f"qpdf signale {problems[:3]}")
    if not check_pages(judged, report):
        return report
    if not case.renderer["input"] and judged.passwords is None:
        report.note(judged.label, "entrée abîmée que PDFium refuse : lue par lui après la réparation de qpdf")
    check_renderer(judged, report)
    pdfium_reads = check_pdfium_reads(judged, report)
    if pdfium_reads:
        check_rotation(judged, report)
    check_objects(judged, report)
    check_lists(judged, report)
    if pdfium_reads:
        check_rendering(judged, report, seed)
    check_encryption(judged, report)
    check_usage_rights(judged, report)
    check_signatures(judged, corpus, report)
    if case.mode == "incremental":
        check_added_revision(judged, announced, report)
    else:
        check_single_revision(judged, corpus.sentinels.get(case.input, []), report)
    return report


def check_pages(judged: Judged, report: Report) -> bool:
    with judged.open(judged.source) as before, judged.open(judged.output) as after:
        count, expected = len(after.pages), len(before.pages)
    expected = judged.case.pages if judged.case.pages is not None else expected
    return report.check(count == expected, judged.label, Motif.PAGES, f"{count} pages, l'entrée en a {expected}")


def check_renderer(judged: Judged, report: Report) -> None:
    """PdfRenderer, qui n'a pas de mot de passe, ouvre la sortie si et seulement si l'oracle le dit : une sortie en
    clair, oui ; une sortie chiffrée, non ; un fichier abîmé, réparé, oui."""
    try:
        pdfium.PdfDocument(str(judged.output)).close()
        opened = True
    except pdfium.PdfiumError:
        opened = False
    expected = judged.case.renderer["output"]
    report.check(opened == expected, judged.label, Motif.LECTEUR,
                 f"PDFium sans mot de passe {'ouvre' if opened else 'refuse'} la sortie, l'oracle dit le contraire")


def check_pdfium_reads(judged: Judged, report: Report) -> bool:
    """PDFium lit la sortie avec le mot de passe du cas ; sinon, ni rotation ni rendu à lire (un `/P` qui ne
    s'accorde plus avec `/Perms`, en R6 : PDFium refuse alors le mot de passe)."""
    try:
        judged.pdfium(judged.output).close()
        return True
    except pdfium.PdfiumError as error:
        return report.check(False, judged.label, Motif.LECTEUR, f"PDFium ne lit pas la sortie ({error})")


def rotations_by_pdfium(judged: Judged, path: Path) -> list[int]:
    document = judged.pdfium(path)
    try:
        return [document[index].get_rotation() for index in range(len(document))]
    finally:
        document.close()


def check_rotation(judged: Judged, report: Report) -> None:
    """La rotation de chaque page de la sortie, lue par PDFium : celle de l'entrée plus la demandée."""
    before = rotations_by_pdfium(judged, judged.source)
    after = rotations_by_pdfium(judged, judged.output)
    expected = [(rotation + judged.case.degrees) % 360 for rotation in before]
    wrong = [f"page {i + 1} : {a}, attendu {e}" for i, (a, e) in enumerate(zip(after, expected)) if a != e]
    report.check(not wrong, judged.label, Motif.ROTATION, "; ".join(wrong[:5]))


# --- Rien d'autre ne change : le graphe, chemin par chemin --------------------------------------------------------

Ref = tuple[int, int]


def ref_of(value) -> Ref | None:
    return value.objgen if isinstance(value, pikepdf.Object) and value.is_indirect else None


def kind_of(value) -> str:
    if value is None:
        return "null"
    if isinstance(value, bool):
        return "boolean"
    if isinstance(value, (int, float, Decimal)):
        return "number"
    if isinstance(value, pikepdf.Stream):
        return "stream"
    if isinstance(value, pikepdf.Dictionary):
        return "dictionary"
    if isinstance(value, pikepdf.Array):
        return "array"
    if isinstance(value, pikepdf.Name):
        return "name"
    if isinstance(value, pikepdf.String):
        return "string"
    return type(value).__name__


def scalar(value):
    """Une valeur simple, comparable : un nombre arrondi ([REAL_DIGITS]), une chaîne par ses octets."""
    if isinstance(value, bool) or value is None:
        return value
    if isinstance(value, (int, float, Decimal)):
        return round(float(value), REAL_DIGITS)
    if isinstance(value, pikepdf.String):
        return bytes(value)
    return str(value)


def stream_data(stream: pikepdf.Stream) -> bytes:
    try:
        return stream.read_bytes()
    except pikepdf.PdfError:  # filtre que qpdf ne décode pas : les octets bruts
        return stream.read_raw_bytes()


# La forme d'un flux, que toute réécriture peut changer : son contenu se compare décodé (qpdf écrit `/Filter
# /FlateDecode` là où l'entrée avait `[/FlateDecode]`, et compresse un flux qui ne l'était pas).
STREAM_ENCODING = frozenset({"/Length", "/Filter", "/DecodeParms"})


@dataclass
class Admitted:
    """Ce qui peut changer entre l'entrée et la sortie (D-061, E2) : `/Rotate` sur les pages ; en complet, `/Version`,
    `/Perms` quand les droits d'usage sont retirés (jugés à part), et, rechiffré en R6, des `/Extensions` ajoutées qui
    ne déclarent que l'extension `/ADBE` (le niveau 8 d'Adobe, qu'un auteur déclare pour AES-256 dans un PDF 1.7 : qpdf
    le fait, PdfBox non)."""

    pages: set[Ref]
    full: bool
    usage_rights_lost: bool
    reencrypted: bool

    def keys(self, path: str, old, new) -> set[str]:
        skipped = set()
        if ref_of(old) in self.pages:
            skipped.add("/Rotate")
        if path == "/Root" and self.full:
            skipped.add("/Version")
            if self.usage_rights_lost:
                skipped.add("/Perms")
            extensions = new.get("/Extensions")
            if (self.reencrypted and "/Extensions" not in old and isinstance(extensions, pikepdf.Dictionary)
                    and set(extensions.keys()) <= {"/ADBE"}):
                skipped.add("/Extensions")
        return skipped


def differences(pairs: list[tuple[str, object, object]], admitted: Admitted | None) -> list[str]:
    """Les écarts entre deux graphes, parcourus ensemble depuis [pairs] (chemin, avant, après). Chaque paire d'objets
    numérotés se compare une fois : les `/Parent` font des cycles, et les numéros changent dans une réécriture
    complète. Les flux se comparent décodés, hors de leur forme ([STREAM_ENCODING])."""
    seen: set[tuple[Ref | None, Ref | None]] = set()
    found: list[str] = []
    pending = list(reversed(pairs))
    while pending and len(found) < MAX_DIFFERENCES:
        path, old, new = pending.pop()
        refs = (ref_of(old), ref_of(new))
        if refs != (None, None):
            if refs in seen:
                continue
            seen.add(refs)
        kind = kind_of(old)
        if kind != kind_of(new):
            found.append(f"{path} : {kind} devenu {kind_of(new)}")
            continue
        if kind in ("dictionary", "stream"):
            skipped = admitted.keys(path, old, new) if admitted else set()
            if kind == "stream":
                skipped |= STREAM_ENCODING
                if stream_data(old) != stream_data(new):
                    found.append(f"{path} : flux changé")
            for key in sorted((set(old.keys()) | set(new.keys())) - skipped):
                if key not in new:
                    found.append(f"{path}{key} perdu")
                elif key not in old:
                    found.append(f"{path}{key} ajouté")
                else:
                    pending.append((f"{path}{key}", old[key], new[key]))
        elif kind == "array":
            if len(old) != len(new):
                found.append(f"{path} : {len(old)} éléments devenus {len(new)}")
            else:
                pending.extend((f"{path}[{i}]", a, b) for i, (a, b) in reversed(list(enumerate(zip(old, new)))))
        elif scalar(old) != scalar(new):
            found.append(f"{path} : {scalar(old)!r} devenu {scalar(new)!r}")
    return found


ROOTS = ("/Root", "/Info")


def root_pairs(before: pikepdf.Pdf, after: pikepdf.Pdf, roots: tuple[str, ...] = ROOTS) -> list:
    return [(key, before.trailer.get(key), after.trailer.get(key)) for key in roots]


def recovered_info(judged: Judged, before: pikepdf.Pdf, after: pikepdf.Pdf) -> bool:
    """Une entrée abîmée qui a perdu son trailer (`tronque-*.pdf`) : qpdf le reconstruit sans `/Info`, PdfBox retrouve
    le dictionnaire d'information parmi les objets. Admis si la sortie rattache, mot pour mot, un dictionnaire de
    l'entrée — rien d'inventé."""
    if not judged.damaged or "/Info" in before.trailer or "/Info" not in after.trailer:
        return False
    info = shallow(after.trailer.Info)
    return any(shallow(obj) == info for obj in before.objects if isinstance(obj, pikepdf.Dictionary))


def compared_roots(judged: Judged, before: pikepdf.Pdf, after: pikepdf.Pdf, report: Report) -> tuple[str, ...]:
    if recovered_info(judged, before, after):
        report.note(judged.label, "entrée abîmée : son /Info, que qpdf ne rattache pas, retrouvé par PdfBox")
        return ("/Root",)
    return ROOTS


def check_objects(judged: Judged, report: Report) -> None:
    """Le graphe atteint depuis `/Root` et `/Info`, entier : seul ce que [Admitted] permet a changé."""
    with judged.open(judged.source) as before, judged.open(judged.output) as after:
        admitted = Admitted({page.obj.objgen for page in before.pages}, judged.case.mode == "full",
                            judged.case.consequence("usage_rights_lost"),
                            judged.case.expected.get("encryption") == "reencrypted")
        found = differences(root_pairs(before, after, compared_roots(judged, before, after, report)), admitted)
    report.check(not found, judged.label, Motif.OBJETS, "; ".join(found[:5]))


# --- Rien d'autre ne change : des listes lisibles -----------------------------------------------------------------
# Le graphe voit tout ; ces listes disent ce qui a changé dans les mots d'un lecteur (P6, `check_kept`).


def rounded(box) -> tuple[float, ...]:
    return tuple(round(float(v), 3) for v in box)


def outline_of(pdf: pikepdf.Pdf) -> list:
    def walk(items) -> list:
        return [(item.title, walk(item.children)) for item in items]

    with pdf.open_outline() as outline:
        return walk(outline.root)


def fields_of(pdf: pikepdf.Pdf) -> dict[str, str]:
    """Chaque champ terminal, par nom complet, et sa valeur (`/V`, héritée)."""
    form = pdf.Root.get("/AcroForm")
    found: dict[str, str] = {}
    pending = [(node, "", None) for node in (form.get("/Fields", []) if form is not None else [])]
    while pending:
        node, prefix, value = pending.pop()
        title = node.get("/T")
        name = prefix + ("." if prefix and title is not None else "") + (str(title) if title is not None else "")
        value = node.get("/V", value)
        named = [kid for kid in node.get("/Kids", []) if "/T" in kid]
        if named:
            pending.extend((kid, name, value) for kid in named)
        else:
            found[name] = repr(scalar(value)) if not isinstance(value, (pikepdf.Array, pikepdf.Dictionary)) else "…"
    return found


def destinations_of(pdf: pikepdf.Pdf) -> list[str]:
    names = []
    dests = pdf.Root.get("/Names", {}).get("/Dests") if isinstance(pdf.Root.get("/Names"), pikepdf.Dictionary) else None
    if dests is not None:
        names = [str(name) for name in pikepdf.NameTree(dests).keys()]
    old = pdf.Root.get("/Dests")
    return sorted(names + ([str(k) for k in old.keys()] if isinstance(old, pikepdf.Dictionary) else []))


def xmp_of(pdf: pikepdf.Pdf) -> bytes | None:
    metadata = pdf.Root.get("/Metadata")
    return stream_data(metadata) if isinstance(metadata, pikepdf.Stream) else None


def annotation(value) -> tuple:
    return (str(value.get("/Subtype")), rounded(value.get("/Rect", [])), scalar(value.get("/Contents")),
            scalar(value.get("/T")))


def snapshot(pdf: pikepdf.Pdf) -> dict:
    info = pdf.trailer.get("/Info")
    return {
        Motif.SIGNETS: outline_of(pdf),
        Motif.INFO: {str(k): scalar(v) for k, v in info.items()} if isinstance(info, pikepdf.Dictionary) else {},
        Motif.XMP: xmp_of(pdf),
        Motif.ANNOTATIONS: [[annotation(a) for a in page.obj.get("/Annots", [])] for page in pdf.pages],
        Motif.BOITES: [(rounded(page.mediabox), rounded(page.cropbox)) for page in pdf.pages],
        Motif.CHAMPS: fields_of(pdf),
        Motif.DESTINATIONS: destinations_of(pdf),
    }


def check_lists(judged: Judged, report: Report) -> None:
    with judged.open(judged.source) as before, judged.open(judged.output) as after:
        expected, actual = snapshot(before), snapshot(after)
        if recovered_info(judged, before, after):
            del expected[Motif.INFO]
    for motif, value in expected.items():
        report.check(actual[motif] == value, judged.label, motif, f"{str(actual[motif])[:160]}, attendu "
                                                                  f"{str(value)[:160]}")


# --- Le rendu -----------------------------------------------------------------------------------------------------


def render(page: pdfium.PdfPage) -> Image.Image:
    """La page rendue par PDFium, selon son /Rotate, widgets compris."""
    return page.render(scale=RENDER_PPI / 72, draw_annots=True, may_draw_forms=True).to_pil().convert("RGB")


def check_rendering(judged: Judged, report: Report, seed: int) -> None:
    """Chaque page de la sortie, rendue, égale celle de l'entrée tournée par qpdf de la rotation demandée."""
    source, output = judged.turned_source(), judged.pdfium(judged.output)
    source.init_forms()  # sans environnement de formulaire, PDFium ne dessine aucun widget
    output.init_forms()
    try:
        indexes = list(range(len(source)))
        if len(indexes) > SAMPLED_PAGES:
            indexes = sorted(random.Random(seed).sample(indexes, SAMPLED_PAGES))
            report.note(judged.label, f"{SAMPLED_PAGES} pages rendues sur {len(source)}, graine {seed}")
        for index in indexes:
            before, after = render(source[index]), render(output[index])
            if not report.check(before.size == after.size, judged.label, Motif.RENDU,
                                f"page {index + 1}, rendu {after.size}, attendu {before.size}"):
                continue
            changed = np.abs(np.asarray(before, dtype=np.int16) - np.asarray(after, dtype=np.int16)).max(axis=2)
            count = int((changed > PIXEL_LEVELS).sum())
            report.check(count == 0, judged.label, Motif.RENDU, f"page {index + 1}, {count} pixel(s) changé(s)")
    finally:
        source.close()
        output.close()


# --- Le chiffrement et les droits d'usage -------------------------------------------------------------------------


def check_encryption(judged: Judged, report: Report) -> None:
    """`none` : en clair. `kept` : le même /Encrypt. `reencrypted` : AES-256, R6. Dans les deux derniers, les deux
    mots de passe d'origine ouvrent chacun dans son rôle (le propriétaire, s'il est connu), les droits sont ceux de
    l'entrée (`allow`, qui lit /P quel que soit le mot de passe), et un faux est refusé."""
    label, expected = judged.label, judged.case.expected["encryption"]
    if expected == "none":
        with judged.open(judged.output) as pdf:
            report.check(not pdf.is_encrypted, label, Motif.CHIFFREMENT, "sortie chiffrée, attendue en clair")
        return
    passwords = judged.passwords
    if not report.check(passwords is not None, label, Motif.CHIFFREMENT, "chiffrement attendu, entrée en clair"):
        return
    try:
        owner = pikepdf.open(judged.output, password=passwords.strongest)
        user = pikepdf.open(judged.output, password=passwords.user)
    except pikepdf.PasswordError:
        report.check(False, label, Motif.MOTS_DE_PASSE, "un mot de passe d'origine n'ouvre plus la sortie")
        return
    with owner, user, judged.open(judged.source, passwords.strongest) as source:
        if not report.check(owner.is_encrypted, label, Motif.CHIFFREMENT, "sortie en clair, chiffrement attendu"):
            return
        report.check(owner.owner_password_matched or passwords.owner is None, label, Motif.MOTS_DE_PASSE,
                     "le mot de passe propriétaire d'origine n'ouvre pas en propriétaire")
        report.check(user.user_password_matched or passwords.user == passwords.owner, label, Motif.MOTS_DE_PASSE,
                     "le mot de passe utilisateur d'origine n'ouvre pas en utilisateur")
        rights = {name: getattr(owner.allow, name) for name in PERMISSIONS}
        original = {name: getattr(source.allow, name) for name in PERMISSIONS}
        changed = {name: rights[name] for name in PERMISSIONS if rights[name] != original[name]}
        report.check(not changed, label, Motif.DROITS, f"droits changés : {changed}")
        if expected == "reencrypted":
            method = owner.encryption
            report.check(method.R == 6 and method.bits == 256 and method.stream_method.name == "aesv3"
                         and method.string_method.name == "aesv3", label, Motif.METHODE,
                         f"rechiffré en R{method.R}, {method.bits} bits, {method.stream_method.name}")
        else:
            found = differences([("/Encrypt", source.trailer.get("/Encrypt"), owner.trailer.get("/Encrypt"))], None)
            report.check(not found, label, Motif.METHODE, f"/Encrypt changé : {'; '.join(found[:3])}")
    try:
        pikepdf.open(judged.output, password=WRONG_PASSWORD).close()
        report.check(False, label, Motif.MOTS_DE_PASSE, "un faux mot de passe ouvre la sortie")
    except pikepdf.PasswordError:
        pass


def usage_rights_of(pdf: pikepdf.Pdf) -> list[str]:
    perms = pdf.Root.get("/Perms")
    return sorted(str(k) for k in perms.keys()) if isinstance(perms, pikepdf.Dictionary) else []


def check_usage_rights(judged: Judged, report: Report) -> None:
    """En complet, `/UR3` et `/UR` retirés quand les termes les disent perdus (le reste de `/Perms` gardé), gardés
    sinon ; le graphe juge le second cas. En ajout, le catalogue n'est pas réécrit : le graphe juge aussi."""
    if judged.case.mode != "full" or not judged.case.consequence("usage_rights_lost"):
        return
    with judged.open(judged.source) as before, judged.open(judged.output) as after:
        expected = [k for k in usage_rights_of(before) if k not in USAGE_RIGHTS]
        actual = usage_rights_of(after)
    report.check(actual == expected, judged.label, Motif.DROITS_USAGE, f"/Perms {actual}, attendu {expected}")


# --- Les signatures (pyHanko) -------------------------------------------------------------------------------------


def embedded_signatures(judged: Judged, path: Path) -> list:
    reader = PdfFileReader(io.BytesIO(judged.read(path)), strict=False)
    if reader.encrypted:
        reader.decrypt(judged.password)
    return reader.embedded_signatures


@dataclass(frozen=True)
class SignatureState:
    """Ce que pyHanko dit d'une signature : intacte (le condensé couvre ses octets), valide (la signature elle-même),
    de confiance (jusqu'à la racine donnée), ce qu'elle couvre, et comment il voit ce qui la suit."""

    intact: bool
    valid: bool
    trusted: bool
    coverage: str
    level: str | None

    @staticmethod
    def of(embedded, root: x509.Certificate) -> SignatureState:
        """Une signature que pyHanko ne sait plus lire (sa valeur abîmée) : rien de vrai, et la raison."""
        try:
            status = validate_pdf_signature(embedded, ValidationContext(trust_roots=[root], allow_fetching=False))
        except Exception as error:  # noqa: BLE001 - nommée dans l'état, que le contrôle compare
            return SignatureState(False, False, False, f"illisible ({type(error).__name__})", None)
        level = status.modification_level
        return SignatureState(status.intact, status.valid, status.trusted, status.coverage.name,
                              level.name if level else None)


def check_signatures(judged: Judged, corpus: Corpus, report: Report) -> None:
    """Chaque signature de l'entrée, comparée à elle-même dans la sortie (la racine de confiance : le certificat du
    corpus pour p6/, son propre certificat sinon ; une signature déjà rompue dans l'entrée existe :
    `limites/verrous-multiples.pdf`). En ajout : présente, aussi intacte, valide et de confiance qu'avant ; celle qui
    couvrait le fichier couvre sa révision ; une intacte voit la révision ajoutée comme une modification (`OTHER`).
    En complet : celle qui était intacte ne l'est plus, comme les termes l'annoncent."""
    label, case = judged.label, judged.case
    if judged.signatures == 0:
        return
    try:
        signed = embedded_signatures(judged, judged.source)
    except Exception as error:  # noqa: BLE001 - nommée : un échec si FACTS.json y compte des signatures
        if report.check(judged.signatures is None, label, Motif.SIGNATURES,
                        f"pyHanko ne lit pas l'entrée, qui porte {judged.signatures} signature(s) ({error})"):
            report.note(label, f"entrée abîmée que pyHanko ne lit pas ({type(error).__name__}) : signatures inconnues")
        return
    if not report.check(judged.signatures in (None, len(signed)), label, Motif.SIGNATURES,
                        f"pyHanko lit {len(signed)} signature(s) dans l'entrée, FACTS.json {judged.signatures}"):
        return
    try:
        signatures = {s.field_name: s for s in embedded_signatures(judged, judged.output)}
    except Exception as error:  # noqa: BLE001 - nommée dans l'échec
        report.check(case.mode == "full", label, Motif.SIGNATURES, f"pyHanko ne lit pas la sortie ({error})")
        return
    for original in signed:
        name = original.field_name
        root = corpus.certificate if case.input.startswith("p6/") else original.signer_cert
        before = SignatureState.of(original, root)
        embedded = signatures.get(name)
        if case.mode == "full":
            after = SignatureState.of(embedded, root) if embedded is not None else None
            report.check(after is None or not after.intact or not before.intact, label, Motif.SIGNATURES,
                         f"{name} annoncée perdue, encore intacte")
            continue
        if not report.check(embedded is not None, label, Motif.SIGNATURES, f"signature {name} absente de la sortie"):
            continue
        after = SignatureState.of(embedded, root)
        expected = SignatureState(before.intact, before.valid, before.trusted,
                                  "ENTIRE_REVISION" if before.coverage == "ENTIRE_FILE" else before.coverage,
                                  "OTHER" if before.intact else before.level)
        report.check(after == expected, label, Motif.SIGNATURES, f"{name} : {after}, attendu {expected}")


# --- La révision ajoutée, ou aucune -------------------------------------------------------------------------------


def shallow(value, top: bool = True):
    """Un objet en surface, comparable : ses références par leur numéro, non suivies (une révision ajoutée garde les
    numéros ; suivre `/Parent` mènerait aux autres pages, tournées) ; un flux par son dictionnaire, hors sa forme, et
    ses octets décodés (`canon` de check_p6.py)."""
    if not top and ref_of(value) is not None:
        return ("ref", *ref_of(value))
    kind = kind_of(value)
    if kind in ("dictionary", "stream"):
        entries = tuple((key, shallow(value[key], False)) for key in sorted(value.keys()) if
                        kind == "dictionary" or key not in STREAM_ENCODING)
        return (kind, entries, stream_data(value) if kind == "stream" else None)
    if kind == "array":
        return (kind, tuple(shallow(item, False) for item in value))
    return (kind, scalar(value))


def changed_keys(old, new) -> set[str]:
    keys = set(old.keys()) | set(new.keys())
    return {key for key in keys if key not in old or key not in new
            or shallow(old[key], False) != shallow(new[key], False)}


def object_refs(pdf: pikepdf.Pdf) -> set[Ref]:
    """Chaque objet que qpdf tient pour présent : sa table entière, objets rattachés à rien compris. Un objet nul
    (pikepdf le rend `None`) vaut un objet absent (ISO 32000-1 §7.3.10) : qpdf lit ainsi un flux de références
    déclaré à la place d'un objet du document."""
    return {obj.objgen for obj in pdf.objects if obj is not None and obj.objgen != (0, 0)}


def check_added_revision(judged: Judged, announced: list[str] | None, report: Report) -> None:
    """L'entrée intacte en tête, une seule révision de plus, qui la suit ; elle ne récrit que les pages (toutes : une
    rotation demandée n'est jamais nulle), n'y change que `/Rotate`, et ce sont les objets que l'outil annonce. Tout
    objet que qpdf voit changé y est déclaré ; le trailer garde `/Root`, `/Info`, `/Encrypt` et `/ID[0]`."""
    label = judged.label
    before_bytes, after_bytes = judged.source.read_bytes(), judged.output.read_bytes()
    if not report.check(after_bytes.startswith(before_bytes), label, Motif.PREFIXE,
                        "l'entrée n'est pas intacte en tête de la sortie"):
        return
    try:
        chain, original = sections(after_bytes), sections(before_bytes)
    except StructureError as error:
        report.check(False, label, Motif.REVISION, f"sections de références illisibles ({error})")
        return
    report.check(after_bytes.count(b"%%EOF") == before_bytes.count(b"%%EOF") + 1 and len(chain) == len(original) + 1
                 and chain[0].prev == last_startxref(before_bytes), label, Motif.REVISION,
                 f"{after_bytes.count(b'%%EOF')} %%EOF et {len(chain)} sections, l'entrée en a "
                 f"{before_bytes.count(b'%%EOF')} et {len(original)} ; /Prev {chain[0].prev}, startxref de l'entrée "
                 f"{last_startxref(before_bytes)}")
    added = chain[0]
    twice = sorted(n for n, count in Counter(n for n, _ in added.objects).items() if count > 1)
    report.check(not twice, label, Motif.REVISION, f"objets {twice} déclarés deux fois dans la révision")
    written = set(added.objects) - added.tables
    with judged.open(judged.source) as before, judged.open(judged.output) as after:
        # Un flux de références ne compte pas pour du contenu : la révision n'en écrit qu'un, et neuf (une table en
        # flux, ou la seconde table d'un ajout à un fichier hybride), jamais à la place d'un objet de l'entrée.
        reused = sorted(added.tables & object_refs(before))
        report.check(len(added.tables) <= 1 and not reused, label, Motif.REVISION,
                     f"flux de références de la révision : {sorted(added.tables)}, dont {reused} pris à l'entrée")
        pages = {page.obj.objgen for page in before.pages}
        others = sorted(written - pages)
        report.check(not others, label, Motif.REVISION_OBJETS, f"objets récrits qui ne sont pas des pages : {others}")
        report.check(pages <= written, label, Motif.REVISION_OBJETS, f"pages non récrites : {sorted(pages - written)}")
        for ref in sorted(written & pages):
            keys = changed_keys(before.get_object(ref), after.get_object(ref))
            report.check(bool(keys), label, Motif.IDENTIQUE, f"page {ref[0]} {ref[1]} récrite à l'identique")
            report.check(keys <= {"/Rotate"}, label, Motif.REVISION_CLES,
                         f"page {ref[0]} {ref[1]} : {sorted(keys - {'/Rotate'})} changées")
        if announced is not None:
            claimed = {tuple(int(v) for v in key.split()) for key in announced}
            report.check(claimed == written, label, Motif.ANNONCE,
                         f"révision {sorted(written)}, annoncée {sorted(claimed)}")
        # Une entrée libre, un /Prev leurre ou une table /XRefStm cacheraient à notre lecture des objets que qpdf
        # applique : tout objet que qpdf voit changé, effacé ou neuf doit être dans la section lue (P6).
        hidden = sorted(ref for ref in object_refs(before) - written
                        if shallow(before.get_object(ref)) != shallow(after.get_object(ref)))
        report.check(not hidden, label, Motif.REVISION_OBJETS, f"objets changés hors de la révision lue : {hidden}")
        unseen = sorted(object_refs(after) - added.tables - object_refs(before) - written)
        report.check(not unseen, label, Motif.REVISION_OBJETS, f"objets neufs hors de la révision lue : {unseen}")
        for key in ("/Root", "/Info", "/Encrypt"):
            report.check(ref_of(before.trailer.get(key)) == ref_of(after.trailer.get(key)), label, Motif.REVISION,
                         f"{key} du trailer changé")
        extra = sorted(set(after.trailer.keys()) - set(before.trailer.keys()) - TRAILER_SECTION_KEYS)
        report.check(not extra, label, Motif.REVISION, f"clés neuves dans le trailer : {extra}")
        report.check(first_id(after) == first_id(before), label, Motif.REVISION,
                     f"/ID[0] {first_id(after)!r}, l'entrée {first_id(before)!r} (la clé de chiffrement et l'identité "
                     f"du document en dépendent)")


def first_id(pdf: pikepdf.Pdf) -> bytes | None:
    """`/ID[0]`, l'identité permanente du document ; aucune si le trailer n'en a pas, un tableau vide ou un premier
    identifiant vide (`limites/chiffre-r6-id-vide.pdf` porte `/ID []`, et PdfBox y écrit `[() <neuf>]` : il n'invente
    pas d'identité)."""
    ids = pdf.trailer.get("/ID")
    return (bytes(ids[0]) or None) if isinstance(ids, pikepdf.Array) and len(ids) > 0 else None


def check_single_revision(judged: Judged, sentinels: list[str], report: Report) -> None:
    """Complet : une seule section et un seul %%EOF ; aucune chaîne des révisions d'avant, ni dans les octets ni dans
    les flux décodés."""
    data = judged.output.read_bytes()
    try:
        count = len(sections(data))
    except StructureError as error:
        report.check(False, judged.label, Motif.ANCIENNE, f"sections de références illisibles ({error})")
        return
    report.check(data.count(b"%%EOF") == 1 and count == 1, judged.label, Motif.ANCIENNE,
                 f"complet, mais {data.count(b'%%EOF')} %%EOF et {count} section(s)")
    if not sentinels:
        return
    in_bytes = texts_found(sentinels, readable(data, judged.password))
    with judged.open(judged.output) as pdf:
        buffer = io.BytesIO()
        # Tout en clair : sans compress_streams=False, pikepdf recompresse les flux malgré qdf ; sans encryption=False,
        # il rechiffre une sortie chiffrée (P6).
        pdf.save(buffer, qdf=True, compress_streams=False, encryption=False,
                 object_stream_mode=pikepdf.ObjectStreamMode.disable, stream_decode_level=pikepdf.StreamDecodeLevel.all)
    decoded = buffer.getvalue()
    for sentinel in sentinels:
        report.check(sentinel not in in_bytes and not any(form in decoded for form in encodings(sentinel)),
                     judged.label, Motif.SENTINELLE, f"sentinelle {sentinel} encore là")


# Lire les octets d'un PDF sans le comprendre, comme un curieux (P6, `check_p6.py`) : chaque flux décompressé, atteint
# ou non, et chaque chaîne décodée.
STREAM = re.compile(rb"(?<!end)stream\r?\n(.*?)endstream", re.S)
LITERAL = re.compile(rb"\(((?:\\.|[^\\()]|\((?:\\.|[^\\()])*\))*)\)", re.S)
HEX = re.compile(rb"<([0-9A-Fa-f\s]+)>")
ESCAPE = re.compile(rb"\\(?:([0-7]{1,3})|(\r\n|[\r\n])|(.))", re.S)
ESCAPED = {b"n": b"\n", b"r": b"\r", b"t": b"\t", b"b": b"\b", b"f": b"\f"}


def encodings(text: str) -> list[bytes]:
    """Les écritures d'une chaîne dans un PDF : littérale, UTF-16BE, et chacune en hexadécimal."""
    plain, wide = text.encode("latin-1"), text.encode("utf-16-be")
    return [plain, wide, plain.hex().encode(), plain.hex().upper().encode(), wide.hex().encode(),
            wide.hex().upper().encode()]


def readable(data: bytes, password: str = "") -> list[bytes]:
    """Les octets ; chaque flux qui s'y décompresse ; et chaque objet que qpdf lit, rattaché ou non, réécrit par qpdf
    (chaînes déchiffrées), ses flux décodés par tous leurs filtres."""
    parts = [data]
    for match in STREAM.finditer(data):
        with contextlib.suppress(zlib.error):
            parts.append(zlib.decompressobj().decompress(match[1]))
    try:
        with pikepdf.open(io.BytesIO(data), password=password) as pdf:
            for obj in pdf.objects:
                if isinstance(obj, pikepdf.Stream):
                    parts.append(obj.stream_dict.unparse())
                    with contextlib.suppress(pikepdf.PdfError):
                        parts.append(obj.read_bytes(pikepdf.StreamDecodeLevel.all))
                else:
                    parts.append(obj.unparse())
    except (pikepdf.PdfError, pikepdf.PasswordError):
        pass
    return parts


def unescaped(literal: bytes) -> bytes:
    def one(match: re.Match) -> bytes:
        octal, newline, other = match.groups()
        if octal:
            return bytes([int(octal, 8) & 0xFF])
        return b"" if newline else ESCAPED.get(other, other)
    return ESCAPE.sub(one, literal)


def strings_in(part: bytes) -> list[str]:
    raws = [unescaped(m[1]) for m in LITERAL.finditer(part)]
    digits = (re.sub(rb"\s", b"", m[1]) for m in HEX.finditer(part))
    raws += [bytes.fromhex(d.decode() + "0" * (len(d) % 2)) for d in digits]
    return [raw[2:].decode("utf-16-be", "replace") if raw.startswith(b"\xfe\xff") else raw.decode("latin-1")
            for raw in raws]


def texts_found(texts: list[str], parts: list[bytes]) -> list[str]:
    decoded = [s for part in parts for s in strings_in(part)]
    return [text for text in texts
            if any(form in part for part in parts for form in encodings(text)) or any(text in s for s in decoded)]


# --- Par un tube --------------------------------------------------------------------------------------------------


def judge_tube(corpus: Corpus, fiche: dict, folder: Path, announced: dict[str, list[str]] | None, seed: int) -> Report:
    """Une famille, par un tube ([folder] : ses deux sorties) : la fiche de l'appareil sans problème ; la sortie par
    le tube jugée comme toute autre, contre l'entrée du corpus ; la même que par un fichier, une fois déchiffrée (le
    graphe entier), au même chiffrement."""
    report = Report()
    case = corpus.cases[corpus.families[fiche["family"]]]
    label = f"tube {fiche['family']}"
    report.check(not fiche["problems"] and fiche["id"] == case.id, label, Motif.FICHE,
                 f"la fiche porte {fiche['problems']}, cas {fiche['id']}")
    by_file, by_pipe = folder / BY_FILE, folder / BY_PIPE
    if not report.check(by_file.exists() and by_pipe.exists(), label, Motif.TUBE, "sorties non exportées"):
        return report
    source = corpus.input_of(case)
    if not report.check(source.exists() and corpus.is_input(case, source.read_bytes()), label, Motif.ENTREE,
                        f"{source} n'est pas l'entrée du corpus : relancer tools/fetch_corpus_reel.py"):
        return report
    report.merge(judge_output(corpus, case, source, by_pipe, claimed(announced, case), label, seed))
    judged = corpus.judged(case, by_file, by_pipe, label)
    with judged.open(by_file) as first, judged.open(by_pipe) as second:
        found = differences(root_pairs(first, second), None)
        same_encryption = first.is_encrypted == second.is_encrypted
    report.check(not found and same_encryption, label, Motif.TUBE,
                 f"par un tube, une autre sortie : {'; '.join(found[:3]) or 'chiffrement'}")
    return report


def check_families(fiches: list[dict], corpus: Corpus, real: bool, report: Report) -> dict[str, str]:
    """Les familles de la part du corpus ([real]) du passage : les tubes les jouent toutes, et aucune autre."""
    _, families = corpus.of_part(real)
    report.check(sorted(f["family"] for f in fiches) == sorted(families), "tubes", Motif.FICHE,
                 "les familles du passage ne sont pas celles de l'oracle")
    return families


def check_tubes(folder: Path, corpus: Corpus, real: bool, announced: dict[str, list[str]] | None, seed: int,
                report: Report) -> None:
    """Chaque famille de l'oracle, dans la part du corpus ([real]) du passage de la matrice, par un tube."""
    fiches = json.loads((folder / TUBES).read_text(encoding="utf-8"))
    families = check_families(fiches, corpus, real, report)
    for fiche in fiches:
        if fiche["family"] in families:
            report.merge(judge_tube(corpus, fiche, folder / fiche["family"], announced, seed))


# --- Le passage ---------------------------------------------------------------------------------------------------


def read_announced(folder: Path | None) -> dict[str, list[str]] | None:
    """Les annonces du passage de la révision, par cas d'ajout ; nulles sans ce passage : aucune ne se vérifie."""
    if folder is None:
        return None
    fiches = json.loads((folder / FICHES).read_text(encoding="utf-8"))
    return {f["id"]: f["announced"] for f in fiches if f["mode"] == "incremental"}


def claimed(announced: dict[str, list[str]] | None, case: Case) -> list[str] | None:
    """Ce que l'outil annonce pour [case] ; rien sans passage de la révision."""
    return announced.get(case.id) if announced is not None else None


def judge_case(corpus: Corpus, fiche: dict, folder: Path, announced: dict[str, list[str]] | None, seed: int) -> Report:
    """Un cas de la matrice : sa fiche face à l'oracle, puis sa sortie face à son entrée ; [announced], les annonces
    du passage de la révision (aucune vérifiée sans lui)."""
    report = Report()
    case = corpus.cases[fiche["id"]]
    check_fiche(fiche, case, folder, corpus, report)
    if case.mode == "refused" or not (folder / OUTPUT).exists():
        return report
    if case.mode == "incremental" and announced is not None:
        report.check(case.id in announced, case.id, Motif.ANNONCE, "aucune annonce dans la fiche de la révision")
    report.merge(judge_output(corpus, case, folder / INPUT, folder / OUTPUT, claimed(announced, case), seed=seed))
    return report


def part_of(fiches: list[dict]) -> bool:
    """La part du corpus d'un passage, que dit l'entrée de ses fiches : réelle (vrai) ou versionnée. Un passage mêlé,
    ou vide, se juge comme versionné : il n'en a pas tous les cas, ce que [check_run] refuse."""
    return bool(fiches) and all(f["input"].startswith(REAL_PREFIX) for f in fiches)


def check_cases(fiches: list[dict], corpus: Corpus, report: Report) -> dict[str, Case]:
    """Les cas de la part du corpus du passage : il les joue tous, et aucun autre."""
    real = part_of(fiches)
    cases, _ = corpus.of_part(real)
    report.check({f["id"] for f in fiches} == set(cases), "passage", Motif.FICHE,
                 f"les cas du passage ne sont pas ceux du corpus {'réel' if real else 'versionné'} de l'oracle")
    return cases


def check_run(matrix: Path, corpus: Corpus, revision: Path | None, tubes: Path | None, seed: int) -> Report:
    """Un passage de la matrice, qui joue tous les cas de sa part du corpus et aucun autre ; ses tubes, de même."""
    report = Report()
    fiches = json.loads((matrix / FICHES).read_text(encoding="utf-8"))
    cases = check_cases(fiches, corpus, report)
    announced = read_announced(revision)
    for fiche in fiches:
        if fiche["id"] in cases:
            report.merge(judge_case(corpus, fiche, matrix / fiche["id"], announced, seed))
    if tubes is not None:
        check_tubes(tubes, corpus, part_of(fiches), announced, seed, report)
    return report


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("matrix", type=Path)
    parser.add_argument("--revision", type=Path)
    parser.add_argument("--tubes", type=Path)
    parser.add_argument("--corpus", type=Path, default=Path("corpus"))
    parser.add_argument("--reel", type=Path, default=Path("corpus-reel"), help="le corpus réel téléchargé")
    parser.add_argument("--graine", type=int, default=int(time.time()))
    args = parser.parse_args()
    corpus = Corpus.load(args.corpus, args.reel)
    report = check_run(args.matrix, corpus, args.revision, args.tubes, args.graine)
    for note in report.notes:
        print(f"  note  {note}")
    for problem in report.problems:
        print(f"ÉCHEC  {problem.label} [{problem.motif}] {problem.message}")
    played = [f["id"] for f in json.loads((args.matrix / FICHES).read_text(encoding="utf-8"))]
    outputs = sum(1 for id_ in played if (args.matrix / id_ / OUTPUT).exists())
    print(f"{len(played)} cas, {outputs} sorties jugées, graine {args.graine} : {len(report.problems)} échec(s)")
    return 1 if report.problems else 0


if __name__ == "__main__":
    sys.exit(main())
