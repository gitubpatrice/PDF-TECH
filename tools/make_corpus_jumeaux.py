"""Écrit corpus/jumeaux/ : le jumeau en clair de chaque chiffré sain du corpus versionné (D-062, précisions de B.5.3,
point 9), le même document enregistré sans chiffrement par pikepdf (qpdf). C'est l'oracle indépendant de la copie
réécrite de la visionneuse : PdfBox écrit cette copie déchiffrée, et elle doit se rendre comme le jumeau, page par page.

Les jumeaux ne sont pas des fichiers du corpus : FACTS.json ne les porte pas (make_corpus.pdfs_under les écarte),
aucun oracle ne les parcourt. Un jumeau garde le chemin de son chiffré sous jumeaux/ ; MANIFEST.tsv les liste.

Usage : python -I -X utf8 tools/make_corpus_jumeaux.py corpus
Après les trois générateurs du corpus, qui écrivent FACTS.json ; corpus/jumeaux/ ne doit pas exister.
"""
from __future__ import annotations

import hashlib
import io
import json
import sys
from pathlib import Path

import pikepdf

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
from make_corpus import TWINS  # noqa: E402


def twin_of(path: Path, user: str, pages: int) -> bytes:
    """[path] ouvert par son mot de passe utilisateur, enregistré en clair ; relu : en clair, et [pages] pages."""
    with pikepdf.open(path, password=user) as pdf:
        buffer = io.BytesIO()
        pdf.save(buffer, encryption=False)
    data = buffer.getvalue()
    with pikepdf.open(io.BytesIO(data)) as twin:
        if twin.is_encrypted or len(twin.pages) != pages:
            raise SystemExit(f"{path} : jumeau chiffré, ou de {len(twin.pages)} pages au lieu de {pages}")
    return data


def twins(root: Path) -> dict[str, bytes]:
    """Le jumeau de chaque chiffré sain par mot de passe de FACTS.json, par le chemin de ce chiffré."""
    facts = json.loads((root / "FACTS.json").read_text(encoding="utf-8"))["files"]
    return {name: twin_of(root / name, entry["encryption"]["user"], entry["pages"])
            for name, entry in sorted(facts.items())
            if not entry["damaged"] and (entry.get("encryption") or {}).get("filter") == "Standard"}


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    root = Path(sys.argv[1])
    out = root / TWINS
    if out.exists():
        print(f"{out} existe : les jumeaux se régénèrent en entier, après le corpus (corpus/README.md)")
        return 2
    made = twins(root)
    lines = ["chiffré\toctets\tsha256"]
    for name, data in made.items():
        target = out / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        lines.append(f"{name}\t{len(data)}\t{hashlib.sha256(data).hexdigest()}")
    # LF, comme le veut .gitattributes (sous Windows, write_text écrirait CRLF).
    (out / "MANIFEST.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(f"{len(made)} jumeaux en clair écrits dans {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
