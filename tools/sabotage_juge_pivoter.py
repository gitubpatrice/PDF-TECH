"""Le contrôle négatif du juge des sorties de Pivoter (`check_pivoter.py`, D-061, E2) : chaque sortie fausse doit être
refusée, et pour le motif voulu ; chaque témoin doit tout passer.

Les témoins :
- chaque cas du passage de la matrice, tel que l'appareil l'a écrit (le juge entier, `check_run`) ;
- chaque entrée d'un cas complet tournée par qpdf (pikepdf), une autre écriture que PdfBox : le juge ne tient pas à
  la façon dont PdfBox écrit, seulement à ce qu'une rotation doit faire ;
- les outils qui gâtent, à vide : une sortie complète réécrite par pikepdf sans rien changer, une révision ajoutée
  réémise telle quelle. Un sabotage vu l'est donc pour ce qu'il a gâté, pas pour l'outil.

Les sabotages : une vraie sortie, sa fiche ou son annonce, gâtées d'une seule chose — par pikepdf (sorties
complètes), octet par octet dans la révision ajoutée (sorties incrémentales), ou dans les fiches. Chaque essai est jugé
seul, dans un dossier à lui, par les fonctions du juge (`judge_case`, `judge_tube`) ; chacun des motifs attendus doit
être dit. Le passage lui-même aussi : un cas en moins, un cas de l'autre part du corpus, une famille en moins
(`check_cases`, `check_families`).

Un passage du corpus réel (D-061, E2 : `matrice-reel/`, `familles-reel/`) a ses propres essais, sur des sorties de
fichiers que personne n'a écrits pour le juge, et un de plus : l'entrée de la famille réelle qui n'est plus celle du
manifeste. Il se passe de `--revision` : la révision ne se mesure que sur le corpus versionné.

Usage :
  python -I -X utf8 tools/sabotage_juge_pivoter.py <passage de la matrice> [--revision <passage>] --tubes <passage>
      [--corpus corpus] [--reel corpus-reel]
Code de sortie : 0 si chaque témoin passe et si chaque sabotage est vu.

Les assembleurs d'octets (`with_objects`, `last_body`, `with_entry`, `last_revision`, `emitted`, `reemitted`, …) sont
repris du prototype (`pdf_tech_kotlin_proto/tools/sabotage_p6.py`, P6).
"""
from __future__ import annotations

import argparse
import copy
import dataclasses
import json
import re
import shutil
import sys
import tempfile
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path

import pikepdf

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
import check_pivoter as judge  # noqa: E402
from check_pivoter import Motif  # noqa: E402
from pdf_sections import (  # noqa: E402
    OBJECT_HEADER, SUBSECTION, TABLE_ENTRY, TRAILER, is_xref_stream, last_startxref, sections)

SEED = 1


@dataclass
class Spot:
    """Le dossier d'un essai : la copie d'un cas (entrée, sortie) ou d'une famille (par fichier, par tube), et de quoi
    l'ouvrir."""

    folder: Path
    case: judge.Case
    corpus: judge.Corpus
    matrix: Path  # le passage d'où l'essai est copié

    @property
    def output(self) -> Path:
        return self.folder / judge.OUTPUT

    @property
    def source(self) -> Path:
        return self.folder / judge.INPUT

    @property
    def judged(self) -> judge.Judged:
        return self.corpus.judged(self.case, self.source, self.output)

    def open(self, path: Path | None = None) -> pikepdf.Pdf:
        return self.judged.open(path or self.output)


Damage = Callable[[Spot], None]


@dataclass(frozen=True)
class Trial:
    """Un essai sur le cas [case] (ou, préfixé `tube:`, sur une famille) : [damage] gâte ses fichiers, [fiche] sa
    fiche, [announced] son annonce ; le juge doit dire chacun des [expected], et aucun des [absent] (la limite d'un
    contrôle, que l'essai écrit). Sans motif, un témoin : tout passe."""

    name: str
    case: str
    expected: tuple[str, ...] = ()
    absent: tuple[str, ...] = ()
    damage: Damage | None = None
    fiche: Callable[[dict], None] | None = None
    announced: Callable[[list[str]], list[str]] | None = None


# --- Gâter par pikepdf (sorties complètes) ------------------------------------------------------------------------


def edited(change: Callable[[pikepdf.Pdf, Spot], None], encryption: Callable[[Spot], object] | None = None) -> Damage:
    """La sortie réécrite par pikepdf après [change] ; [encryption] : son chiffrement (par défaut, en clair pour une
    sortie en clair, celui d'origine rejoué sinon : les mêmes mots de passe, droits et méthode)."""
    def damage(spot: Spot) -> None:
        with spot.open() as pdf:
            change(pdf, spot)
            saved(pdf, spot.folder / "gate.pdf", (encryption or same_encryption)(spot))
        (spot.folder / "gate.pdf").replace(spot.output)
    return damage


def saved(pdf: pikepdf.Pdf, path: Path, encryption: object) -> None:
    """Écrit par qpdf sans rien de son cru : pikepdf récrit sinon la version du PDF dans le XMP (`pdf:PDFVersion`).
    Le trailer qu'il reconstruit d'une entrée abîmée a perdu `/Size`, et qpdf ne l'écrit alors pas (il se relit
    lui-même en « file is damaged ») : une valeur quelconque suffit, il la recalcule."""
    if "/Size" not in pdf.trailer:
        pdf.trailer.Size = 0
    pdf.save(path, encryption=encryption, fix_metadata_version=False)


def same_encryption(spot: Spot) -> object:
    passwords = spot.judged.passwords
    if spot.case.expected.get("encryption") != "reencrypted" or passwords is None:
        return False
    with spot.open() as pdf:
        allow = pdf.allow
    return pikepdf.Encryption(owner=passwords.owner, user=passwords.user, R=6, allow=allow)


def unchanged(pdf: pikepdf.Pdf, spot: Spot) -> None:
    pass


def last_page_dropped(pdf: pikepdf.Pdf, spot: Spot) -> None:
    del pdf.pages[-1]


def second_page_turned_again(pdf: pikepdf.Pdf, spot: Spot) -> None:
    pdf.pages[1].rotate(90, relative=True)


def info_retitled_pdf(pdf: pikepdf.Pdf, spot: Spot) -> None:
    pdf.trailer.Info.Title = pikepdf.String("Titre change")


def catalog_page_mode(pdf: pikepdf.Pdf, spot: Spot) -> None:
    """Une clé de plus au catalogue, que ni les listes ni le rendu ne voient : le graphe seul."""
    pdf.Root.PageLayout = pikepdf.Name.TwoColumnLeft


def last_bookmark_removed(pdf: pikepdf.Pdf, spot: Spot) -> None:
    with pdf.open_outline() as outline:
        outline.root.pop()


def other_xmp_author(pdf: pikepdf.Pdf, spot: Spot) -> None:
    with pdf.open_metadata(set_pikepdf_as_editor=False, update_docinfo=False) as meta:
        meta["dc:creator"] = ["Autre auteur"]


def note_rewritten(pdf: pikepdf.Pdf, spot: Spot) -> None:
    annotation = next(a for page in pdf.pages for a in page.obj.get("/Annots", []) if "/Contents" in a)
    annotation.Contents = pikepdf.String("Autre note")


def first_box_widened(pdf: pikepdf.Pdf, spot: Spot) -> None:
    box = [float(v) for v in pdf.pages[0].mediabox]
    pdf.pages[0].obj.MediaBox = [box[0], box[1], box[2] + 10, box[3]]


def field_value_changed(pdf: pikepdf.Pdf, spot: Spot) -> None:
    field_ = next(f for f in pdf.Root.AcroForm.Fields if "/V" in f and isinstance(f.V, pikepdf.String))
    field_.V = pikepdf.String("Autre valeur")


def destination_renamed(pdf: pikepdf.Pdf, spot: Spot) -> None:
    dests = pdf.Root.Dests
    key = sorted(dests.keys())[0]
    dests["/Renommee"] = dests[key]
    del dests[key]


def square_drawn(pdf: pikepdf.Pdf, spot: Spot) -> None:
    pdf.pages[0].contents_add(pdf.make_stream(b"q 0 g 30 30 40 40 re f Q"), prepend=False)


def background_lightly_tinted(pdf: pikepdf.Pdf, spot: Spot) -> None:
    """Un fond gris à 98 % sous toute la première page : 5 niveaux de moins que le blanc, sous la barre du rendu."""
    pdf.pages[0].contents_add(pdf.make_stream(b"q 0.98 g -10000 -10000 20000 20000 re f Q"), prepend=True)


def structure_language_changed(pdf: pikepdf.Pdf, spot: Spot) -> None:
    """La langue de l'arbre de structure : un objet qu'aucune liste ni aucun rendu ne montre."""
    pdf.Root.StructTreeRoot.K.Lang = pikepdf.String("en-US")


def annotation_lost(pdf: pikepdf.Pdf, spot: Spot) -> None:
    del pdf.pages[0].obj.Annots[-1]


def sentinel_in_info(pdf: pikepdf.Pdf, spot: Spot) -> None:
    pdf.trailer.Info.Sabotage = pikepdf.String(spot.corpus.sentinels[spot.case.input][0])


def usage_rights_restored(pdf: pikepdf.Pdf, spot: Spot) -> None:
    with spot.open(spot.source) as source:
        pdf.Root.Perms = pdf.copy_foreign(source.make_indirect(source.Root.Perms))  # direct : copié par un détour


def in_clear(spot: Spot) -> object:
    return False


def encrypted_anyway(spot: Spot) -> object:
    return pikepdf.Encryption(owner="sabotage", user="", R=6)


def other_rights(spot: Spot) -> object:
    passwords = spot.judged.passwords
    with spot.open() as pdf:
        rights = {name: getattr(pdf.allow, name) for name in judge.PERMISSIONS}
    rights["extract"] = not rights["extract"]
    return pikepdf.Encryption(owner=passwords.owner, user=passwords.user, R=6, allow=pikepdf.Permissions(**rights))


def aes_128(spot: Spot) -> object:
    passwords = spot.judged.passwords
    with spot.open() as pdf:
        allow = pdf.allow
    return pikepdf.Encryption(owner=passwords.owner, user=passwords.user, R=4, aes=True, allow=allow)


def other_user_password(spot: Spot) -> object:
    passwords = spot.judged.passwords
    with spot.open() as pdf:
        allow = pdf.allow
    return pikepdf.Encryption(owner=passwords.owner, user="autre", R=6, allow=allow)


# --- Le témoin de qpdf : l'entrée tournée par une autre écriture ----------------------------------------------------


def rotated_by_qpdf(spot: Spot) -> None:
    """L'entrée tournée par qpdf (`rotate`, qui lit le /Rotate hérité), écrite d'un bloc comme l'oracle le veut : en
    clair ou rechiffrée en R6, les droits d'usage retirés."""
    with spot.open(spot.source) as pdf:
        for page in pdf.pages:
            page.rotate(spot.case.degrees, relative=True)
        if spot.case.consequence("usage_rights_lost") and "/Perms" in pdf.Root:
            for key in judge.USAGE_RIGHTS:
                if key in pdf.Root.Perms:
                    del pdf.Root.Perms[key]
        passwords = spot.judged.passwords
        encryption = (pikepdf.Encryption(owner=passwords.owner, user=passwords.user, R=6, allow=pdf.allow)
                      if spot.case.expected["encryption"] == "reencrypted" else False)
        saved(pdf, spot.folder / "qpdf.pdf", encryption)
    (spot.folder / "qpdf.pdf").replace(spot.output)


# --- Gâter octet par octet (sorties incrémentales) : la dernière révision, une table classique --------------------


def with_objects(data: bytes, objects: dict[int, bytes]) -> bytes:
    """[data] dont la dernière révision déclare en plus [objects] (numéro → contenu, génération 0), écrits juste avant
    sa table, qui reçoit leurs entrées. Rien d'autre ne bouge."""
    start = last_startxref(data)
    if data[start:start + 4] != b"xref":
        raise ValueError("la dernière section n'est pas une table classique")
    trailer_at = data.index(b"trailer", start)
    startxref_at = data.rindex(b"startxref")
    body, entries, position = b"", b"", start
    for number, content in objects.items():
        entries += b"%d 1\n%010d 00000 n\r\n" % (number, position)
        written = indirect(number, content)
        body += written
        position += len(written)
    tail = re.sub(rb"(startxref\s+)\d+", lambda m: m.group(1) + str(position).encode(), data[startxref_at:], count=1)
    return data[:start] + body + data[start:trailer_at] + entries + data[trailer_at:startxref_at] + tail


def last_body(data: bytes, number: int) -> bytes:
    """Le contenu de la dernière définition de l'objet [number] (un dictionnaire, sans flux)."""
    found = list(re.finditer(rb"(?<![0-9])%d\s+0\s+obj\b" % number, data))
    if not found:
        raise ValueError(f"objet {number} absent")
    content = data[found[-1].end():data.index(b"endobj", found[-1].end())].strip()
    if b"stream" in content:
        raise ValueError(f"objet {number} : un flux")
    return content


def with_entry(content: bytes, key: bytes, value: bytes) -> bytes:
    """Le dictionnaire [content] avec une entrée de plus (une clé déjà là serait en double, et rien ne changerait)."""
    if re.search(rb"/" + key + rb"(?![A-Za-z0-9])", content):
        raise ValueError(f"/{key.decode()} déjà dans le dictionnaire")
    return content.replace(b"<<", b"<< /" + key + b" " + value + b" ", 1)


@dataclass(frozen=True)
class Revision:
    """La dernière révision d'une sortie à table classique : les octets qui la précèdent, ses objets (numéro →
    « n 0 obj … endobj »), dans l'ordre des octets, et le texte de son trailer."""

    before: bytes
    objects: dict[int, bytes]
    trailer: bytes


def last_revision(data: bytes) -> Revision:
    start = last_startxref(data)
    if data[start:start + 4] != b"xref":
        raise ValueError("la dernière section n'est pas une table classique")
    position, offsets = start + 4, {}
    while not TRAILER.match(data, position):
        subsection = SUBSECTION.match(data, position)
        position = subsection.end()
        for number in range(int(subsection[1]), int(subsection[1]) + int(subsection[2])):
            entry = TABLE_ENTRY.match(data, position)
            position = entry.end()
            if entry[3] == b"n":
                offsets[number] = int(entry[1])
    order = sorted(offsets, key=offsets.get)
    bounds = [offsets[number] for number in order] + [start]
    trailer = data[data.index(b"trailer", position):data.rindex(b"startxref")]
    return Revision(data[:bounds[0]], {n: data[bounds[i]:bounds[i + 1]] for i, n in enumerate(order)}, trailer)


def indirect(number: int, body: bytes) -> bytes:
    return b"%d 0 obj\n%s\nendobj\n" % (number, body)


def xref_table(offsets: dict[int, int]) -> bytes:
    table = b"xref\n0 1\n0000000000 65535 f\r\n"
    for number in sorted(offsets):
        table += b"%d 1\n%010d 00000 n\r\n" % (number, offsets[number])
    return table


def emitted(before: bytes, objects: dict[int, bytes], trailer: bytes) -> bytes:
    """[before], puis une révision de [objects] (« n 0 obj … endobj ») avec sa table, [trailer] et son startxref."""
    out, offsets = bytearray(before), {}
    for number, chunk in objects.items():
        offsets[number] = len(out)
        out += chunk
    xref = len(out)
    return bytes(out + xref_table(offsets) + trailer + b"startxref\n%d\n%%%%EOF\n" % xref)


@dataclass(frozen=True)
class Rewrite:
    """Ce qu'une réémission de la dernière révision change : des objets (contenu neuf), d'autres retirés, le texte du
    trailer."""

    objects: dict[int, bytes] = field(default_factory=dict)
    dropped: frozenset[int] = frozenset()
    trailer: Callable[[bytes], bytes] = lambda text: text


def reemitted(rewrite: Callable[[Spot, Revision], Rewrite] = lambda spot, revision: Rewrite()) -> Damage:
    """La dernière révision réémise, changée de ce que [rewrite] y lit ; sans rien, un témoin."""
    def damage(spot: Spot) -> None:
        revision = last_revision(spot.output.read_bytes())
        change = rewrite(spot, revision)
        objects = {number: chunk for number, chunk in revision.objects.items() if number not in change.dropped}
        objects.update({number: indirect(number, body) for number, body in change.objects.items()})
        spot.output.write_bytes(emitted(revision.before, objects, change.trailer(revision.trailer)))
    return damage


def appended(objects: Callable[[Spot, bytes], dict[int, bytes]]) -> Damage:
    """Une révision de plus, après la dernière : les objets que rend [objects], le trailer de la dernière, son /Prev
    pointant sur elle."""
    def damage(spot: Spot) -> None:
        data = spot.output.read_bytes()
        start = last_startxref(data)
        trailer = data[data.rindex(b"trailer"):data.rindex(b"startxref")]
        trailer, count = re.subn(rb"/Prev\s+\d+", b"/Prev %d" % start, trailer)
        if not count:
            trailer = trailer.replace(b"<<", b"<< /Prev %d " % start, 1)
        found = objects(spot, data)
        spot.output.write_bytes(emitted(data, {n: indirect(n, body) for n, body in found.items()}, trailer))
    return damage


def page_numbers(spot: Spot) -> list[int]:
    with spot.open() as pdf:
        return [page.obj.objgen[0] for page in pdf.pages]


def first_page_again(spot: Spot, data: bytes) -> dict[int, bytes]:
    number = page_numbers(spot)[0]
    return {number: last_body(data, number)}


def object_number(spot: Spot, find: Callable[[pikepdf.Pdf], pikepdf.Object]) -> int:
    with spot.open() as pdf:
        return find(pdf).objgen[0]


def info_retitled(spot: Spot, data: bytes) -> dict[int, bytes]:
    number = object_number(spot, lambda pdf: pdf.trailer.Info)
    return {number: with_entry(last_body(data, number), b"SabotageJuge", b"(Info change)")}


def orphan(spot: Spot, data: bytes) -> dict[int, bytes]:
    return {int(re.findall(rb"/Size\s+(\d+)", data)[-1]): b"<< /Orphelin true >>"}


def declared_twice(spot: Spot, data: bytes) -> dict[int, bytes]:
    number = sections(data)[0].objects[0][0]
    return {number: last_body(data, number)}


def info_again(spot: Spot, data: bytes) -> dict[int, bytes]:
    """/Info redéclaré à l'identique dans la révision : un objet récrit qui n'est pas une page, sans rien changer."""
    number = object_number(spot, lambda pdf: pdf.trailer.Info)
    return {number: last_body(data, number)}


def permissions_widened(spot: Spot, data: bytes) -> dict[int, bytes]:
    """Le /P du /Encrypt gardé, redéclaré à tous les droits."""
    number = int(re.findall(rb"/Encrypt\s+(\d+)\s+0\s+R", data)[-1])
    widened, count = re.subn(rb"/P\s+-?\d+", b"/P -4", last_body(data, number), count=1)
    if count != 1:
        raise ValueError("pas de /P dans /Encrypt")
    return {number: widened}


def encrypt_annotated(spot: Spot, data: bytes) -> dict[int, bytes]:
    """Le dictionnaire /Encrypt redéclaré avec une entrée de plus, sans effet sur la clé (il n'est jamais chiffré)."""
    number = int(re.findall(rb"/Encrypt\s+(\d+)\s+0\s+R", data)[-1])
    return {number: with_entry(last_body(data, number), b"SabotageJuge", b"true")}


def signature_value_flipped(spot: Spot, data: bytes) -> dict[int, bytes]:
    """La valeur de la première signature redéclarée, un chiffre de /Contents changé : les octets signés intacts."""
    number = object_number(spot, lambda pdf: next(f.V for f in pdf.Root.AcroForm.Fields
                                                  if f.get("/FT") == "/Sig" and "/V" in f))
    body = last_body(data, number)
    flipped, count = re.subn(rb"(/Contents\s*<0*)([0-9A-Fa-f])",
                             lambda m: m[1] + (b"1" if m[2] != b"1" else b"2"), body, count=1)
    if count != 1:
        raise ValueError("pas de /Contents dans la signature")
    return {number: flipped}


def page_with_key(spot: Spot, revision: Revision) -> Rewrite:
    number = page_numbers(spot)[0]
    return Rewrite({number: with_entry(last_body(revision.objects[number], number), b"SabotageJuge", b"true")})


def page_as_before(spot: Spot, revision: Revision) -> Rewrite:
    """La première page récrite telle qu'elle était dans l'entrée : la rotation oubliée."""
    number = page_numbers(spot)[0]
    return Rewrite({number: last_body(revision.before, number)})


def page_turned_wrong(spot: Spot, revision: Revision) -> Rewrite:
    """La première page tournée d'un demi-tour de plus : ni la rotation voulue, ni celle de l'entrée."""
    number = page_numbers(spot)[0]
    body = last_body(revision.objects[number], number)
    turned, count = re.subn(rb"/Rotate\s+(\d+)", lambda m: b"/Rotate %d" % ((int(m[1]) + 180) % 360), body, count=1)
    if count != 1:
        raise ValueError("pas de /Rotate sur la page récrite")
    return Rewrite({number: turned})


def first_id_changed(spot: Spot, revision: Revision) -> Rewrite:
    def change(text: bytes) -> bytes:
        changed, count = re.subn(rb"(/ID\s*\[\s*<)([0-9A-Fa-f])", lambda m: m[1] + (b"0" if m[2] != b"0" else b"1"),
                                 text, count=1)
        if count != 1:
            raise ValueError("pas de /ID dans le trailer")
        return changed
    return Rewrite(trailer=change)


def prev_wrong(spot: Spot, revision: Revision) -> Rewrite:
    return Rewrite(trailer=lambda text: re.sub(rb"/Prev\s+(\d+)", lambda m: b"/Prev %d" % (int(m[1]) - 1), text,
                                               count=1))


def table_stream(revision: Revision) -> tuple[int, bytes]:
    """Le flux de références que déclare la révision (la seconde table d'un ajout à un fichier hybride) : son numéro,
    son contenu entre `obj` et `endobj`."""
    found = [number for number, chunk in revision.objects.items() if is_xref_stream(chunk, 0)]
    if len(found) != 1:
        raise ValueError(f"{len(found)} flux de références dans la révision")
    chunk = revision.objects[found[0]]
    return found[0], chunk[OBJECT_HEADER.match(chunk).end():chunk.rindex(b"endobj")].strip()


def table_stream_again(spot: Spot, revision: Revision) -> Rewrite:
    """Le flux de références de la révision recopié sous un numéro neuf, que /Size compte : deux dans la révision."""
    _, body = table_stream(revision)
    size = int(re.search(rb"/Size\s+(\d+)", revision.trailer)[1])
    return Rewrite({size: body}, trailer=lambda text: re.sub(rb"/Size\s+\d+", b"/Size %d" % (size + 1), text, count=1))


def table_stream_as_info(spot: Spot, revision: Revision) -> Rewrite:
    """Le flux de références de la révision écrit sous le numéro de /Info : un objet de l'entrée remplacé par ce qui
    passe pour de la structure."""
    number, body = table_stream(revision)
    return Rewrite({object_number(spot, lambda pdf: pdf.trailer.Info): body}, dropped=frozenset({number}))


# --- Gâter autrement ----------------------------------------------------------------------------------------------


def original_byte_flipped(spot: Spot) -> None:
    """Un octet du commentaire binaire de la 2e ligne (l'entrée, que la signature couvre) changé."""
    data = bytearray(spot.output.read_bytes())
    second = data.index(b"\n") + 1
    if data[second:second + 1] != b"%":
        raise ValueError("la 2e ligne n'est pas un commentaire")
    data[second + 1] ^= 0x01
    spot.output.write_bytes(bytes(data))


def rewritten_whole(spot: Spot) -> None:
    """La sortie incrémentale réécrite d'un bloc par pikepdf, au même chiffrement : même contenu, plus d'ajout."""
    with spot.open() as pdf:
        saved(pdf, spot.folder / "gate.pdf", False if not pdf.is_encrypted else None)
    (spot.folder / "gate.pdf").replace(spot.output)


def offsets_shifted(spot: Spot) -> None:
    """Un octet de plus après l'en-tête : chaque position de la table tombe à côté, qpdf doit reconstruire."""
    data = spot.output.read_bytes()
    header = data.index(b"\n") + 1
    spot.output.write_bytes(data[:header] + b"\n" + data[header:])


def input_byte_flipped(spot: Spot) -> None:
    data = bytearray(spot.source.read_bytes())
    data[len(data) // 2] ^= 0x01
    spot.source.write_bytes(bytes(data))


def output_of(case_id: str) -> Damage:
    """Une sortie là où l'oracle refuse : celle d'un autre cas."""
    def damage(spot: Spot) -> None:
        shutil.copyfile(spot.matrix / case_id / judge.OUTPUT, spot.output)
    return damage


def tube_retitled(spot: Spot) -> None:
    """Par le tube, la sortie du fichier, son /Info retitré."""
    pipe = spot.folder / judge.BY_PIPE
    with pikepdf.open(spot.folder / judge.BY_FILE) as pdf:
        pdf.trailer.Info.Title = pikepdf.String("Par le tube")
        pdf.save(pipe)


# --- Les essais ---------------------------------------------------------------------------------------------------

PLAIN = "texte-latin--sans-mot-de-passe"
SIGNED = "p6--approbation--sans-mot-de-passe"
REENCRYPTED = "chiffre-aes-128--proprietaire"
KEPT = "chiffre-aes-256--proprietaire"
HYBRID = "p6--signe-hybride--sans-mot-de-passe"

TRIALS = (
    # Les outils, à vide
    Trial("réécrite par pikepdf, rien de changé", PLAIN, damage=edited(unchanged)),
    Trial("réécrite par pikepdf, rechiffrée à l'identique", REENCRYPTED, damage=edited(unchanged)),
    Trial("révision réémise telle quelle", SIGNED, damage=reemitted()),
    Trial("révision chiffrée réémise telle quelle", KEPT, damage=reemitted()),
    Trial("révision hybride réémise telle quelle", HYBRID, damage=reemitted()),
    # La fiche
    Trial("fiche qui porte un problème", PLAIN, (Motif.FICHE,), fiche=lambda f: f["problems"].append("sabotage")),
    Trial("fiche d'un refus", PLAIN, (Motif.ISSUE,),
          fiche=lambda f: f.update(outcome="Refused(reasons=[Unreadable])")),
    Trial("fiche au mauvais mode", PLAIN, (Motif.ISSUE,), fiche=lambda f: f.update(mode="incremental")),
    Trial("fiche sans la perte annoncée", "p6--signe-xref-faux--sans-mot-de-passe", (Motif.ISSUE,),
          fiche=lambda f: f.update(consequences=[])),
    Trial("refus de l'oracle, mais une sortie", "chiffre-aes-128--sans-mot-de-passe", (Motif.ISSUE,),
          damage=output_of(PLAIN)),
    Trial("entrée exportée qui n'est pas celle du corpus", PLAIN, (Motif.ENTREE,), damage=input_byte_flipped),
    Trial("annonce sans un objet", "signe-certificat--sans-mot-de-passe", (Motif.ANNONCE,),
          announced=lambda objects: objects[1:]),
    # Une sortie complète
    Trial("syntaxe : positions décalées", PLAIN, (Motif.QPDF,), damage=offsets_shifted),
    Trial("une page de moins", PLAIN, (Motif.PAGES,), damage=edited(last_page_dropped)),
    Trial("deuxième page tournée deux fois", PLAIN, (Motif.ROTATION, Motif.RENDU),
          damage=edited(second_page_turned_again)),
    Trial("clé de plus au catalogue", PLAIN, (Motif.OBJETS,), damage=edited(catalog_page_mode)),
    Trial("/Info retitré", PLAIN, (Motif.INFO, Motif.OBJETS), damage=edited(info_retitled_pdf)),
    Trial("un signet de moins", "signets--sans-mot-de-passe", (Motif.SIGNETS,), damage=edited(last_bookmark_removed)),
    Trial("XMP : autre auteur", "p6--historique--sans-mot-de-passe", (Motif.XMP,), damage=edited(other_xmp_author)),
    Trial("une note récrite", "annotations--sans-mot-de-passe", (Motif.ANNOTATIONS,), damage=edited(note_rewritten)),
    Trial("une page élargie", "tailles-variees--sans-mot-de-passe", (Motif.BOITES, Motif.RENDU),
          damage=edited(first_box_widened)),
    Trial("un champ à une autre valeur", "formulaire--sans-mot-de-passe", (Motif.CHAMPS,),
          damage=edited(field_value_changed)),
    Trial("une destination renommée", PLAIN, (Motif.DESTINATIONS,), damage=edited(destination_renamed)),
    Trial("un carré dessiné", PLAIN, (Motif.RENDU, Motif.OBJETS), damage=edited(square_drawn)),
    Trial("un fond éclairci sous la barre du rendu", PLAIN, (Motif.OBJETS,), absent=(Motif.RENDU,),
          damage=edited(background_lightly_tinted)),
    Trial("l'arbre de structure changé", PLAIN, (Motif.OBJETS,), damage=edited(structure_language_changed)),
    Trial("une annotation perdue", "annotations--sans-mot-de-passe", (Motif.ANNOTATIONS,),
          damage=edited(annotation_lost)),
    Trial("rechiffrement attendu, sortie en clair", REENCRYPTED, (Motif.CHIFFREMENT, Motif.LECTEUR),
          damage=edited(unchanged, in_clear)),
    Trial("clair attendu, sortie chiffrée", PLAIN, (Motif.CHIFFREMENT,), damage=edited(unchanged, encrypted_anyway)),
    Trial("rechiffrée à d'autres droits", REENCRYPTED, (Motif.DROITS,), damage=edited(unchanged, other_rights)),
    Trial("rechiffrée en AES-128", REENCRYPTED, (Motif.METHODE,), damage=edited(unchanged, aes_128)),
    Trial("rechiffrée sous un autre mot de passe", REENCRYPTED, (Motif.MOTS_DE_PASSE,),
          damage=edited(unchanged, other_user_password)),
    Trial("droits d'usage gardés", "limites--droits-usage-ur--sans-mot-de-passe", (Motif.DROITS_USAGE,),
          damage=edited(usage_rights_restored)),
    Trial("complet, mais une révision de plus", PLAIN, (Motif.ANCIENNE,), damage=appended(first_page_again)),
    Trial("une sentinelle gardée", "p6--historique--sans-mot-de-passe", (Motif.SENTINELLE,),
          damage=edited(sentinel_in_info)),
    # Une sortie incrémentale
    Trial("ajout réécrit d'un bloc", SIGNED, (Motif.PREFIXE,), damage=rewritten_whole),
    Trial("un octet de l'entrée changé", SIGNED, (Motif.PREFIXE, Motif.SIGNATURES), damage=original_byte_flipped),
    Trial("deux révisions ajoutées", SIGNED, (Motif.REVISION,), damage=appended(first_page_again)),
    Trial("/Prev à côté", SIGNED, (Motif.REVISION,), damage=reemitted(prev_wrong)),
    Trial("/ID[0] changé", SIGNED, (Motif.REVISION,), damage=reemitted(first_id_changed)),
    Trial("un objet déclaré deux fois", SIGNED, (Motif.REVISION,), damage=lambda spot: spot.output.write_bytes(
        with_objects(spot.output.read_bytes(), declared_twice(spot, spot.output.read_bytes())))),
    Trial("/Info récrit dans la révision", SIGNED, (Motif.REVISION_OBJETS, Motif.INFO),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), info_retitled(spot, spot.output.read_bytes())))),
    Trial("un objet réécrit à l'identique", SIGNED, (Motif.REVISION_OBJETS,),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), info_again(spot, spot.output.read_bytes())))),
    Trial("un objet neuf rattaché à rien", SIGNED, (Motif.REVISION_OBJETS,),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), orphan(spot, spot.output.read_bytes())))),
    Trial("une page récrite avec une clé de plus", SIGNED, (Motif.REVISION_CLES,), damage=reemitted(page_with_key)),
    Trial("une page récrite sans sa rotation", SIGNED, (Motif.IDENTIQUE, Motif.ROTATION),
          damage=reemitted(page_as_before)),
    Trial("une page tournée de travers", SIGNED, (Motif.ROTATION,), damage=reemitted(page_turned_wrong)),
    Trial("la valeur d'une signature changée", SIGNED, (Motif.SIGNATURES,),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), signature_value_flipped(spot, spot.output.read_bytes())))),
    Trial("/P du chiffrement gardé, changé", KEPT, (Motif.METHODE,),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), permissions_widened(spot, spot.output.read_bytes())))),
    Trial("/Encrypt gardé, mais changé", KEPT, (Motif.METHODE,),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), encrypt_annotated(spot, spot.output.read_bytes())))),
    # La seconde table d'un ajout à un fichier hybride : de la structure, un seul flux, et neuf (D-061, E2)
    Trial("deux flux de références dans la révision", HYBRID, (Motif.REVISION,), damage=reemitted(table_stream_again)),
    Trial("flux de références sous le numéro de /Info", HYBRID, (Motif.REVISION,),
          damage=reemitted(table_stream_as_info)),
    # Par un tube
    Trial("par le tube, une autre sortie", "tube:petit", (Motif.TUBE,), damage=tube_retitled),
    Trial("fiche du tube qui porte un problème", "tube:petit", (Motif.FICHE,),
          fiche=lambda f: f["problems"].append("sabotage")),
)

# Le corpus réel (D-061, E2) : le juge voit-il un écart sur des fichiers que personne n'a écrits pour lui ?
REAL_FULL = "reel--word-365-hybride--sans-mot-de-passe"
REAL_SIGNED = "reel--signe-bgbl-2024-1--sans-mot-de-passe"
REAL_KEPT = "reel--iso-32000-chiffre-rc4--sans-mot-de-passe"
REAL_REFUSED = "reel--aes-256-droits-retires--sans-mot-de-passe"

REAL_TRIALS = (
    # Les outils, à vide
    Trial("réel : réécrite par pikepdf, rien de changé", REAL_FULL, damage=edited(unchanged)),
    Trial("réel : révision signée réémise telle quelle", REAL_SIGNED, damage=reemitted()),
    Trial("réel : révision chiffrée réémise telle quelle", REAL_KEPT, damage=reemitted()),
    # La fiche et l'entrée
    Trial("réel : fiche au mauvais mode", REAL_SIGNED, (Motif.ISSUE,), fiche=lambda f: f.update(mode="full")),
    Trial("réel : refus de l'oracle, mais une sortie", REAL_REFUSED, (Motif.ISSUE,), damage=output_of(REAL_FULL)),
    Trial("réel : entrée exportée qui n'est pas le fichier du manifeste", REAL_FULL, (Motif.ENTREE,),
          damage=input_byte_flipped),
    # Une sortie complète
    Trial("réel : une page de moins", REAL_FULL, (Motif.PAGES,), damage=edited(last_page_dropped)),
    Trial("réel : deuxième page tournée deux fois", REAL_FULL, (Motif.ROTATION, Motif.RENDU),
          damage=edited(second_page_turned_again)),
    Trial("réel : clé de plus au catalogue", REAL_FULL, (Motif.OBJETS,), damage=edited(catalog_page_mode)),
    Trial("réel : un carré dessiné", REAL_FULL, (Motif.RENDU, Motif.OBJETS), damage=edited(square_drawn)),
    # Une sortie incrémentale
    Trial("réel : un octet de l'entrée signée changé", REAL_SIGNED, (Motif.PREFIXE, Motif.SIGNATURES),
          damage=original_byte_flipped),
    Trial("réel : la valeur de la signature changée", REAL_SIGNED, (Motif.SIGNATURES,),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), signature_value_flipped(spot, spot.output.read_bytes())))),
    Trial("réel : une page tournée de travers", REAL_SIGNED, (Motif.ROTATION,), damage=reemitted(page_turned_wrong)),
    # En RC4, révision 3, /P entre dans la clé du fichier (ISO 32000-1 §7.6.3.3, algorithme 2) : changé, le mot de
    # passe n'ouvre plus. Une entrée de plus n'y entre pas : le dictionnaire gardé est alors comparé.
    Trial("réel : /P du chiffrement gardé, changé", REAL_KEPT, (Motif.MOTS_DE_PASSE,),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), permissions_widened(spot, spot.output.read_bytes())))),
    Trial("réel : /Encrypt gardé, mais changé", REAL_KEPT, (Motif.METHODE,),
          damage=lambda spot: spot.output.write_bytes(
              with_objects(spot.output.read_bytes(), encrypt_annotated(spot, spot.output.read_bytes())))),
    # Par un tube
    Trial("réel : par le tube, une autre sortie", "tube:reel", (Motif.TUBE,), damage=tube_retitled),
)


# --- Le banc ------------------------------------------------------------------------------------------------------


@dataclass(frozen=True)
class Bench:
    corpus: judge.Corpus
    matrix: Path
    tubes: Path
    fiches: dict[str, dict]
    tube_fiches: dict[str, dict]
    announced: dict[str, list[str]] | None  # nul sans passage de la révision, comme pour le juge
    work: Path

    def run(self, trial: Trial, number: int) -> judge.Report:
        folder = self.work / f"{number:02d}"
        fiche_ = copy.deepcopy(self.tube_fiches[trial.case[5:]] if trial.case.startswith("tube:")
                               else self.fiches[trial.case])
        if trial.case.startswith("tube:"):
            shutil.copytree(self.tubes / trial.case[5:], folder)
            case = self.corpus.cases[self.corpus.families[trial.case[5:]]]
        else:
            shutil.copytree(self.matrix / trial.case, folder)
            case = self.corpus.cases[trial.case]
        if trial.damage:
            trial.damage(Spot(folder, case, self.corpus, self.matrix))
        if trial.fiche:
            trial.fiche(fiche_)
        announced = copy.deepcopy(self.announced)
        if trial.announced:
            announced[case.id] = trial.announced(announced[case.id])
        if trial.case.startswith("tube:"):
            return judge.judge_tube(self.corpus, fiche_, folder, announced, SEED)
        return judge.judge_case(self.corpus, fiche_, folder, announced, SEED)

    def witness_by_qpdf(self, case_id: str, number: int) -> judge.Report:
        folder = self.work / f"qpdf-{number:02d}"
        shutil.copytree(self.matrix / case_id, folder)
        case = self.corpus.cases[case_id]
        rotated_by_qpdf(Spot(folder, case, self.corpus, self.matrix))
        return judge.judge_case(self.corpus, self.fiches[case_id], folder, None, SEED)


# --- Le passage entier : ses cas, ses familles (D-061, E2) ----------------------------------------------------------


@dataclass(frozen=True)
class RunTrial:
    """Un sabotage du passage lui-même, jugé par la seule fonction du juge qui le regarde."""

    name: str
    expected: str
    judged: Callable[[Bench], judge.Report]


def judged_cases(fiches: list[dict], corpus: judge.Corpus) -> judge.Report:
    report = judge.Report()
    judge.check_cases(fiches, corpus, report)
    return report


def judged_families(bench: Bench, fiches: list[dict]) -> judge.Report:
    report = judge.Report()
    judge.check_families(fiches, bench.corpus, judge.part_of(list(bench.fiches.values())), report)
    return report


def case_of_the_other_part(bench: Bench) -> judge.Report:
    """Un cas de l'autre part du corpus, ajouté au passage : un passage ne mêle pas les deux."""
    real = judge.part_of(list(bench.fiches.values()))
    other = next(case for case in bench.corpus.cases.values() if case.real != real)
    return judged_cases([*bench.fiches.values(), {"id": other.id, "input": other.input}], bench.corpus)


def real_input_changed(bench: Bench) -> judge.Report:
    """L'entrée locale de la famille réelle, un octet changé : ce n'est plus le fichier du manifeste."""
    family, fiche = next(iter(bench.tube_fiches.items()))
    case = bench.corpus.cases[bench.corpus.families[family]]
    folder = bench.work / "reel-change"
    folder.mkdir()
    data = bytearray(bench.corpus.input_of(case).read_bytes())
    data[len(data) // 2] ^= 0x01
    (folder / case.input.removeprefix(judge.REAL_PREFIX)).write_bytes(bytes(data))
    corpus = dataclasses.replace(bench.corpus, real_folder=folder)
    return judge.judge_tube(corpus, fiche, bench.tubes / family, bench.announced, SEED)


RUN_TRIALS = (
    RunTrial("passage amputé d'un cas", Motif.FICHE, lambda bench: judged_cases(list(bench.fiches.values())[1:],
                                                                                 bench.corpus)),
    RunTrial("passage qui joue un cas de l'autre corpus", Motif.FICHE, case_of_the_other_part),
    RunTrial("tubes amputés d'une famille", Motif.FICHE,
             lambda bench: judged_families(bench, list(bench.tube_fiches.values())[1:])),
)
REAL_RUN_TRIALS = (
    RunTrial("famille réelle dont l'entrée n'est plus celle du manifeste", Motif.ENTREE, real_input_changed),
)


def verdict(name: str, expected: tuple[str, ...], absent: tuple[str, ...], report: judge.Report) -> bool:
    """Un sabotage vu pour chacun de ses motifs et aucun des absents, ou un témoin qui passe ; écrit, puis rendu."""
    motifs = report.motifs()
    if expected:
        seen = set(expected) <= motifs and not set(absent) & motifs
        never = f", jamais {list(absent)}" if absent else ""
        print(f"{'vu' if seen else 'PAS VU':>9}  {name} : attendu {list(expected)}{never}, dit {sorted(motifs)}")
        return seen
    print(f"{'témoin OK' if not report.problems else 'TÉMOIN EN ÉCHEC'}  {name}")
    for problem in report.problems:
        print(f"           {problem.label} [{problem.motif}] {problem.message[:200]}")
    return not report.problems


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("matrix", type=Path)
    parser.add_argument("--revision", type=Path, help="le passage de la révision : exigé pour le corpus versionné")
    parser.add_argument("--tubes", type=Path, required=True)
    parser.add_argument("--corpus", type=Path, default=Path("corpus"))
    parser.add_argument("--reel", type=Path, default=Path("corpus-reel"), help="le corpus réel téléchargé")
    args = parser.parse_args()
    corpus = judge.Corpus.load(args.corpus, args.reel)
    fiches = {f["id"]: f for f in json.loads((args.matrix / judge.FICHES).read_text(encoding="utf-8"))}
    tube_fiches = {f["family"]: f for f in json.loads((args.tubes / judge.TUBES).read_text(encoding="utf-8"))}
    real = judge.part_of(list(fiches.values()))
    if not real and args.revision is None:
        parser.error("--revision : exigé pour un passage du corpus versionné")
    trials = REAL_TRIALS if real else TRIALS
    run_trials = RUN_TRIALS + (REAL_RUN_TRIALS if real else ())

    whole = judge.check_run(args.matrix, corpus, args.revision, args.tubes, SEED)
    failures = not verdict(f"le passage, tel que l'appareil l'a écrit ({len(whole.problems)} échec(s))", (), (),
                           whole)
    with tempfile.TemporaryDirectory(prefix="juge-pivoter-") as work:
        bench = Bench(corpus, args.matrix, args.tubes, fiches, tube_fiches, judge.read_announced(args.revision),
                      Path(work))
        full = sorted(case.id for case in corpus.of_part(real)[0].values() if case.mode == "full")
        for number, case_id in enumerate(full):
            failures += not verdict(f"{case_id} tournée par qpdf", (), (), bench.witness_by_qpdf(case_id, number))
        for number, trial in enumerate(trials):
            try:
                report = bench.run(trial, number)
            except Exception as error:  # noqa: BLE001 - un outil qui gâte mal est un échec du banc, nommé
                failures += 1
                print(f"OUTIL EN ÉCHEC  {trial.name} ({type(error).__name__} : {error})")
                continue
            failures += not verdict(trial.name, trial.expected, trial.absent, report)
        for trial in run_trials:
            failures += not verdict(trial.name, (trial.expected,), (), trial.judged(bench))
    witnesses = 1 + len(full) + sum(1 for t in trials if not t.expected)
    sabotages = sum(1 for t in trials if t.expected) + len(run_trials)
    print(f"{witnesses} témoins, {sabotages} sabotages : {failures} échec(s) du banc")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
