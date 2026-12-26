"""Écrit corpus/analyse.json, l'oracle de l'analyse d'une session sur le corpus entier (D-062, B.4, point 12) : pour
chaque fichier du corpus versionné et du corpus réel, ce qui décide l'issue de son analyse. Le test
(`SessionAnalysisCorpusTest`) en tire l'issue attendue sous les plafonds en vigueur sur l'appareil, jamais figés ici.

Usage :
    python -I -X utf8 tools/make_oracle_analyse.py corpus corpus-reel

Il lit corpus/pivoter.json (tools/make_oracle_pivoter.py) : de l'ouverture sans mot de passe, la seule que fasse une
session, il reprend ce que PdfRenderer ouvre et si PdfBox ouvre, sans en réécrire la règle. Une session s'ouvre si
PdfRenderer ouvre le fichier, ou si la copie réécrite le montre (D-062, B.5.3) : un chiffré que PdfBox ouvre, par le
mot de passe utilisateur vide, que qpdf reconnaît aussi (la sonde ne compte le vide que comme mot de passe
utilisateur). Les plafonds de la copie ne s'y modélisent pas : les fichiers qu'elle montre en sont loin. Il lit
ensuite les fichiers eux-mêmes, le corpus réel dans son dossier, vérifié par ses empreintes (corpus/reel.json), et
pour ceux qu'une session montre :
- leur taille, et le chiffrement que nomme leur trailer ;
- les bornes du compte d'objets de la passe d'avant PdfBox (`ObjectCount` : le plus grand du `/Size` de la dernière
  section, des entrées en usage de toute la chaîne, et des `/N` des flux d'objets qu'elle désigne). La basse est ce
  `/Size`, que le compte ne descend jamais sous, ou zéro sur une chaîne cassée, dont la passe ne lit peut-être pas le
  `/Size`. La haute y ajoute les entrées de la chaîne, lues par tools/pdf_sections.py jusqu'à une éventuelle
  cassure, celles d'une table `/XRefStm` comprises, et les `/N` de tous les flux d'objets du fichier : le compte ne la
  dépasse jamais. Un plafond entre les deux ne se juge pas, et le test le dit ;
- pour ceux que PdfBox ouvre, l'arbre des pages, régulier ou non, et ses places, par la règle de D-062 (B.4, point 8)
  réécrite ici sur les objets bruts de qpdf, sans `pdf.pages`, qui répare l'arbre : la racine et chaque nœud portent un
  tableau `/Kids` et un `/Count` entier égal à leurs places ; chaque enfant est un dictionnaire ; une page n'a pas de
  `/Kids` ; rien n'est atteint deux fois ;
- pour un arbre régulier, les pages, de 0, dont une annotation montrée a une apparence : `markup`, hors des champs de
  formulaire, et `fields`, eux seuls (`SessionCorpusTest`, partie E). La règle est celle de PDFium (D-062, D.4, points 3 et
  4), réécrite ici : ni cachée, ni hors de l'écran, ni une fenêtre de note ; `/AP /N` est un flux, ou porte l'état que nomme
  `/AS`, sinon `/V`, sinon `Off`.
"""
from __future__ import annotations

import json
import sys
from decimal import Decimal
from pathlib import Path

import pikepdf

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
from fetch_corpus_reel import PREFIX as REAL_PREFIX  # noqa: E402
from fetch_corpus_reel import digest, manifest  # noqa: E402
from pdf_sections import StructureError, last_startxref, read_section  # noqa: E402

# Les refus de l'ouverture elle-même, dans pivoter.json : PdfBox n'a pas ouvert le document. Tout autre refus (un droit,
# une signature) vient de la garde, après l'ouverture.
NOT_OPENED = {"unreadable", "password_required", "certificate_encryption", "unknown_encryption"}

# Le `kPageMaxNum` de PDFium : un arbre qui l'atteint n'est pas régulier (PageTree.kt).
PDFIUM_PAGE_LIMIT = 0xFFFFF

# Les drapeaux d'une annotation que l'écran ne montre pas (ISO 32000-1, table 165).
HIDDEN, NO_VIEW = 1 << 1, 1 << 5


def openings(pivoter: dict) -> dict[str, dict]:
    """L'ouverture sans mot de passe de chaque fichier, telle que l'oracle de Pivoter l'écrit."""
    found = {c["input"]: c for c in pivoter["cases"] if c["password"] is None}
    inputs = {c["input"] for c in pivoter["cases"]}
    if set(found) != inputs:
        raise SystemExit(f"sans ouverture sans mot de passe : {sorted(inputs - set(found))}")
    return found


def pdfbox_opens(case: dict) -> bool:
    expected = case["expected"]
    return expected["mode"] != "refused" or not {r["reason"] for r in expected["reasons"]} & NOT_OPENED


def object_bounds(pdf: pikepdf.Pdf, data: bytes) -> list[int]:
    """Les bornes basse et haute du compte d'objets de la passe d'avant PdfBox (voir plus haut). Une chaîne cassée n'a
    pas de compte sûr : la passe n'y compte que le `/Size` de la dernière section, s'il se lit, et les entrées lues
    avant la cassure ; la borne basse tombe alors à zéro."""
    size = int(pdf.trailer.Size)
    entries, followed = chain_entries(data)
    streams = sum(int(obj.N) for obj in pdf.objects
                  if isinstance(obj, pikepdf.Stream) and obj.get("/Type") == pikepdf.Name.ObjStm)
    return [size if followed else 0, max(size, entries, streams)]


def chain_entries(data: bytes) -> tuple[int, bool]:
    """Les entrées en usage de la chaîne, de la dernière section à la première, jusqu'à une section illisible ou une
    boucle ; et si la chaîne a été suivie jusqu'au bout."""
    entries, offset, seen = 0, None, set()
    try:
        offset = last_startxref(data)
        while offset is not None and offset not in seen:
            seen.add(offset)
            section = read_section(data, offset)
            entries += len(section.objects)
            offset = section.prev
    except StructureError:
        return entries, False
    return entries, offset is None


def page_tree(pdf: pikepdf.Pdf) -> tuple[bool, int]:
    """L'arbre est-il régulier, et combien de places a-t-il : la règle de D-062 (B.4, point 8), sans récursion. Une page
    atteinte deux fois occupe deux places, comme dans PageTree.kt."""
    root = pdf.Root.get("/Pages")
    if not isinstance(root, pikepdf.Dictionary):
        return False, 0
    if not isinstance(root.get("/Kids"), pikepdf.Array):
        return False, int(is_lone_page(root))
    regular, slots = True, 0
    visited: set[object] = set()
    placed: set[object] = set()
    # Les pas à faire, le prochain au sommet : un enfant à lire, ou un nœud à quitter, avec ses places d'avant lui, pour
    # en juger le /Count après ses enfants.
    pending: list[tuple[str, object, int]] = [("child", root, 0)]
    while pending:
        step, item, before = pending.pop()
        if step == "leave":
            count = item.get("/Count")
            regular = regular and type(count) is int and count == slots - before < PDFIUM_PAGE_LIMIT
        elif not isinstance(item, pikepdf.Dictionary):
            regular = False
        elif not isinstance(item.get("/Kids"), pikepdf.Array):
            slots += 1
            first = identity(item) not in placed
            placed.add(identity(item))
            regular = regular and first and "/Kids" not in item
        elif identity(item) in visited:
            regular = False
        else:
            visited.add(identity(item))
            pending.append(("leave", item, slots))
            pending.extend(("child", kid, 0) for kid in reversed(list(item.Kids)))
    return regular, slots


def identity(dictionary: pikepdf.Dictionary) -> object:
    """Un objet indirect par son numéro ; un dictionnaire direct n'est atteint qu'une fois, là où il est écrit."""
    return dictionary.objgen if dictionary.is_indirect else object()


def annotated_pages(pdf: pikepdf.Pdf) -> dict[str, list[int]]:
    """Les pages où une annotation a quelque chose à dessiner, les champs à part (voir plus haut)."""
    pages: dict[str, set[int]] = {"markup": set(), "fields": set()}
    for index, page in enumerate(pdf.pages):
        annotations = page.obj.get("/Annots")
        for annotation in annotations if isinstance(annotations, pikepdf.Array) else []:
            if isinstance(annotation, pikepdf.Dictionary) and draws(annotation):
                pages["fields" if annotation.get("/Subtype") == "/Widget" else "markup"].add(index)
    return {kind: sorted(found) for kind, found in pages.items() if found}


def draws(annotation: pikepdf.Dictionary) -> bool:
    appearance = annotation.get("/AP")
    normal = appearance.get("/N") if isinstance(appearance, pikepdf.Dictionary) else None
    if int(annotation.get("/F", 0)) & (HIDDEN | NO_VIEW) or annotation.get("/Subtype") == "/Popup":
        return False
    if isinstance(normal, pikepdf.Dictionary):
        parent = annotation.get("/Parent")
        value = annotation.get("/V", parent.get("/V") if isinstance(parent, pikepdf.Dictionary) else None)
        named = value if isinstance(value, pikepdf.Name) and str(value) in normal else pikepdf.Name.Off
        normal = normal.get(str(annotation.get("/AS", named)))
    return isinstance(normal, pikepdf.Stream)


def is_lone_page(root: pikepdf.Dictionary) -> bool:
    """La racine sans tableau /Kids est la seule page : sans /Kids, ou quand son /Count, lu comme PdfBox le lit
    (`getInt`, un réel tronqué), en compte (PageTree.kt)."""
    count = root.get("/Count")
    number = int(count) if isinstance(count, (int, Decimal)) and not isinstance(count, bool) else -1
    return "/Kids" not in root or 1 <= number < PDFIUM_PAGE_LIMIT


def shown_by_the_copy(path: Path, case: dict) -> bool:
    """[path], que PdfRenderer n'ouvre pas, se montre par la copie réécrite : un chiffré que PdfBox ouvre sans mot de
    passe, le mot de passe utilisateur vide (voir plus haut)."""
    if not pdfbox_opens(case):
        return False
    try:
        with pikepdf.open(path) as pdf:
            return "/Encrypt" in pdf.trailer and pdf.user_password_matched
    except pikepdf.PasswordError:
        return False


def facts_of(path: Path, case: dict) -> dict:
    """Ce qui décide l'issue de l'analyse de [path] ; seulement « session » si aucune session ne le montre."""
    if not case["pdfium"]["input"] and not shown_by_the_copy(path, case):
        return {"session": False}
    data = path.read_bytes()
    with pikepdf.open(path) as pdf:
        facts = {"session": True, "bytes": len(data), "encrypted": "/Encrypt" in pdf.trailer,
                 "objects": object_bounds(pdf, data), "pdfbox": pdfbox_opens(case)}
        if facts["pdfbox"]:
            facts["regular"], facts["pages"] = page_tree(pdf)
            if facts["regular"]:
                facts |= annotated_pages(pdf)
    return facts


def real_files(corpus: Path, folder: Path) -> dict[str, Path]:
    """Les fichiers réels, chacun vérifié par son empreinte."""
    files = {}
    for item in manifest(corpus):
        path = folder / item.name
        if not path.is_file() or digest(path) != item.sha256:
            raise SystemExit(f"{path} : absent ou d'une autre empreinte, relancer tools/fetch_corpus_reel.py")
        files[REAL_PREFIX + item.name] = path
    return files


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    corpus, folder = Path(sys.argv[1]), Path(sys.argv[2])
    cases = openings(json.loads((corpus / "pivoter.json").read_text(encoding="utf-8")))
    real = real_files(corpus, folder)
    paths = {name: real.get(name, corpus / name) for name in cases}
    files, problems = {}, []
    for name in sorted(paths):
        try:
            files[name] = facts_of(paths[name], cases[name])
        except (pikepdf.PdfError, OSError) as error:
            problems.append(f"{name} : {type(error).__name__}: {error}")
    if problems:
        print("Fichiers que l'oracle ne lit pas :\n  " + "\n  ".join(problems))
        return 1
    result = {"about": ("Oracle de l'analyse d'une session sur le corpus entier (D-062, B.4, point 12), écrit par "
                        "tools/make_oracle_analyse.py depuis pivoter.json et les fichiers : par fichier, si une session "
                        "s'ouvre, et ce qui décide l'issue de son analyse sous les plafonds de l'appareil."),
              "files": files}
    # LF partout, comme le veut .gitattributes (sous Windows, write_text écrirait CRLF).
    (corpus / "analyse.json").write_text(json.dumps(result, ensure_ascii=False, indent=1) + "\n", encoding="utf-8",
                                         newline="\n")
    opened = [f for f in files.values() if f["session"]]
    print(f"analyse.json : {len(files)} fichiers, {len(opened)} sessions, "
          f"{sum(1 for f in opened if f['pdfbox'])} lus par PdfBox, "
          f"{sum(1 for f in opened if f.get('regular'))} arbres réguliers")
    return 0


if __name__ == "__main__":
    sys.exit(main())
