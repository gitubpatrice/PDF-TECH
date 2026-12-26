"""Le contrôle négatif du juge du calque (`check_calque.py`, D-062, « Le juge du calque ») : chaque calque gâté doit être refusé,
et pour ce qu'il a de faux ; le même passage intact, et chaque calque réécrit sans rien changer par pikepdf, doivent passer.

Un calque n'est gâté que là où la faute peut se voir : une page que ses annotations changent (`Verdict.drawn`). Une faute que
l'image d'une page ne montre pas (décaler un calque uni, plus grand que la page) ne compte pas pour vue : chaque sorte de
sabotage doit être vue sur au moins une page de sa sorte, et le script dit sur combien.

Usage :
  python -I -X utf8 tools/sabotage_juge_calque.py <passage>... [--corpus corpus] [--reel corpus-reel]
Code de sortie : 0 si chaque témoin passe et si chaque sorte de sabotage est vue.
"""
from __future__ import annotations

import argparse
import dataclasses
import sys
import tempfile
from collections.abc import Callable
from pathlib import Path

import pikepdf

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
import check_calque as judge  # noqa: E402
from check_calque import Fiche  # noqa: E402

Edit = Callable[[pikepdf.Pdf], None]

# Le nom que le moteur donne aux apparences dans le calque (`OverlayBuilder.FORM`).
OVERLAY_FORM = "/PdfTechOverlay"


def edited(fiche: Fiche, folder: Path, edit: Edit) -> Fiche:
    """[fiche], son calque réécrit par pikepdf après [edit]."""
    output = folder / "calque.pdf"
    with pikepdf.open(fiche.overlay) as pdf:
        edit(pdf)
        pdf.save(output)
    return dataclasses.replace(fiche, overlay=output)


def wrapped(prefix: bytes, suffix: bytes = b"") -> Edit:
    """Le contenu du calque, entre [prefix] et [suffix]."""

    def edit(pdf: pikepdf.Pdf) -> None:
        page = pdf.pages[0]
        page.Contents = pdf.make_stream(prefix + b"\n" + page.Contents.read_bytes() + b"\n" + suffix)

    return edit


def twice(pdf: pikepdf.Pdf) -> None:
    page = pdf.pages[0]
    page.Contents = pdf.make_stream(page.Contents.read_bytes() * 2)


def half_turned(pdf: pikepdf.Pdf) -> None:
    page = pdf.pages[0]
    page.Rotate = (int(page.obj.get("/Rotate", 0)) + 180) % 360


def isolated(pdf: pikepdf.Pdf) -> None:
    """Chaque apparence dans un groupe isolé : un mode de fusion ne voit plus la page."""
    for form in pdf.pages[0].Resources.XObject.values():
        form.Group = pdf.make_indirect(pikepdf.Dictionary(S=pikepdf.Name.Transparency, I=True))


def without_page_resources(pdf: pikepdf.Pdf) -> None:
    """Les ressources que la page prête aux apparences, retirées ; restent les apparences elles-mêmes."""
    forms = {name: form for name, form in pdf.pages[0].Resources.XObject.items() if name.startswith(OVERLAY_FORM)}
    pdf.pages[0].Resources = pikepdf.Dictionary(XObject=pikepdf.Dictionary(forms))


# Chaque sorte de sabotage, et ce qu'elle fait à un calque. Aucune ne se voit partout.
SABOTAGES: dict[str, Edit] = {
    "décalé d'un point": wrapped(b"1 0 0 1 1 0 cm"),
    "décalé d'un point vers le haut": wrapped(b"1 0 0 1 0 1 cm"),
    "agrandi d'un centième": wrapped(b"1.01 0 0 1.01 0 0 cm"),
    "tourné d'un demi-tour": half_turned,
    "vidé": wrapped(b"0 0 0 0 re W n"),
    "groupe isolé": isolated,
    "sans les ressources de la page": without_page_resources,
    "dessiné deux fois": twice,
}


def seen_problems(fiche: Fiche) -> bool:
    [(_, verdict)] = judge.verdicts([fiche])
    return verdict.problem is not None or verdict.different > 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("passages", nargs="+", type=Path)
    parser.add_argument("--corpus", type=Path, default=Path("corpus"))
    parser.add_argument("--reel", type=Path, default=Path("corpus-reel"))
    arguments = parser.parse_args()
    fiches = [fiche for folder in arguments.passages for fiche in judge.read_fiches(folder, arguments.corpus, arguments.reel)]
    drawn = [fiche for fiche, verdict in judge.verdicts(fiches)
             if fiche.overlay and not fiche.admitted and verdict.drawn]
    failures = []

    with tempfile.TemporaryDirectory(prefix="juge-calque-") as directory:
        folder = Path(directory)
        refused = [fiche.label for fiche in drawn if seen_problems(edited(fiche, folder, lambda pdf: None))]
        print(f"témoins réécrits par pikepdf : {len(drawn) - len(refused)} sur {len(drawn)} passent")
        failures += [f"témoin refusé : {label}" for label in refused]

        for name, edit in SABOTAGES.items():
            seen = sum(seen_problems(edited(fiche, folder, edit)) for fiche in drawn)
            print(f"{name} : vu sur {seen} des {len(drawn)} pages dessinées")
            if not seen:
                failures.append(f"jamais vu : {name}")

    forgotten = [dataclasses.replace(fiche, overlay=None, result="Nothing") for fiche in drawn]
    missed = [fiche.label for fiche in forgotten if not seen_problems(fiche)]
    print(f"page dite sans rien à dessiner : vue sur {len(drawn) - len(missed)} des {len(drawn)}")
    failures += [f"calque oublié, pas vu : {label}" for label in missed]

    crossed = [dataclasses.replace(fiche, overlay=other.overlay) for fiche, other in zip(drawn, drawn[1:] + drawn[:1])]
    seen = sum(map(seen_problems, crossed))
    print(f"calque d'une autre page : vu sur {seen} des {len(drawn)}")
    if not seen:
        failures.append("jamais vu : le calque d'une autre page")

    for failure in failures:
        print(f"ÉCHEC {failure}")
    print("tout vu" if not failures else f"{len(failures)} échec(s)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
