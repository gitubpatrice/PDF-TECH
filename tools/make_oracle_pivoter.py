"""Écrit corpus/pivoter.json, l'oracle de la matrice corpus × Pivoter (D-061, E1) : pour chaque fichier du corpus
(la base, p6/, limites/, puis le corpus réel, `reel/`) et chaque ouverture qui a un sens, la rotation demandée,
l'issue attendue, et ce que PdfRenderer peut ouvrir.

Usage :
    python -I -X utf8 tools/make_oracle_pivoter.py corpus

Il lit des faits, relus par qpdf : corpus/FACTS.json, et corpus/reel-facts.json, qu'écrit
tools/fetch_corpus_reel.py (D-061, E2) ; il relit par PDFium (pypdfium2) ce qu'il dit que PdfRenderer ouvre, sur
chaque fichier versionné ; il n'écrit que corpus/pivoter.json. Régénérer le corpus refait les
signatures avec une clé jetable, donc d'autres octets. Un fichier réel chiffré ne s'essaie qu'en utilisateur : son
propriétaire n'est pas connu. La règle de choix est celle de
tools/make_corpus_p6.py (`expected`, D-049, D-056), écrite une seule fois et reprise ici ; ce script y ajoute ce
qui la précède :
- l'ouverture, comme PdfBox la fait : le mot de passe donné (aucun vaut le mot de passe vide) ouvre en propriétaire
  s'il est le sien, sinon en utilisateur s'il est le sien ; sinon le document demande son mot de passe, ou le dit
  faux ;
- les chiffrements que le moteur ne lit pas (par certificat, ou d'un filtre inconnu) ;
- les fichiers abîmés, dont aucune règle écrite à part ne prédit ce que la réparation de PdfBox en tirera : leur
  issue est écrite à la main, une seule, avec sa raison, jamais tirée du moteur. Une sortie y garde exactement les
  pages que l'utilisateur voit : celles que lit PDFium, le lecteur de PdfRenderer, ou, quand PDFium refuse le
  fichier, celles que la réparation de qpdf retrouve (D-061, E1).

La rotation demandée alterne d'un cas à l'autre entre le quart, le demi et les trois quarts de tour, sauf pour les
cas de QUARTER_ONLY, dont la preuve tient au quart de tour ; le script s'arrête si une rotation manque à l'un des deux
modes d'enregistrement. Il nomme aussi un cas par famille, que la
matrice annule et fait passer par un tube.
"""
from __future__ import annotations

import json
import sys
from dataclasses import dataclass
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
from fetch_corpus_reel import FACTS as REAL_FACTS  # noqa: E402
from fetch_corpus_reel import MANIFEST as REAL_MANIFEST  # noqa: E402
from fetch_corpus_reel import PREFIX as REAL_PREFIX  # noqa: E402
from make_corpus import RIGHTS, pdfium_opens  # noqa: E402
from make_corpus_p6 import Case, Encryption, Facts, Kind, Source, expected  # noqa: E402

ROTATIONS = ("QUARTER", "HALF", "THREE_QUARTERS")

# Les fichiers qui se tournent toujours d'un quart de tour : la matrice n'y voit la rotation que par les dimensions
# des pages, qu'un demi-tour ne change pas. p6/signe-hybride est le seul dont le PdfRenderer d'Android 11 à 15 ne voit
# pas la révision (D-061, E4) : un fichier ajouté au corpus l'avait décalé au demi-tour, et la matrice ne prouvait plus
# rien de cette révision cachée (vu par le banc, le 2026-12-26).
QUARTER_ONLY = frozenset({"p6/signe-hybride.pdf"})

# Un enregistrement complet, rien à accepter : ce que donne un fichier sain, ni signé ni chiffré, ou un fichier abîmé
# que la réparation de PdfBox rend lisible (sa structure se réécrit).
REWRITTEN = {"mode": "full", "consequences": [], "notices": [], "encryption": "none"}
UNREADABLE = {"mode": "refused", "reasons": [{"reason": "unreadable"}]}
PASSWORD_REQUIRED = {"mode": "refused", "reasons": [{"reason": "password_required"}]}


@dataclass(frozen=True)
class Damaged:
    """Ce qu'un fichier abîmé doit donner, et pourquoi ; `pages` : les pages qu'une sortie doit garder ;
    `pdfium_opens` : PDFium, le lecteur de PdfRenderer, l'ouvre (pypdfium2, le 2026-12-14)."""

    expected: dict
    pages: int | None
    pdfium_opens: bool
    why: str


# Les fichiers abîmés (FACTS.json, « damaged »), une issue chacun (D-061, E1, point 2). Pages lues le 2026-12-14 par
# pypdfium2 (PDFium) et pikepdf (qpdf).
DAMAGED = {
    "vide.pdf": Damaged(UNREADABLE, None, False, "0 octet : rien à lire, ni pour PDFium ni pour qpdf."),
    "pas-un-pdf.pdf": Damaged(UNREADABLE, None, False, "un PNG : ni PDFium ni qpdf n'y trouvent de PDF."),
    "tronque-40-octets.pdf": Damaged(
        REWRITTEN, 3, False,
        "texte-latin sans ses 40 derniers octets (le trailer) : PDFium le refuse, qpdf en répare les 3 pages. La "
        "réparation de PdfBox les retrouve aussi, et la sortie les garde toutes (D-060, décision 1) : un refus serait "
        "une réparation perdue."),
    "tronque-moitie.pdf": Damaged(
        REWRITTEN, 3, False,
        "texte-latin coupé à moitié : PDFium le refuse, qpdf en retrouve les 3 pages. La réparation de PdfBox aussi, "
        "et la sortie les garde toutes : un refus serait une réparation perdue."),
    "corrompu-milieu.pdf": Damaged(
        REWRITTEN, 3, True,
        "2 Kio de zéros au milieu d'un contenu : PDFium l'ouvre, 3 pages (l'une blanche), la structure est saine. La "
        "sortie les garde toutes."),
    "limites/champ-kids-pas-un-tableau.pdf": Damaged(
        UNREADABLE, None, True,
        "un champ aux /Kids entiers : un arbre des champs qui n'en est pas un peut cacher une signature, que la garde "
        "doit voir pour choisir l'enregistrement. Illisible, même pour Pivoter, qui ne touche à aucun champ."),
    "limites/champ-son-propre-parent.pdf": Damaged(
        UNREADABLE, None, True,
        "un champ qui est son propre parent : le formulaire ne se lit pas, comme le précédent. Illisible, jamais un "
        "débordement de pile qui arrêterait `:pdf`."),
    "limites/tableaux-imbriques.pdf": Damaged(
        UNREADABLE, None, True,
        "60 000 tableaux imbriqués que le catalogue désigne : PdfBox, qui les lit en se rappelant lui-même, n'en a pas "
        "la pile. Illisible, jamais un débordement de pile qui arrêterait `:pdf`."),
}

@dataclass(frozen=True)
class DamagedEncrypted:
    """Un chiffré abîmé, jamais lu comme en clair, et dont le mot de passe, le bon, n'est jamais dit faux
    (DocumentOpenerTest) : illisible avec lui ; `without_password` : l'issue sans mot de passe. PDFium le refuse sans
    mot de passe ; avec, s'il ne l'ouvre pas (`pdfium_opens_with_password`, pypdfium2, le 2026-12-20)."""

    without_password: dict
    why: str
    pdfium_opens_with_password: bool = False


DAMAGED_ENCRYPTED = {
    "limites/chiffre-xref-flux-tronque.pdf": DamagedEncrypted(
        UNREADABLE,
        "R6 à table des références en flux, sans ses 40 derniers octets : la réparation perd le chiffrement, que qpdf "
        "perd aussi. Illisible avec son mot de passe ; sans lui aussi, plutôt que la demande d'un mot de passe qui ne "
        "le rendrait pas lisible."),
    "limites/chiffre-xref-flux-abime.pdf": DamagedEncrypted(
        UNREADABLE,
        "R6 à table des références en flux, chaîne saine, dont la table ne se décode plus : la reconstruction de PdfBox "
        "perd le chiffrement (D-061, E4). Illisible avec son mot de passe comme sans lui. PDFium, lui, le lit avec son "
        "mot de passe (sa reconstruction garde le chiffrement) : à partir de l'API 35, la visionneuse le montre.",
        pdfium_opens_with_password=True),
    "limites/chiffre-r5-sans-perms.pdf": DamagedEncrypted(
        PASSWORD_REQUIRED,
        "R5 privé de /Perms : PdfBox vérifie le mot de passe, puis lève sur le /Perms absent (`validatePerms`). Sans "
        "mot de passe, le vide n'est pas le sien : il le demande ; avec le sien, illisible, jamais dit faux (D-062, "
        "précisions de B.5.3, point 8). qpdf le refuse aussi."),
    "limites/chiffre-r6-sans-perms.pdf": DamagedEncrypted(
        UNREADABLE,
        "R6 « propriétaire seul » privé de /Perms : le mot de passe vide est le sien, puis PdfBox lève sur le /Perms "
        "absent. Illisible, jamais un mot de passe dit faux (D-062, précisions de B.5.3, point 8). qpdf le refuse "
        "aussi."),
}

# Des chiffrés au mot de passe utilisateur vide que PDFium refuse pourtant : /Perms ne s'y accorde plus au reste du
# dictionnaire, ce que PdfBox ne vérifie pas (D-062, précisions de B.5.3, point 1). PdfRenderer ne les ouvre pas.
PDFIUM_REFUSES = {"limites/chiffre-r6-p-reecrit.pdf", "limites/chiffre-r6-perms-sans-adb.pdf"}

# Un cas par famille : la matrice les annule à chaque phase, et les fait passer par un tube. Celle du corpus réel est
# le fichier qu'un utilisateur fera le plus tourner, de taille moyenne : un Word à table hybride.
FAMILIES = {
    "petit": "texte-latin.pdf",
    "gros": "long-250p.pdf",
    "chiffre": ("chiffre-aes-256.pdf", "owner"),
    "signe": "p6/approbation.pdf",
    "incremental": "p6/ajouts-seulement.pdf",
    "complet": "tailles-variees.pdf",
    "reel": REAL_PREFIX + "word-365-hybride.pdf",
}


@dataclass(frozen=True)
class Opening:
    """Un mot de passe donné (ou aucun), et qui il ouvre : `owner`, `user`, ou un refus (`refusal`)."""

    password: str | None
    opened_as: str | None
    refusal: dict | None = None


def openings(encryption: dict) -> list[Opening]:
    """Chaque ouverture qui a un sens pour un chiffré standard : aucun mot de passe, celui de l'utilisateur, celui du
    propriétaire ; deux qui ouvrent de même par le même mot de passe n'en font qu'une."""
    user, owner = encryption["user"], encryption["owner"]  # le propriétaire d'un fichier réel n'est pas connu (None)
    tried = [None] + [p for p in dict.fromkeys((user, owner)) if p not in ("", None)]
    return [opening(password, user, owner) for password in tried]


def opening(password: str | None, user: str, owner: str) -> Opening:
    """Comme PdfBox : le propriétaire d'abord, puis l'utilisateur ; aucun mot de passe vaut le mot de passe vide."""
    given = password or ""
    if given == owner:
        return Opening(password, "owner")
    if given == user:
        return Opening(password, "user")
    refusal = PASSWORD_REQUIRED if password is None else {"mode": "refused", "reasons": [{"reason": "wrong_password"}]}
    return Opening(password, None, refusal)


def facts_of(entry: dict) -> Facts:
    """Les faits que la règle lit, tirés de ceux que qpdf a relus. Pivoter ne remplit aucun champ : ni les champs ni
    leurs verrous n'y comptent."""
    encryption = entry["encryption"]
    return Facts(
        signatures=entry["signatures"],
        certification=entry["certification"],
        signature_lock=entry["signature_lock"],
        usage_rights=entry["usage_rights"],
        append_only=entry["append_only"],
        broken_structure=not entry["structure_sound"],
        encryption=None if encryption is None else Encryption(
            user=encryption["user"],
            owner=encryption["owner"],
            revision=encryption["revision"],
            forbidden=frozenset(RIGHTS) - set(encryption["user_rights"]),
        ),
    )


def cases_of(name: str, entry: dict) -> list[dict]:
    """Les cas d'un fichier : une ouverture chacun, sans la rotation, que [oracle] donne."""
    if name in DAMAGED:
        damaged = DAMAGED[name]
        return [case(name, None, None, damaged.expected, damaged.pages, damaged.why, damaged.pdfium_opens)]
    if name in DAMAGED_ENCRYPTED:
        damaged, user = DAMAGED_ENCRYPTED[name], entry["user"]
        tried = [(None, damaged.without_password)] + ([(user, UNREADABLE)] if user else [])
        return [case(name, password, None, outcome, None, damaged.why, False) for password, outcome in tried]
    if entry.get("damaged"):
        raise SystemExit(f"{name} : abîmé, sans issue écrite à la main dans DAMAGED")
    encryption = entry["encryption"]
    if encryption is not None and encryption["filter"] != "Standard":
        reason = "certificate_encryption" if encryption["filter"] == "Adobe.PubSec" else "unknown_encryption"
        return [case(name, None, None, {"mode": "refused", "reasons": [{"reason": reason}]}, None, None, False)]
    source = Source(name, facts_of(entry), producer="", purpose="")
    tried = [Opening(None, None)] if encryption is None else openings(encryption)
    # PdfRenderer ne reçoit aucun mot de passe avant l'API 35 : il n'ouvre un chiffré qu'au mot de passe utilisateur
    # vide, l'entrée comme la sortie, qui garde le chiffrement de l'entrée ou le refait avec les mêmes mots de passe ;
    # et pas même alors s'il refuse son /Perms. Relu par PDFium ([pdfium_checked]).
    readable = (encryption is None or encryption["user"] == "") and name not in PDFIUM_REFUSES
    return [case(name, o.password, o.opened_as,
                 o.refusal or expected(Case(source, (Kind.ROTATE,), opening=o.opened_as)),
                 None if o.refusal else entry["pages"], None, readable)
            for o in tried]


def case(name: str, password: str | None, opened_as: str | None, outcome: dict, pages: int | None, why: str | None,
         pdfium_opens_input: bool) -> dict:
    """Un cas ; `pdfium` : ce que PdfRenderer ouvre sans mot de passe, l'entrée et la sortie attendue. Le test
    n'essaie que celles-là : sous l'API 26, un document que PdfRenderer refuse l'empêche d'en ouvrir aucun autre dans
    le processus (vu le 2026-12-14). S'il y a un mot de passe, `pdfium.password` : PdfRenderer ouvre l'entrée avec lui,
    ce qu'il fait à partir de l'API 35 (D-062, B.5.4.3)."""
    stem = name.removesuffix(".pdf").replace("/", "--")
    label = "sans-mot-de-passe" if password is None else ("proprietaire" if opened_as == "owner" else "utilisateur")
    output = outcome["mode"] != "refused" and (outcome["encryption"] == "none" or pdfium_opens_input)
    pdfium = {"input": pdfium_opens_input, "output": output}
    if password is not None:
        pdfium["password"] = pdfium_opens_with_password(name)
    return {"id": f"{stem}--{label}", "input": name, "password": password, "opening": opened_as,
            "expected": outcome, "pages": pages, "why": why, "pdfium": pdfium}


def pdfium_opens_with_password(name: str) -> bool:
    """PDFium ouvre le chiffré [name] avec son mot de passe : un chiffré sain, sauf s'il refuse son /Perms ; un chiffré
    abîmé, selon sa fiche."""
    damaged = DAMAGED_ENCRYPTED.get(name)
    return damaged.pdfium_opens_with_password if damaged else name not in PDFIUM_REFUSES


def oracle(facts: dict[str, dict], real: dict[str, dict]) -> dict:
    """Les cas du corpus versionné, puis ceux du corpus réel : ajouter un fichier réel ne change aucune rotation du
    premier."""
    cases = [c for group in (facts, real) for name in sorted(group) for c in cases_of(name, group[name])]
    for index, c in enumerate(cases):
        c["rotation"] = "QUARTER" if c["input"] in QUARTER_ONLY else ROTATIONS[index % len(ROTATIONS)]
    if missing := QUARTER_ONLY - {c["input"] for c in cases}:
        raise SystemExit(f"absent du corpus, alors que sa rotation est fixée : {sorted(missing)}")
    ids = [c["id"] for c in cases]
    if len(set(ids)) != len(ids):
        raise SystemExit("deux cas du même nom")
    for mode in ("full", "incremental"):
        seen = {c["rotation"] for c in cases if c["expected"]["mode"] == mode}
        if seen != set(ROTATIONS):
            raise SystemExit(f"le mode {mode} ne voit pas chaque rotation : {sorted(seen)}")
    return {"about": ("Oracle de la matrice corpus × Pivoter (D-061, E1), écrit par tools/make_oracle_pivoter.py "
                      "depuis FACTS.json et reel-facts.json (le corpus réel, entrées « reel/… », D-061, E2) : une "
                      "issue par cas ; celle d'un fichier abîmé, écrite à la main, avec sa raison."),
            "families": {family: family_case(cases, choice) for family, choice in FAMILIES.items()},
            "cases": cases}


def pdfium_checked(cases: list[dict], root: Path) -> None:
    """Ce que l'oracle dit que PdfRenderer ouvre, sans mot de passe et avec celui du cas, relu par PDFium (pypdfium2)
    sur chaque fichier versionné : ni la règle de [cases_of] et de [case], ni les issues écrites à la main ne lui
    prêtent ce qu'il ne fait pas. Le corpus réel n'est pas dans le dépôt ; ses fichiers, en clair ou à l'utilisateur
    inconnu, suivent la règle."""
    wrong = sorted({c["id"] for c in cases if not c["input"].startswith(REAL_PREFIX) and any(
        c["pdfium"][key] != pdfium_opens((root / c["input"]).read_bytes(), password)
        for key, password in (("input", None), ("password", c["password"])) if key in c["pdfium"])})
    if wrong:
        raise SystemExit(f"PDFium ne fait pas ce que dit l'oracle : {wrong}")


def family_case(cases: list[dict], choice: str | tuple[str, str]) -> str:
    name, opened_as = (choice, None) if isinstance(choice, str) else choice
    found = [c["id"] for c in cases if c["input"] == name and c["opening"] == opened_as]
    if len(found) != 1:
        raise SystemExit(f"famille introuvable, ou ambiguë : {choice}")
    return found[0]


def main() -> int:
    root = Path(sys.argv[1])
    facts = json.loads((root / "FACTS.json").read_text(encoding="utf-8"))["files"]
    real = json.loads((root / REAL_FACTS).read_text(encoding="utf-8"))["files"]
    listed = {REAL_PREFIX + entry["name"] for entry in json.loads((root / REAL_MANIFEST).read_text("utf-8"))["files"]}
    if set(real) != listed:
        raise SystemExit(f"{REAL_FACTS} ne suit pas {REAL_MANIFEST} : relancer tools/fetch_corpus_reel.py")
    result = oracle(facts, real)
    pdfium_checked(result["cases"], root)
    # LF partout, comme le veut .gitattributes (sous Windows, write_text écrirait CRLF).
    (root / "pivoter.json").write_text(json.dumps(result, ensure_ascii=False, indent=1) + "\n", encoding="utf-8",
                                       newline="\n")
    print(f"pivoter.json : {len(result['cases'])} cas sur {len(facts)} fichiers versionnés et {len(real)} réels")
    return 0


if __name__ == "__main__":
    sys.exit(main())
