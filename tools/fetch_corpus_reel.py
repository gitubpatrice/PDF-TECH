"""Télécharge le corpus réel (D-061, E2) : les PDF publics que liste corpus/reel.json, dans un dossier ignoré par Git
(corpus-reel/), chacun refusé si son empreinte SHA-256 diffère ; puis écrit corpus/reel-facts.json, leurs faits lus
comme ceux de FACTS.json (tools/make_corpus.py, `read_facts`), sous `reel/<nom>`.

Usage :
    python -I -X utf8 tools/fetch_corpus_reel.py corpus corpus-reel

Ce sont des données non sûres, que personne n'a écrites pour une garde : jamais exécutées, lues seulement par pikepdf
et pyHanko, sous `python -I`. Le téléchargeur ne demande que du HTTPS (une redirection ailleurs est refusée), sous un
nom de client générique, et n'écrit jamais plus que la taille annoncée : chaque fichier va dans un `.part`, renommé
seulement si son empreinte est la bonne. Un fichier déjà là et juste ne se retélécharge pas. Les octets étant fixés
par leur empreinte et les outils par tools/requirements-corpus.txt, reel-facts.json se refait à l'identique.

Un fichier que qpdf doit reconstruire arrête le script, tant que reel.json ne le dit pas abîmé (`damaged`) et que
tools/make_oracle_pivoter.py ne lui écrit pas son attente, avec sa raison (D-061, E1, point 2).
"""
from __future__ import annotations

import hashlib
import json
import re
import ssl
import sys
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path

import certifi

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
from make_corpus import Known, read_facts, write_facts  # noqa: E402

MANIFEST = "reel.json"
FACTS = "reel-facts.json"
PREFIX = "reel/"  # le chemin d'un fichier réel dans l'oracle et les faits
CLIENT = "pdf-corpus-fetch/1.0"
CHUNK = 1 << 20
TIMEOUT_SECONDS = 120
FACTS_ABOUT = ("Faits de chaque PDF du corpus réel (corpus/reel.json), lus comme ceux de FACTS.json par "
               "tools/fetch_corpus_reel.py sur les fichiers téléchargés et vérifiés ; clés : corpus/README.md")
NAME = re.compile(r"[a-z0-9][a-z0-9-]*\.pdf")
SHA256 = re.compile(r"[0-9a-f]{64}")


@dataclass(frozen=True)
class RealFile:
    """Une entrée du manifeste, écrite à la main."""

    name: str
    url: str
    sha256: str
    size: int
    producer: str
    why: str
    user: str | None  # le mot de passe utilisateur d'un chiffré ; son propriétaire n'est jamais connu
    damaged: bool  # qpdf doit le reconstruire : son attente s'écrit à la main

    @staticmethod
    def of(entry: dict) -> RealFile:
        item = RealFile(entry["name"], entry["url"], entry["sha256"], entry["bytes"], entry["producer"], entry["why"],
                        entry.get("user"), entry.get("damaged", False))
        problems = [what for what, wrong in (
            ("nom : minuscules, chiffres et tirets, en .pdf", not NAME.fullmatch(item.name)),
            ("adresse hors de HTTPS", not item.url.startswith("https://")),
            ("empreinte : 64 chiffres hexadécimaux en minuscules", not SHA256.fullmatch(item.sha256)),
            ("taille nulle ou négative", item.size <= 0),
            ("producteur ou raison vide", not item.producer.strip() or not item.why.strip()),
        ) if wrong]
        if problems:
            raise SystemExit(f"{MANIFEST}, {entry.get('name')!r} : " + " ; ".join(problems))
        return item

    @property
    def known(self) -> Known:
        """Ce que le manifeste sait du fichier, pour `read_facts` : tout le reste se relit sur lui."""
        return Known(damaged=self.damaged, user=self.user, owner_known=False)


def manifest(corpus: Path) -> list[RealFile]:
    files = [RealFile.of(entry) for entry in json.loads((corpus / MANIFEST).read_text(encoding="utf-8"))["files"]]
    names = [item.name for item in files]
    if len(set(names)) != len(names):
        raise SystemExit(f"{MANIFEST} : deux fichiers du même nom")
    return files


def digest(path: Path) -> str:
    hasher = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(CHUNK), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


class HttpsOnly(urllib.request.HTTPRedirectHandler):
    """Une redirection vers autre chose que HTTPS est refusée."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: ANN001, ANN201 - signature d'urllib
        if not newurl.startswith("https://"):
            raise urllib.error.HTTPError(newurl, code, "redirection hors de HTTPS refusée", headers, fp)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def download(item: RealFile, part: Path) -> None:
    """[item] écrit dans [part], sans dépasser sa taille annoncée ; les certificats de certifi, épinglé avec le
    reste des outils."""
    opener = urllib.request.build_opener(
        HttpsOnly, urllib.request.HTTPSHandler(context=ssl.create_default_context(cafile=certifi.where())))
    request = urllib.request.Request(item.url, headers={"User-Agent": CLIENT})
    with opener.open(request, timeout=TIMEOUT_SECONDS) as response, part.open("wb") as out:
        written = 0
        while chunk := response.read(CHUNK):
            written += len(chunk)
            if written > item.size:
                raise ValueError(f"plus de {item.size} octets annoncés")
            out.write(chunk)


def fetched(item: RealFile, folder: Path) -> str | None:
    """[item] dans [folder], téléchargé s'il y manque ou y diffère ; ce qui ne va pas, ou rien."""
    target = folder / item.name
    if target.exists() and digest(target) == item.sha256:
        return None
    part = folder / f"{item.name}.part"
    try:
        download(item, part)
    except (OSError, ValueError) as error:  # urllib.error.URLError est un OSError
        part.unlink(missing_ok=True)
        return f"téléchargement refusé : {error}"
    found, size = digest(part), part.stat().st_size
    if found != item.sha256 or size != item.size:
        part.unlink()
        return f"{size} octets d'empreinte {found}, attendu {item.size} d'empreinte {item.sha256}"
    part.replace(target)
    return None


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    corpus, folder = Path(sys.argv[1]), Path(sys.argv[2])
    files = manifest(corpus)
    folder.mkdir(exist_ok=True)
    problems = [f"{item.name} : {problem}" for item in files if (problem := fetched(item, folder))]
    listed = {item.name for item in files}
    problems += [f"{path.name} : dans {folder}, hors du manifeste" for path in sorted(folder.iterdir())
                 if path.name not in listed]
    if problems:
        print("Échecs :\n  " + "\n  ".join(problems))
        return 1
    facts: dict[str, dict] = {}
    for item in files:
        try:
            facts[PREFIX + item.name], found = read_facts(folder / item.name, item.known)
        except Exception as error:  # noqa: BLE001 - un fichier que qpdf ne lit pas est un écart, listé avec les autres
            found = [f"illisible ({type(error).__name__}: {error})"]
        problems += [f"{item.name} : {problem}" for problem in found]
    if problems:
        print("Faits non tenus :\n  " + "\n  ".join(problems))
        return 1
    write_facts(corpus / FACTS, FACTS_ABOUT, facts)
    total = sum(item.size for item in files)
    print(f"{len(files)} fichiers réels vérifiés ({total / 2**20:.1f} Mio) ; {FACTS} écrit")
    return 0


if __name__ == "__main__":
    sys.exit(main())
