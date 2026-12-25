"""Écrit corpus/texte.json, l'oracle des mots d'une page (D-062, D.1) : pour chaque fichier du corpus versionné que
PdfBox ouvre dans une session, et chaque page, les caractères visibles que PDFium y lit, dans l'ordre du contenu, et leur
place. Le test (`PageWordsCorpusTest`) y compare les mots du moteur.

Usage :
    python -I -X utf8 tools/make_oracle_texte.py corpus

Il lit corpus/analyse.json (tools/make_oracle_analyse.py) : les fichiers dont PdfBox lit les pages, l'arbre régulier.
Une page y est la suite de ses caractères et la liste de leurs centres, en dixièmes de point, en espace utilisateur (celui
des annotations), deux nombres par caractère. Les blancs n'y sont pas, ni les sauts de ligne que PDFium insère. Le test
déplie lui-même les ligatures : l'oracle garde ce que PDFium a rendu. Une page sans texte y est vide. D'un fichier
chiffré, il lit le jumeau en clair (corpus/jumeaux/) : PDFium n'ouvre pas tous ceux que PdfBox ouvre.
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

import pypdfium2 as pdfium

# Le trait d'union de fin de ligne, que PDFium remplace par ce caractère de contrôle (CPDF_TextPage).
PDFIUM_LINE_HYPHEN = "\x02"


def characters(page: pdfium.PdfPage) -> dict:
    """Les caractères visibles de [page] et leurs centres."""
    text_page = page.get_textpage()
    text, centres = [], []
    for index in range(text_page.count_chars()):
        character = text_page.get_text_range(index, 1).replace(PDFIUM_LINE_HYPHEN, "-")
        if not character.strip():
            continue
        left, bottom, right, top = text_page.get_charbox(index)
        text.append(character)
        centres += [round((left + right) * 5), round((bottom + top) * 5)]
    text_page.close()
    if any(len(character) != 1 for character in text):
        raise SystemExit(f"un caractère de plus d'un point de code : {text}")
    return {"text": "".join(text), "at": centres}


def pages_of(corpus: Path, name: str) -> list[dict]:
    twin = corpus / "jumeaux" / name
    document = pdfium.PdfDocument(twin if twin.is_file() else corpus / name)
    try:
        return [characters(page) for page in document]
    finally:
        document.close()


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    corpus = Path(sys.argv[1])
    analysed = json.loads((corpus / "analyse.json").read_text(encoding="utf-8"))["files"]
    names = sorted(name for name, facts in analysed.items()
                   if facts.get("pdfbox") and facts["regular"] and (corpus / name).is_file())
    files = {name: pages_of(corpus, name) for name in names}
    uneven = [name for name, pages in files.items() if len(pages) != analysed[name]["pages"]]
    if uneven:
        print(f"PDFium n'y compte pas les pages de l'arbre : {uneven}")
        return 1
    result = {"about": ("Oracle des mots d'une page (D-062, D.1), écrit par tools/make_oracle_texte.py : par fichier et "
                        "par page, les caractères visibles que lit PDFium et leurs centres, en dixièmes de point.")}
    # Une page par ligne : le fichier reste court, et une différence se lit. LF partout (.gitattributes).
    lines = [f' "about": {json.dumps(result["about"], ensure_ascii=False)},', ' "files": {']
    for position, (name, pages) in enumerate(files.items()):
        lines.append(f"  {json.dumps(name)}: [")
        lines += [f"   {json.dumps(page, ensure_ascii=False, separators=(',', ':'))}{',' if rank < len(pages) else ''}"
                  for rank, page in enumerate(pages, 1)]
        lines.append("  ]" + ("," if position < len(files) - 1 else ""))
    written = "{\n" + "\n".join(lines) + "\n }\n}\n"
    json.loads(written)
    (corpus / "texte.json").write_text(written, encoding="utf-8", newline="\n")
    print(f"texte.json : {len(files)} fichiers, {sum(map(len, files.values()))} pages, "
          f"{sum(len(page['text']) for pages in files.values() for page in pages)} caractères")
    return 0


if __name__ == "__main__":
    sys.exit(main())
