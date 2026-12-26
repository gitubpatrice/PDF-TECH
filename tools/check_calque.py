"""Le juge du calque des annotations (D-062, D.4, point 12, « Le juge du calque »), sur PC, par PDFium.

Un passage est un dossier rapatrié de l'appareil (`out/partie-e/calque/…`, `calque-reel/…`, `calque-ecrit/…`) :
`fiches.json`, une fiche par page, et les calques que le moteur a construits. Pour chaque page, PDFium la dessine nue, puis
dessine son calque dans la même image, comme la session ; ce doit être l'image qu'il fait seul de la page et de ses
annotations. Le même moteur des deux côtés : un écart ne vient que du calque.

- **La vérité** : la page avec `FPDF_ANNOT`, qui ne dessine pas les champs, puis `FPDF_FFLDraw`, qui les dessine. Sans les
  annotations qui n'ont pas d'apparence (`/AP`) : PDFium en invente une à certaines sortes, le moteur n'en dessine aucune
  (D-028). Elles sont ôtées en mémoire, avant de rien dessiner.
- **L'image** porte un canal alpha, comme celle d'Android (`ARGB_8888`, la seule que PdfRenderer accepte) : sans lui, PDFium
  pose un surlignage en « produit » comme un aplat, par-dessus le texte, et lisse autrement les lettres.
- **La barre** : à 100 ppp, aucun pixel à plus de 32 niveaux sur un canal, celle de P6.
- **Les écarts admis** sont nommés page à page ([ADMITTED]), avec leur raison et le nombre de pixels qu'ils peuvent toucher ; un
  écart admis qui ne se voit plus est un échec aussi.
- **Pas à vide** : une page « sans rien à dessiner » se juge comme une autre, sur la page nue ; et un passage doit porter assez
  de pages que leurs annotations changent (`--dessinees`).

D'un fichier chiffré du corpus, la page se lit dans son jumeau en clair (corpus/jumeaux/).

Usage :
  python -I -X utf8 tools/check_calque.py <passage>... [--corpus corpus] [--reel corpus-reel] [--dessinees N]
Code de sortie : 0 si tout passe.
"""
from __future__ import annotations

import argparse
import itertools
import json
import logging
import sys
from collections.abc import Iterable, Iterator
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import pypdfium2 as pdfium
import pypdfium2.raw as raw

# PDFium sans XFA prévient à chaque formulaire XFA ; PdfRenderer n'a pas XFA non plus : c'est ce rendu-là.
logging.getLogger("pypdfium2").setLevel(logging.ERROR)

RENDER_PPI = 100
PIXEL_LEVELS = 32
REAL = "reel/"
TWINS = "jumeaux"

HIDDEN_BY_ITS_AUTHOR = "PDFium dessine une apparence dont l'annotation ou la forme est masquée (`/OC`) ; le calque la tait"
UNCHECKED_BOX = "une case sans état « Off » : PDFium la cerne de gris, une aide à la saisie que le document ne porte pas"
ROUNDED_GLYPH = "trois lettres d'un tampon posées au pixel voisin, au dernier chiffre de leur matrice"

# Les écarts admis : la page, sa raison, et le plus de pixels qu'elle peut y toucher.
ADMITTED: dict[str, tuple[str, int]] = {
    "hiddenOptionalContentStaysHidden-0, page 1": (HIDDEN_BY_ITS_AUTHOR, 9_730),
    "hiddenOptionalContentStaysHidden-2, page 1": (HIDDEN_BY_ITS_AUTHOR, 9_730),
    "reel/formulaire-irs-1040-2020.pdf, page 1": (UNCHECKED_BOX, 1_091),
    "reel/formulaire-irs-1040-2020.pdf, page 2": (UNCHECKED_BOX, 347),
    "reel/signe-bgbl-2024-1.pdf, page 5": (ROUNDED_GLYPH, 57),
}


@dataclass(frozen=True)
class Fiche:
    """Une page jugée : son document, son rang, et le calque construit ; nul si le moteur n'a rien à y dessiner."""

    name: str
    source: Path
    page: int
    overlay: Path | None
    result: str

    @property
    def label(self) -> str:
        return f"{self.name}, page {self.page + 1}"

    @property
    def admitted(self) -> int:
        """Le nombre de pixels qu'un écart admis peut y toucher."""
        return ADMITTED[self.label][1] if self.label in ADMITTED else 0


@dataclass(frozen=True)
class Verdict:
    """Ce qu'on a vu d'une page : les pixels où le calque s'écarte de la vérité, et ceux que ses annotations changent."""

    different: int
    drawn: int
    problem: str | None = None


def read_fiches(folder: Path, corpus: Path, real: Path) -> list[Fiche]:
    fiches = []
    for json_fiche in json.loads((folder / "fiches.json").read_text(encoding="utf-8")):
        name = json_fiche["source"]
        if "written" in json_fiche:
            source = folder / json_fiche["written"]
        elif name.startswith(REAL):
            source = real / name.removeprefix(REAL)
        else:
            twin = corpus / TWINS / name
            source = twin if twin.is_file() else corpus / name
        overlay = json_fiche["overlay"]
        fiches.append(Fiche(name, source, json_fiche["page"], folder / overlay if overlay else None, json_fiche["result"]))
    return fiches


class Canvas:
    """Une image blanche où PDFium dessine plusieurs fois, au cadre de la première page dessinée."""

    def __init__(self, width: float, height: float):
        self.size = (round(width * RENDER_PPI / 72), round(height * RENDER_PPI / 72))
        self.bitmap = pdfium.PdfBitmap.new_native(*self.size, raw.FPDFBitmap_BGRA)
        self.bitmap.fill_rect((255, 255, 255, 255), 0, 0, *self.size)

    def draw(self, page: pdfium.PdfPage, flags: int = 0) -> None:
        raw.FPDF_RenderPageBitmap(self.bitmap, page, 0, 0, *self.size, 0, flags)

    def draw_fields(self, forms: pdfium.PdfFormEnv, page: pdfium.PdfPage) -> None:
        raw.FPDF_FFLDraw(forms, self.bitmap, page, 0, 0, *self.size, 0, 0)

    def pixels(self) -> np.ndarray:
        return self.bitmap.to_numpy()[:, :, :3].astype(np.int16)


class Judged:
    """Un document du passage, ouvert une fois pour toutes ses pages, son environnement de formulaire prêt."""

    def __init__(self, source: Path):
        self.document = pdfium.PdfDocument(source)
        self.document.init_forms()

    def close(self) -> None:
        self.document.close()

    def keep_appearing(self, index: int) -> int:
        """Ôte de la page [index] les annotations sans `/AP` ; rend ce qu'il en reste."""
        page = raw.FPDF_LoadPage(self.document, index)
        try:
            for rank in reversed(range(raw.FPDFPage_GetAnnotCount(page))):
                annotation = raw.FPDFPage_GetAnnot(page, rank)
                appears = bool(annotation) and bool(raw.FPDFAnnot_HasKey(annotation, b"AP"))
                if annotation:
                    raw.FPDFPage_CloseAnnot(annotation)
                if not appears:
                    raw.FPDFPage_RemoveAnnot(page, rank)
            return raw.FPDFPage_GetAnnotCount(page)
        finally:
            raw.FPDF_ClosePage(page)

    def truth(self, index: int) -> np.ndarray:
        """La page et ses annotations, telles que PDFium les dessine seul."""
        page = self.document[index]
        canvas = Canvas(*page.get_size())
        canvas.draw(page, raw.FPDF_ANNOT)
        if self.document.formenv:
            canvas.draw_fields(self.document.formenv, page)
        return canvas.pixels()

    def composed(self, index: int, overlay: Path | None) -> tuple[np.ndarray, np.ndarray, str | None]:
        """La page nue, puis la même sous [overlay] ; et ce qui empêche de le poser."""
        page = self.document[index]
        canvas = Canvas(*page.get_size())
        canvas.draw(page)
        bare = canvas.pixels()
        if overlay is None:
            return bare, bare, None
        layer = pdfium.PdfDocument(overlay)
        try:
            if len(layer) != 1:
                return bare, bare, f"{len(layer)} pages dans le calque"
            if any(abs(a - b) > 0.01 for a, b in zip(layer[0].get_size(), page.get_size())):
                return bare, bare, f"calque de {layer[0].get_size()}, page de {page.get_size()}"
            canvas.draw(layer[0])
        finally:
            layer.close()
        return bare, canvas.pixels(), None


def changed(before: np.ndarray, after: np.ndarray) -> int:
    return int((np.abs(before - after).max(axis=2) > PIXEL_LEVELS).sum())


def judge(judged: Judged, fiche: Fiche) -> Verdict:
    if not judged.keep_appearing(fiche.page) and fiche.overlay is None:
        return Verdict(0, 0)  # aucune annotation à dessiner, aucune dessinée : rien à comparer
    truth = judged.truth(fiche.page)
    bare, ours, problem = judged.composed(fiche.page, fiche.overlay)
    if problem is None and (fiche.overlay is None) != (fiche.result == "Nothing"):
        problem = f"la fiche dit {fiche.result}, calque {fiche.overlay}"
    return Verdict(changed(truth, ours), changed(truth, bare), problem)


def verdicts(fiches: Iterable[Fiche]) -> Iterator[tuple[Fiche, Verdict]]:
    """Le verdict de chaque fiche ; celles d'un même document se suivent, et ne l'ouvrent qu'une fois."""
    for source, pages in itertools.groupby(fiches, key=lambda fiche: fiche.source):
        judged = Judged(source)
        try:
            for fiche in pages:
                yield fiche, judge(judged, fiche)
        finally:
            judged.close()


def check(folders: list[Path], corpus: Path, real: Path, drawn_at_least: int) -> list[str]:
    """Les problèmes de ces passages ; aucun si tout passe."""
    problems, drawn, admitted = [], 0, 0
    fiches = [fiche for folder in folders for fiche in read_fiches(folder, corpus, real)]
    for fiche, verdict in verdicts(fiches):
        drawn += verdict.drawn > 0
        if verdict.problem:
            problems.append(f"{fiche.label} : {verdict.problem}")
        elif fiche.admitted and not verdict.different:
            problems.append(f"{fiche.label} : écart admis, mais plus vu")
        elif fiche.admitted >= verdict.different:
            admitted += verdict.different > 0
        else:
            problems.append(f"{fiche.label} : {verdict.different} pixel(s) loin de PDFium "
                            f"({verdict.drawn} que ses annotations changent, {fiche.result})")
    if drawn < drawn_at_least:
        problems.append(f"{drawn} page(s) que leurs annotations changent, {drawn_at_least} attendues")
    print(f"{len(fiches)} pages jugées, {drawn} que leurs annotations changent, {admitted} écart(s) admis")
    return problems


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("passages", nargs="+", type=Path)
    parser.add_argument("--corpus", type=Path, default=Path("corpus"))
    parser.add_argument("--reel", type=Path, default=Path("corpus-reel"))
    parser.add_argument("--dessinees", type=int, default=1)
    arguments = parser.parse_args()
    problems = check(arguments.passages, arguments.corpus, arguments.reel, arguments.dessinees)
    for problem in problems:
        print(f"ÉCHEC {problem}")
    print("0 échec" if not problems else f"{len(problems)} échec(s)")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
