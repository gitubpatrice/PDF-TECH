"""Garde des polices du corpus (D-054) : aucun PDF du corpus n'embarque d'autre police que Liberation Sans.

Le dépôt est public : il ne porte aucune police qu'il ne peut pas redistribuer. Edge headless écrit le corpus en
Liberation Sans 2.1.5 (SIL OFL 1.1, `tools/fonts/`) ; reportlab y emploie les polices standard, non embarquées. Cette
garde relit chaque PDF et refuse :
- toute police embarquée (descripteur portant /FontFile, /FontFile2 ou /FontFile3) dont le nom n'est pas celui de
  `tools/fonts/` (préfixe de sous-ensemble admis : « AAAAAA+LiberationSans ») ;
- toute police Type3 : ses glyphes sont des dessins faits dans le fichier, dont rien ne dit d'où ils viennent (Skia
  en écrit pour un gras ou un italique qu'il fabrique) ;
- tout fichier qu'elle ne peut pas relire entièrement (voir plus bas).

Deux lectures, réunies :
- par qpdf (pikepdf), avec les mots de passe du corpus : tous les objets, y compris ceux rangés dans des flux d'objets ;
- brute, sur les octets : les dictionnaires écrits en clair (un nom n'est jamais chiffré, même dans un PDF chiffré).
  Elle seule lit un fichier que qpdf ne sait pas ouvrir (chiffré par certificat, abîmé, pas un PDF).
Un fichier que qpdf n'ouvre pas ET qui range des objets dans des flux d'objets (/Type /ObjStm) n'est pas relu en
entier : il est refusé comme invérifiable.

Usage : python -I -X utf8 tools/check_corpus_fonts.py <dossier ou fichier PDF>... [--recursive]
        python -I -X utf8 tools/check_corpus_fonts.py --self-test
Code de sortie 1 si un seul fichier est refusé ; chaque refus est listé. `--self-test` est le contrôle négatif : des
PDF fabriqués (Liberation admise ; Segoe UI embarquée, en clair puis dans un flux d'objets ; Type3) doivent être
jugés comme attendu. La CI le passe avant de croire le vert de la garde sur `corpus/`.
"""
from __future__ import annotations

import re
import sys
import tempfile
from collections.abc import Iterable, Sequence
from dataclasses import dataclass, field
from pathlib import Path

import pikepdf

# Les noms PostScript des polices de tools/fonts/, seules admises, avec ou sans préfixe de sous-ensemble.
ALLOWED_FONT = re.compile(r"(?:[A-Z]{6}\+)?LiberationSans")

_OBJECT = re.compile(rb"\d+\s+\d+\s+obj\b(.*?)(?:\bstream\b|\bendobj\b)", re.S)
_FONT_FILE = re.compile(rb"/FontFile[23]?(?![A-Za-z0-9])")
_FONT_NAME = re.compile(rb"/FontName\s*/([^\s/\[\]<>(){}%]+)")
_TYPE3 = re.compile(rb"/Subtype\s*/Type3(?![A-Za-z0-9])")
_OBJECT_STREAM = re.compile(rb"/Type\s*/ObjStm(?![A-Za-z0-9])")
_ESCAPE = re.compile(rb"#([0-9A-Fa-f]{2})")


@dataclass
class Report:
    path: Path
    readings: list[str] = field(default_factory=list)  # lectures faites : « qpdf », « brute »
    fonts: set[str] = field(default_factory=set)  # polices embarquées admises, vues
    refusals: set[str] = field(default_factory=set)  # ce qui refuse le fichier

    @property
    def ok(self) -> bool:
        return not self.refusals


def _name(raw: bytes) -> str:
    return _ESCAPE.sub(lambda m: bytes([int(m.group(1), 16)]), raw).decode("latin-1")


def _judge(report: Report, font_name: str | None) -> None:
    if font_name is None:
        report.refusals.add("police embarquée sans /FontName")
    elif ALLOWED_FONT.fullmatch(font_name):
        report.fonts.add(font_name)
    else:
        report.refusals.add(f"police embarquée {font_name}")


def _read_raw(data: bytes, report: Report) -> None:
    report.readings.append("brute")
    for match in _OBJECT.finditer(data):
        dictionary = match.group(1)
        if _FONT_FILE.search(dictionary):
            found = _FONT_NAME.search(dictionary)
            _judge(report, _name(found.group(1)) if found else None)
        if _TYPE3.search(dictionary):
            report.refusals.add("police Type3")


def _read_qpdf(path: Path, report: Report, passwords: Sequence[str]) -> bool:
    for password in passwords:
        try:
            pdf = pikepdf.open(path, password=password)
        except pikepdf.PasswordError:
            continue
        except Exception:  # noqa: BLE001 - qpdf ne l'ouvre pas : la lecture brute reste seule, et le dit
            return False
        with pdf:
            try:
                for obj in pdf.objects:
                    if not isinstance(obj, pikepdf.Dictionary):
                        continue
                    if any(key in obj for key in ("/FontFile", "/FontFile2", "/FontFile3")):
                        _judge(report, str(obj.FontName)[1:] if "/FontName" in obj else None)
                    if obj.get("/Subtype") == pikepdf.Name.Type3:
                        report.refusals.add("police Type3")
            except Exception:  # noqa: BLE001 - lecture interrompue (fichier abîmé) : dite, et non comptée entière
                report.readings.append("qpdf interrompue")
                return False
            report.readings.append("qpdf")
        return True
    return False


def check_file(path: Path, passwords: Sequence[str]) -> Report:
    report = Report(path)
    data = path.read_bytes()
    _read_raw(data, report)
    if not _read_qpdf(path, report, passwords) and _OBJECT_STREAM.search(data):
        report.refusals.add("invérifiable : qpdf ne l'ouvre pas et il range des objets dans des flux d'objets")
    return report


def pdf_files(targets: Iterable[Path], recursive: bool = False) -> list[Path]:
    files: list[Path] = []
    for target in targets:
        if target.is_dir():
            files.extend(sorted(target.rglob("*.pdf") if recursive else target.glob("*.pdf")))
        else:
            files.append(target)
    return files


def check(targets: Iterable[Path], passwords: Sequence[str], recursive: bool = False,
          root: Path | None = None) -> list[Report]:
    """Relit chaque PDF, imprime une ligne par fichier et rend les rapports ; aucun fichier n'est écrit."""
    reports = []
    for path in pdf_files(targets, recursive):
        report = check_file(path, passwords)
        shown = path.relative_to(root).as_posix() if root else path.as_posix()
        detail = ", ".join(sorted(report.refusals)) if report.refusals else (
            ", ".join(sorted(report.fonts)) or "aucune police embarquée")
        print(f"{'OK    ' if report.ok else 'REFUS '} {shown} : {detail} (lecture {' + '.join(report.readings)})")
        reports.append(report)
    refused = [r for r in reports if not r.ok]
    print(f"Garde des polices : {len(reports)} PDF relus, {len(refused)} refusé(s)")
    return reports


def _fabricated(path: Path, font_name: str, *, type3: bool = False, object_streams: bool = False) -> None:
    """Un PDF d'une page dont la police [font_name] est embarquée (ou Type3), pour le contrôle négatif."""
    pdf = pikepdf.new()
    descriptor = pikepdf.Dictionary(Type=pikepdf.Name.FontDescriptor, FontName=pikepdf.Name("/" + font_name))
    if not type3:
        descriptor.FontFile2 = pdf.make_stream(bytes(16))
    font = pikepdf.Dictionary(
        Type=pikepdf.Name.Font,
        Subtype=pikepdf.Name.Type3 if type3 else pikepdf.Name.TrueType,
        BaseFont=pikepdf.Name("/" + font_name),
        FontDescriptor=pdf.make_indirect(descriptor),
    )
    page = pdf.add_blank_page()
    page.Resources = pikepdf.Dictionary(Font=pikepdf.Dictionary(F1=pdf.make_indirect(font)))
    mode = pikepdf.ObjectStreamMode.generate if object_streams else pikepdf.ObjectStreamMode.disable
    pdf.save(path, object_stream_mode=mode)


def self_test() -> int:
    """Contrôle négatif (R-26) : la garde refuse ce qu'elle doit refuser, et laisse passer Liberation."""
    cases = [
        ("liberation.pdf", "AAAAAA+LiberationSans", {}, True),
        ("segoe.pdf", "BAAAAA+SegoeUI", {}, False),
        ("segoe-dans-un-flux-d-objets.pdf", "BAAAAA+SegoeUI", {"object_streams": True}, False),
        ("type3.pdf", "LiberationSans", {"type3": True}, False),
    ]
    failures = 0
    with tempfile.TemporaryDirectory() as temp:
        for name, font, options, accepted in cases:
            path = Path(temp) / name
            _fabricated(path, font, **options)
            report = check_file(path, [""])
            right = report.ok == accepted
            failures += 0 if right else 1
            print(f"{'ok    ' if right else 'RATÉ  '} {name} : {'admis' if report.ok else 'refusé'}, "
                  f"{'admis' if accepted else 'refusé'} attendu ({', '.join(sorted(report.refusals)) or '-'})")
    print(f"Contrôle négatif de la garde des polices : {len(cases)} cas, {failures} raté(s)")
    return 0 if failures == 0 else 1


def main(argv: list[str]) -> int:
    if argv == ["--self-test"]:
        return self_test()
    recursive = "--recursive" in argv
    targets = [Path(a) for a in argv if a != "--recursive"]
    if not targets:
        print(__doc__)
        return 2
    sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
    from make_corpus import PASSWORDS  # noqa: PLC0415 - les mots de passe du corpus, écrits une seule fois

    reports = check(targets, PASSWORDS, recursive)
    return 0 if reports and all(r.ok for r in reports) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
