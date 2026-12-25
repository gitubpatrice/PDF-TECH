"""Écrit le corpus de mesure de Pivoter (D-061, E3.2 et E3.5) : des PDF trop gros pour le dépôt, dans
corpus-mesures/ (ignoré par Git) ; puis leur manifeste, corpus/mesures.json (versionné, asset de l'APK de test).
- Chaque plafond de production lié au tas, atteint exactement, puis dépassé d'un cran.
- Pour les objets, le chiffré et la révision, aussi le quart et la moitié du plafond : leurs besoins en tas se lisent
  sur une droite, un terme fixe et une pente (E3.5).
- Deux fichiers combinés, au plafond de deux plafonds à la fois : les objets et le chiffré, les objets et la révision.
  La marge de deux vaut pour chaque plafond seul ; eux doivent tenir dans le tas entier. Le manifeste les marque
  (`combines`).
Le manifeste donne les plafonds pour lesquels les fichiers sont faits, et pour chacun sa taille, son empreinte, ce qu'il
éprouve, ses faits relus par qpdf, et ses cas au format de l'oracle (tools/make_oracle_pivoter.py, la règle partagée).

Aucun fichier n'est produit par PdfBox : les octets sont écrits ici (une table classique, ou des flux d'objets et un
flux de références), les chiffrés par pikepdf. Chaque fichier est relu par pikepdf avant que le manifeste ne
s'écrive : sa taille, son /Size et l'atteinte de chaque objet depuis /Root, ses pages, son chiffrement, /SigFlags, sa
table. Le compte est celui du moteur :
- les objets : le plus grand de /Size, des entrées en usage et de la somme des /N (`ObjectCount`) ;
- la révision : celle que prévoit `WrittenSize.ofRevision`, plus 32 octets par page tournée (`Rotate`). Le script la
  vise à REVISION_MARGIN près, sous le plafond puis au-dessus ; c'est la paire qui la juge, sur l'appareil ;
- les entrées : la taille du fichier.

Usage :
  python -I -X utf8 tools/make_corpus_mesures.py corpus-mesures corpus
  python -I -X utf8 tools/make_corpus_mesures.py --cas corpus-mesures corpus
  python -I -X utf8 tools/make_corpus_mesures.py --essai <dossier> <dossier du manifeste>
Le dossier des fichiers ne doit pas exister, ou être vide : un corpus se régénère en entier. `--cas` ne récrit que les
cas du manifeste, d'après les faits qu'il garde, quand la règle des cas a changé (un fait de plus) : les fichiers, là
et inchangés, n'ont pas à repartir sur les appareils. Ce que les cas disent de PdfRenderer est relu par PDFium. Les deux chiffrés tirent
au hasard leurs vecteurs d'AES (le R6, aussi ses sels et sa clé) : leur empreinte, et le manifeste, changent à chaque
génération ; les autres fichiers sont identiques d'une génération à l'autre. `--essai` réduit les plafonds, pour
éprouver le générateur en quelques secondes : son manifeste ne passe pas sur l'appareil, qui compare les plafonds à
ceux du moteur.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import itertools
import json
import re
import struct
import sys
import zlib
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

import pikepdf

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
from corpus_passwords import OWNER_PW, USER_PW  # noqa: E402
from make_corpus import Known, read_facts  # noqa: E402
from make_oracle_pivoter import ROTATIONS, cases_of, pdfium_checked  # noqa: E402

MIB = 1024 * 1024
PREFIX = "mesures/"  # le chemin d'un fichier du corpus de mesure dans les cas
MANIFEST = "mesures.json"

# Les plafonds de production de Pivoter (`Limits.ROTATE`, au tas de référence) : la seule copie hors du moteur, que le
# test compare à lui.
PRODUCTION = {
    "INPUT_BYTES": 200 * MIB,
    "ENCRYPTED_INPUT_BYTES": 32 * MIB,
    "OBJECTS": 150_000,
    "PAGES": 10_000,
    "REVISION_BYTES": 24 * MIB,
}
TRIAL = {"INPUT_BYTES": 5 * MIB, "ENCRYPTED_INPUT_BYTES": 2 * MIB, "OBJECTS": 2_000, "PAGES": 250,
         "REVISION_BYTES": MIB}

FAN_OUT = 100  # enfants au plus d'un nœud d'arbre (pages, structure), objets au plus d'un flux d'objets
# La gamme sous un plafond (E3.3, E3.5) : avec lui, elle donne la droite du besoin en tas, son terme fixe et sa pente.
# (suffixe, diviseur du plafond, ce qu'il en dit)
RANGE = (("quart", 4, "au quart"), ("moitie", 2, "à la moitié"))
FORM_PAGES = 50
FIELDS_PER_PAGE = 100
STRING_BYTES = 32_000  # une chaîne en ligne, sous la limite de 32 767 octets des lecteurs (ISO 32000-1, annexe C)
REVISION_MARGIN = 16 * 1024
IMAGE_SIDE = 1024  # une image de 1 Mio : 1024 × 1024 niveaux de gris sur 8 bits, non compressée
PIXELS = bytes(range(256)) * (IMAGE_SIDE * IMAGE_SIDE // 256)

HEADER = b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n"
MEDIA_BOX = b"/MediaBox [0 0 612 792]"
APPEND_ONLY = b"<< /Fields [] /SigFlags 2 >>"  # « ajouts seulement » : la garde impose l'ajout incrémental
HELVETICA = b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"

# Ce que `WrittenSize.ofRevision` compte (ses constantes, relues dans le moteur), et `/Rotate` (`Rotate.ROTATE_BYTES`).
OBJECT_BYTES = 104
DICTIONARY_BYTES = 8
ARRAY_BYTES = 4
SEPARATOR_BYTES = 2
REFERENCE_BYTES = 32
TRAILER_BYTES = 2_048
ROTATE_BYTES = 32
HEX_ID_BYTES = 34  # `<` 32 chiffres `>` : une chaîne de l'identifiant

# Le nom du catalogue qui règle l'octet près d'un chiffré : un nom n'est jamais chiffré, et en fait au plus 127.
PAD_KEY = "/PdfTechBourrage"
PAD_MIDDLE, PAD_MIN, PAD_MAX = 64, 16, 112
AES_BLOCK = 16
TAIL_BYTES = 4096  # la fin d'un fichier, où se lit le trailer d'une table classique


class Mismatch(Exception):
    """Un fichier qui ne tient pas ce qu'il doit : rien ne s'écrit du manifeste."""


@dataclass(frozen=True)
class Built:
    data: bytes
    reached: int | None  # les objets que /Root doit atteindre ; nul : non compté (un chiffré de pikepdf)


@dataclass(frozen=True)
class Spec:
    """Un fichier du corpus : ce qu'il éprouve, comment il se construit, et ce que pikepdf doit y relire."""

    name: str
    proves: str
    build: Callable[[str], Built]
    pages: int
    size: int | None = None  # le /Size attendu : le compte d'objets du moteur
    exact_bytes: int | None = None
    known: Known = Known()
    revision: int | None = None  # le R du chiffrement
    append_only: bool = False
    object_streams: bool = False
    exceeds: str | None = None  # le plafond dépassé d'un cran, un `LimitKind`
    combines: tuple[str, ...] = ()  # les plafonds atteints ensemble, des `LimitKind`


# --- Écrire un PDF ---------------------------------------------------------------------------------------------------

class Objects:
    """Les objets d'un PDF, numérotés de 1 dans l'ordre où on les réserve. Un flux le dit, et n'entre jamais dans un
    flux d'objets."""

    def __init__(self) -> None:
        self.bodies: list[bytes | None] = []
        self.streams: set[int] = set()

    def __len__(self) -> int:
        return len(self.bodies)

    def reserve(self) -> int:
        self.bodies.append(None)
        return len(self.bodies)

    def put(self, number: int, body: bytes, stream: bool = False) -> int:
        self.bodies[number - 1] = body
        if stream:
            self.streams.add(number)
        return number

    def add(self, body: bytes, stream: bool = False) -> int:
        return self.put(self.reserve(), body, stream)

    def body(self, number: int) -> bytes:
        body = self.bodies[number - 1]
        if body is None:
            raise Mismatch(f"objet {number} réservé, jamais écrit")
        return body


def refs(numbers: list[int]) -> bytes:
    return b" ".join(b"%d 0 R" % number for number in numbers)


def stream(dictionary: bytes, data: bytes) -> bytes:
    return b"<< %s /Length %d >>\nstream\n%s\nendstream" % (dictionary, len(data), data)


def identifier(name: str) -> bytes:
    digest = hashlib.sha256(name.encode()).hexdigest()[:32].encode()
    return b"/ID [<%s> <%s>]" % (digest, digest)


def indirect(number: int, body: bytes) -> bytes:
    return b"%d 0 obj\n%s\nendobj\n" % (number, body)


def classic(objects: Objects, name: str) -> bytes:
    """Une table classique : chaque objet écrit à part."""
    out = bytearray(HEADER)
    offsets = []
    for number in range(1, len(objects) + 1):
        offsets.append(len(out))
        out += indirect(number, objects.body(number))
    start, size = len(out), len(objects) + 1
    out += b"xref\n0 %d\n0000000000 65535 f \n" % size
    out += b"".join(b"%010d 00000 n \n" % offset for offset in offsets)
    out += b"trailer\n<< /Size %d /Root 1 0 R %s >>\nstartxref\n%d\n%%%%EOF\n" % (size, identifier(name), start)
    return bytes(out)


def with_object_streams(objects: Objects, name: str) -> bytes:
    """Des flux d'objets de FAN_OUT objets au plus, compressés, puis un flux de références : comme qpdf les écrit."""
    members = [number for number in range(1, len(objects) + 1) if number not in objects.streams]
    chunks = [members[start:start + FAN_OUT] for start in range(0, len(members), FAN_OUT)]
    first_stream = len(objects) + 1
    xref = first_stream + len(chunks)
    size = xref + 1
    out = bytearray(HEADER)
    entries = {0: (0, 0, 65535)}
    for number in sorted(objects.streams):
        entries[number] = (1, len(out), 0)
        out += indirect(number, objects.body(number))
    for index, chunk in enumerate(chunks):
        bodies = [objects.body(number) for number in chunk]
        positions = list(itertools.accumulate((len(body) + 1 for body in bodies[:-1]), initial=0))
        head = b" ".join(b"%d %d" % pair for pair in zip(chunk, positions, strict=True)) + b"\n"
        data = zlib.compress(head + b"\n".join(bodies) + b"\n", 6)
        entries[first_stream + index] = (1, len(out), 0)
        out += indirect(first_stream + index, stream(
            b"/Type /ObjStm /N %d /First %d /Filter /FlateDecode" % (len(chunk), len(head)), data))
        entries.update({number: (2, first_stream + index, position) for position, number in enumerate(chunk)})
    entries[xref] = (1, len(out), 0)
    rows = b"".join(struct.pack(">BIH", *entries[number]) for number in range(size))
    out += indirect(xref, stream(
        b"/Type /XRef /Size %d /W [1 4 2] /Root 1 0 R %s /Filter /FlateDecode" % (size, identifier(name)),
        zlib.compress(rows, 6)))
    out += b"startxref\n%d\n%%%%EOF\n" % entries[xref][1]
    return bytes(out)


def subtree_sizes(count: int) -> list[int]:
    """Les pages de chaque enfant d'un nœud qui en porte [count] : des sous-arbres pleins, le dernier ce qui reste ;
    une page seule est une feuille."""
    capacity = 1
    while capacity * FAN_OUT < count:
        capacity *= FAN_OUT
    return [min(capacity, count - start) for start in range(0, count, capacity)]


PageMaker = Callable[[int, int], bytes]  # (numéro de la page, numéro de son parent) → son dictionnaire


def page_tree(objects: Objects, node: int, parent: int | None, count: int, page: PageMaker) -> None:
    """Le nœud [node] de l'arbre des pages, qui en porte [count], dans l'ordre des pages."""
    kids = []
    for size in subtree_sizes(count):
        kid = objects.reserve()
        if size == 1:
            objects.put(kid, page(kid, node))
        else:
            page_tree(objects, kid, node, size, page)
        kids.append(kid)
    up = b"" if parent is None else b" /Parent %d 0 R" % parent
    objects.put(node, b"<< /Type /Pages%s /Kids [%s] /Count %d >>" % (up, refs(kids), count))


def blank_page(_: int, parent: int) -> bytes:
    return b"<< /Type /Page /Parent %d 0 R %s >>" % (parent, MEDIA_BOX)


def struct_tree(objects: Objects, root: int, elements: int) -> None:
    """Un arbre de structure balisée de [elements] éléments sous [root], FAN_OUT enfants au plus par nœud : chaque
    élément est atteint par /Root, comme dans un vrai PDF balisé."""
    numbers = [objects.reserve() for _ in range(elements)]
    for index, number in enumerate(numbers):
        parent = root if index < FAN_OUT else numbers[(index - FAN_OUT) // FAN_OUT]
        children = numbers[FAN_OUT * (index + 1):FAN_OUT * (index + 2)]
        kids = b" /K [%s]" % refs(children) if children else b""
        objects.put(number, b"<< /S /Span /P %d 0 R%s >>" % (parent, kids))
    objects.put(root, b"<< /Type /StructTreeRoot /K [%s] >>" % refs(numbers[:FAN_OUT]))


# --- Les fichiers ----------------------------------------------------------------------------------------------------

def many_objects(size: int, *, streams: bool, append_only: bool,
                 strings: list[int] | None = None) -> Callable[[str], Built]:
    """/Size [size] : size − 1 objets, tous atteints par /Root (un arbre de structure). En flux d'objets, les flux
    d'objets et le flux de références en font partie. Une page blanche, ou une page par chaîne de [strings]."""
    def build(name: str) -> Built:
        objects = Objects()
        catalog, pages, tree = objects.reserve(), objects.reserve(), objects.reserve()
        form = b" /AcroForm %d 0 R" % objects.add(APPEND_ONLY) if append_only else b""
        if strings is None:
            page_tree(objects, pages, None, 1, blank_page)
        else:
            page_tree(objects, pages, None, len(strings), string_pages(strings))
        objects.put(catalog, b"<< /Type /Catalog /Pages %d 0 R /StructTreeRoot %d 0 R /MarkInfo << /Marked true >>%s >>"
                    % (pages, tree, form))
        numbered = size - 1
        if streams:  # les membres, par FAN_OUT dans leurs flux, puis le flux de références
            numbered -= -(-(numbered - 1) // (FAN_OUT + 1)) + 1
        struct_tree(objects, tree, numbered - len(objects))
        data = with_object_streams(objects, name) if streams else classic(objects, name)
        return Built(data, reached=len(objects))
    return build


def pages_only(count: int) -> Callable[[str], Built]:
    def build(name: str) -> Built:
        objects = Objects()
        catalog, pages = objects.reserve(), objects.reserve()
        page_tree(objects, pages, None, count, blank_page)
        objects.put(catalog, b"<< /Type /Catalog /Pages %d 0 R >>" % pages)
        return Built(classic(objects, name), reached=len(objects))
    return build


def page_revision_bytes(string_bytes: int) -> int:
    """Ce que `WrittenSize.ofRevision` compte d'une page de [revision_pages] : son objet, son dictionnaire, sa
    chaîne ; plus `/Rotate`."""
    media_box = ARRAY_BYTES + sum(len(number) + SEPARATOR_BYTES for number in (b"0", b"0", b"612", b"792"))
    entries = ((b"/Type", len(b"/Page")), (b"/Parent", REFERENCE_BYTES), (b"/MediaBox", media_box),
               (b"/PdfTechMesure", string_bytes + 2))
    dictionary = DICTIONARY_BYTES + sum(len(key) + SEPARATOR_BYTES + value for key, value in entries)
    return OBJECT_BYTES + dictionary + ROTATE_BYTES


def revision_table_bytes() -> int:
    """La table et le trailer de la révision : `/Size`, `/Root`, `/ID` (deux chaînes en hexadécimal), sa marge."""
    entries = ((b"/Size", len(b"9999999")), (b"/Root", REFERENCE_BYTES),
               (b"/ID", ARRAY_BYTES + 2 * (HEX_ID_BYTES + SEPARATOR_BYTES)))
    trailer = DICTIONARY_BYTES + sum(len(key) + SEPARATOR_BYTES + value for key, value in entries)
    return trailer + TRAILER_BYTES + OBJECT_BYTES


def revision_strings(revision: int) -> list[int]:
    """Les longueurs des chaînes des pages, pour une révision prévue de [revision] octets."""
    remaining = revision - revision_table_bytes()
    full = page_revision_bytes(STRING_BYTES)
    count = -(-remaining // full)
    last = remaining - (count - 1) * full - page_revision_bytes(0)
    return [STRING_BYTES] * (count - 1) + ([last] if last > 0 else [])


def string_pages(lengths: list[int]) -> PageMaker:
    """Des pages aux chaînes en ligne de [lengths] octets, une par page, dans l'ordre des pages."""
    strings = iter(lengths)
    return lambda _, parent: (
        b"<< /Type /Page /Parent %d 0 R %s /PdfTechMesure (%s) >>" % (parent, MEDIA_BOX, b"A" * next(strings)))


def revision_pages(revision: int) -> Callable[[str], Built]:
    """Des pages aux chaînes en ligne de STRING_BYTES octets, « ajouts seulement » : leur révision vaut [revision]."""
    lengths = revision_strings(revision)

    def build(name: str) -> Built:
        objects = Objects()
        catalog, pages, form = objects.reserve(), objects.reserve(), objects.reserve()
        objects.put(form, APPEND_ONLY)
        page_tree(objects, pages, None, len(lengths), string_pages(lengths))
        objects.put(catalog, b"<< /Type /Catalog /Pages %d 0 R /AcroForm %d 0 R >>" % (pages, form))
        return Built(classic(objects, name), reached=len(objects))
    return build


def form_fields(pages_count: int) -> Callable[[str], Built]:
    """[pages_count] pages de FIELDS_PER_PAGE champs texte, chacun avec son apparence, un petit flux compressé."""
    def build(name: str) -> Built:
        objects = Objects()
        catalog, pages, form = objects.reserve(), objects.reserve(), objects.reserve()
        font = objects.add(HELVETICA)
        fields: list[int] = []

        def page(number: int, parent: int) -> bytes:
            widgets = []
            for slot in range(FIELDS_PER_PAGE):
                index = len(fields) + 1
                x, y = 30 + slot % 5 * 112, 740 - slot // 5 * 36
                appearance = objects.add(stream(
                    b"/Type /XObject /Subtype /Form /BBox [0 0 100 20] /Resources << /Font << /Helv %d 0 R >> >> "
                    b"/Filter /FlateDecode" % font,
                    zlib.compress(b"/Tx BMC q BT /Helv 10 Tf 0 g 2 6 Td (valeur %d) Tj ET Q EMC" % index, 6),
                ), stream=True)
                field = objects.add(
                    b"<< /Type /Annot /Subtype /Widget /FT /Tx /T (champ-%05d) /V (valeur %d) /DA (/Helv 10 Tf 0 g) "
                    b"/F 4 /Rect [%d %d %d %d] /P %d 0 R /AP << /N %d 0 R >> >>"
                    % (index, index, x, y, x + 100, y + 20, number, appearance))
                widgets.append(field)
                fields.append(field)
            return b"<< /Type /Page /Parent %d 0 R %s /Annots [%s] >>" % (parent, MEDIA_BOX, refs(widgets))

        page_tree(objects, pages, None, pages_count, page)
        objects.put(form, b"<< /Fields [%s] /DA (/Helv 0 Tf 0 g) /DR << /Font << /Helv %d 0 R >> >> >>"
                    % (refs(fields), font))
        objects.put(catalog, b"<< /Type /Catalog /Pages %d 0 R /AcroForm %d 0 R >>" % (pages, form))
        return Built(classic(objects, name), reached=len(objects))
    return build


def large_input(target: int) -> Callable[[str], Built]:
    """[target] octets exactement : des pages portant chacune une image de 1 Mio, et un flux de bourrage, atteint par
    le catalogue, qui règle l'octet près."""
    def once(name: str, filler: int) -> Built:
        objects = Objects()
        catalog, pages = objects.reserve(), objects.reserve()
        padding = objects.add(stream(b"", b"\0" * filler), stream=True)

        def page(_: int, parent: int) -> bytes:
            image = objects.add(stream(
                b"/Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceGray /BitsPerComponent 8"
                % (IMAGE_SIDE, IMAGE_SIDE), PIXELS), stream=True)
            content = objects.add(stream(b"", b"q 612 0 0 792 0 0 cm /Im0 Do Q"), stream=True)
            return (b"<< /Type /Page /Parent %d 0 R %s /Resources << /XObject << /Im0 %d 0 R >> >> /Contents %d 0 R >>"
                    % (parent, MEDIA_BOX, image, content))

        page_tree(objects, pages, None, target // MIB - 1, page)
        objects.put(catalog, b"<< /Type /Catalog /Pages %d 0 R /PdfTechBourrage %d 0 R >>" % (pages, padding))
        return Built(classic(objects, name), reached=len(objects))

    def build(name: str) -> Built:
        filler = 0
        for _ in range(8):
            built = once(name, filler)
            missing = target - len(built.data)
            if missing == 0:
                return built
            filler += missing
            if filler < 0:
                raise Mismatch(f"{target} octets : moins que ce qui est fixe")
        raise Mismatch(f"entrée de {target} octets exactement : introuvable")
    return build


def pikepdf_struct_tree(pdf: pikepdf.Pdf, elements: int) -> None:
    """L'arbre de structure de struct_tree, fait par pikepdf : [elements] éléments, FAN_OUT enfants au plus par
    nœud, tous atteints par /Root."""
    root = pdf.make_indirect(pikepdf.Dictionary(Type=pikepdf.Name.StructTreeRoot))
    numbers = [pdf.make_indirect(pikepdf.Dictionary(S=pikepdf.Name.Span)) for _ in range(elements)]
    for index, element in enumerate(numbers):
        element.P = root if index < FAN_OUT else numbers[(index - FAN_OUT) // FAN_OUT]
        children = numbers[FAN_OUT * (index + 1):FAN_OUT * (index + 2)]
        if children:
            element.K = pikepdf.Array(children)
    root.K = pikepdf.Array(numbers[:FAN_OUT])
    pdf.Root.StructTreeRoot = root
    pdf.Root.MarkInfo = pikepdf.Dictionary(Marked=True)


def trailer_size(data: bytes) -> int:
    """Le /Size du trailer d'une table classique, en clair même dans un chiffré."""
    sizes = re.findall(rb"/Size (\d+)", data[-TAIL_BYTES:])
    if len(sizes) != 1:
        raise Mismatch(f"{len(sizes)} /Size dans le trailer")
    return int(sizes[0])


def encrypted(target: int, encryption: pikepdf.Encryption, size: int | None = None) -> Callable[[str], Built]:
    """[target] octets exactement, chiffrés par pikepdf : une page au gros contenu. Le contenu règle la taille par blocs
    d'AES, un nom du catalogue, qu'aucun chiffrement ne touche, l'octet près. Avec [size], le /Size aussi : un arbre de
    structure, atteint par le catalogue, fait le compte."""
    def once(content: int, pad: int, elements: int) -> Built:
        pdf = pikepdf.new()
        pdf.add_blank_page(page_size=(612, 792))
        pdf.pages[0].obj.Contents = pdf.make_stream(b"q Q\n" * (content // 4) + b" " * (content % 4))
        if elements:
            pikepdf_struct_tree(pdf, elements)
        pdf.Root[PAD_KEY] = pikepdf.Name("/" + "A" * pad)
        out = io.BytesIO()
        pdf.save(out, encryption=encryption, compress_streams=False, static_id=True,
                 object_stream_mode=pikepdf.ObjectStreamMode.disable)
        return Built(out.getvalue(), reached=None)

    def build(_: str) -> Built:
        content, pad, elements = target - 4096, PAD_MIDDLE, 0 if size is None else size
        for _ in range(12):
            built = once(content, pad, elements)
            if size is not None and (found := trailer_size(built.data)) != size:
                elements += size - found
                continue
            missing = target - len(built.data)
            if missing == 0:
                return built
            pad += missing
            if not PAD_MIN <= pad <= PAD_MAX:
                shift = (pad - PAD_MIDDLE) // AES_BLOCK * AES_BLOCK
                content, pad = content + shift, pad - shift
        raise Mismatch(f"chiffré de {target} octets exactement" + ("" if size is None else f", /Size {size}") +
                       " : introuvable")
    return build


def object_forms(size: int, suffix: str, proves: str) -> list[Spec]:
    """/Size [size] dans chacune des quatre formes : table classique ou flux d'objets, enregistré en complet ou par
    ajout."""
    forms = []
    for streams, (table, table_name) in zip((False, True), (("table", "table classique"), ("flux", "flux d'objets"))):
        for append_only, (save, save_name) in zip((False, True), (("complet", "en complet"), ("ajouts", "par ajout"))):
            forms.append(Spec(f"objets-{table}-{save}{suffix}.pdf", f"{proves}, {table_name}, enregistré {save_name}",
                              many_objects(size, streams=streams, append_only=append_only), 1, size=size,
                              object_streams=streams, append_only=append_only))
    return forms


def specs(ceilings: dict[str, int], form_pages: int) -> list[Spec]:
    objects, pages = ceilings["OBJECTS"], ceilings["PAGES"]
    revision, encrypted_bytes, input_bytes = (ceilings[kind] for kind in
                                              ("REVISION_BYTES", "ENCRYPTED_INPUT_BYTES", "INPUT_BYTES"))
    r4 = Known(user=USER_PW, owner=OWNER_PW)
    r6 = Known(user="", owner="")
    r4_encryption = pikepdf.Encryption(owner=OWNER_PW, user=USER_PW, R=4, aes=True)
    in_range = [spec for name, divisor, label in RANGE for spec in (
        *object_forms(objects // divisor, f"-{name}", f"{label} du plafond des objets"),
        Spec(f"chiffre-r4-{name}.pdf", f"un chiffré R4 (AES-128) {label} de son plafond",
             encrypted(encrypted_bytes // divisor, r4_encryption), 1, exact_bytes=encrypted_bytes // divisor, known=r4,
             revision=4),
        Spec(f"revision-{name}.pdf", f"une révision prévue {label} de son plafond", revision_pages(revision // divisor),
             len(revision_strings(revision // divisor)), append_only=True),
    )]
    combined_strings = revision_strings(revision - REVISION_MARGIN)
    combined = [
        Spec("objets-chiffre.pdf", "les plafonds des objets et du chiffré à la fois : un R4 rechiffré en complet",
             encrypted(encrypted_bytes, r4_encryption, size=objects), 1, size=objects, exact_bytes=encrypted_bytes,
             known=r4, revision=4, combines=("OBJECTS", "ENCRYPTED_INPUT_BYTES")),
        Spec("objets-revision.pdf", "les plafonds des objets et de la révision à la fois : en flux d'objets, par ajout",
             many_objects(objects, streams=True, append_only=True, strings=combined_strings), len(combined_strings),
             size=objects, object_streams=True, append_only=True, combines=("OBJECTS", "REVISION_BYTES")),
    ]
    return [
        *object_forms(objects, "", "le plafond des objets"),
        *in_range,
        *combined,
        Spec("objets-plus-1.pdf", "un objet de plus que le plafond",
             many_objects(objects + 1, streams=False, append_only=False), 1, size=objects + 1, exceeds="OBJECTS"),
        Spec("pages.pdf", "le plafond des pages", pages_only(pages), pages),
        Spec("pages-plus-1.pdf", "une page de plus que le plafond", pages_only(pages + 1), pages + 1,
             exceeds="PAGES"),
        Spec("revision-sous.pdf", "une révision prévue juste sous son plafond",
             revision_pages(revision - REVISION_MARGIN), len(revision_strings(revision - REVISION_MARGIN)),
             append_only=True),
        Spec("revision-dessus.pdf", "une révision prévue juste au-dessus de son plafond",
             revision_pages(revision + REVISION_MARGIN), len(revision_strings(revision + REVISION_MARGIN)),
             append_only=True, exceeds="REVISION_BYTES"),
        Spec("chiffre-r4.pdf", "un chiffré R4 (AES-128) au plafond, rechiffré en complet par son propriétaire",
             encrypted(encrypted_bytes, r4_encryption), 1, exact_bytes=encrypted_bytes, known=r4, revision=4),
        Spec("chiffre-r6.pdf", "un chiffré R6 au plafond, aux deux mots de passe vides : ouvert en propriétaire",
             encrypted(encrypted_bytes, pikepdf.Encryption(owner="", user="", R=6)), 1,
             exact_bytes=encrypted_bytes, known=r6, revision=6),
        Spec("chiffre-r4-plus-1.pdf", "un chiffré d'un octet de plus que son plafond",
             encrypted(encrypted_bytes + 1, r4_encryption), 1, exact_bytes=encrypted_bytes + 1, known=r4, revision=4,
             exceeds="ENCRYPTED_INPUT_BYTES"),
        Spec("entree.pdf", "une entrée au plafond : des images de 1 Mio", large_input(input_bytes),
             input_bytes // MIB - 1, exact_bytes=input_bytes),
        Spec("entree-plus-1.pdf", "une entrée d'un octet de plus que son plafond", large_input(input_bytes + 1),
             input_bytes // MIB - 1, exact_bytes=input_bytes + 1, exceeds="INPUT_BYTES"),
        Spec("formulaire.pdf", "un formulaire aux milliers d'apparences : le terme par flux de la mémoire de travail",
             form_fields(form_pages), form_pages),
    ]


# --- Relire, puis le manifeste ---------------------------------------------------------------------------------------

def reached(pdf: pikepdf.Pdf) -> int:
    """Les objets indirects que /Root atteint, chacun une fois."""
    seen: set[tuple[int, int]] = set()
    pending: list[pikepdf.Object] = [pdf.Root]
    while pending:
        item = pending.pop()
        if not isinstance(item, pikepdf.Object):  # un nombre ou un booléen, que pikepdf rend en Python
            continue
        if item.is_indirect:
            if item.objgen in seen:
                continue
            seen.add(item.objgen)
        if isinstance(item, (pikepdf.Dictionary, pikepdf.Stream)):
            pending.extend(item.values())
        elif isinstance(item, pikepdf.Array):
            pending.extend(item)
    return len(seen)


def problems_of(path: Path, built: Built, spec: Spec) -> list[str]:
    """Ce que pikepdf relit de [path] qui contredit [spec]."""
    data, found = built.data, []
    if spec.exact_bytes is not None and len(data) != spec.exact_bytes:
        found.append(f"{len(data)} octets au lieu de {spec.exact_bytes}")
    if (b"/ObjStm" in data) != spec.object_streams:
        found.append("flux d'objets " + ("absents" if spec.object_streams else "présents"))
    with pikepdf.open(path, password=spec.known.owner or "") as pdf:
        if spec.size is not None and int(pdf.trailer.Size) != spec.size:
            found.append(f"/Size {int(pdf.trailer.Size)} au lieu de {spec.size}")
        if built.reached is not None and (count := reached(pdf)) != built.reached:
            found.append(f"{count} objets atteints par /Root sur {built.reached}")
        if len(pdf.pages) != spec.pages:
            found.append(f"{len(pdf.pages)} pages au lieu de {spec.pages}")
        if pdf.is_encrypted != (spec.revision is not None):
            found.append("chiffré" if pdf.is_encrypted else "en clair")
        elif spec.revision is not None and (pdf.encryption.R != spec.revision or not pdf.owner_password_matched):
            found.append(f"R{pdf.encryption.R}, propriétaire {'reconnu' if pdf.owner_password_matched else 'refusé'}")
        form = pdf.Root.get("/AcroForm")
        if (form is not None and bool(int(form.get("/SigFlags", 0)) & 2)) != spec.append_only:
            found.append("« ajouts seulement » " + ("absent" if spec.append_only else "présent"))
    return found


def cases_for(name: str, facts: dict, spec: Spec, ceilings: dict[str, int]) -> list[dict]:
    """Les cas du fichier, par la règle partagée ; un cran au-dessus, le seul refus de son plafond, pour toute
    ouverture : la passe d'avant PdfBox juge la taille et la structure avant tout mot de passe."""
    cases = cases_of(name, facts)
    if spec.exceeds is None:
        return cases
    refusal = {"mode": "refused",
               "reasons": [{"reason": "too_large", "limit": spec.exceeds, "ceiling": ceilings[spec.exceeds]}]}
    for case in cases:
        case.update(expected=refusal, pages=None, why=spec.proves)
        case["pdfium"]["output"] = False
    return cases


def generated(folder: Path, asked: list[Spec]) -> dict[str, dict]:
    """Écrit chaque fichier demandé dans [folder], vide, le relit, et rend son entrée du manifeste."""
    if folder.exists() and any(folder.iterdir()):
        raise SystemExit(f"{folder} n'est pas vide : un corpus se régénère en entier")
    folder.mkdir(parents=True, exist_ok=True)
    files: dict[str, dict] = {}
    for spec in asked:
        built = spec.build(spec.name)
        path = folder / spec.name
        path.write_bytes(built.data)
        problems = problems_of(path, built, spec)
        facts, found = read_facts(path, spec.known)
        if problems + found:
            raise Mismatch(f"{spec.name} : {'; '.join(problems + found)}")
        name = PREFIX + spec.name
        files[name] = {"bytes": len(built.data), "sha256": hashlib.sha256(built.data).hexdigest(),
                       "proves": spec.proves, "facts": facts}
        if spec.combines:
            files[name]["combines"] = list(spec.combines)
        print(f"{spec.name} : {len(built.data):_} octets, {spec.pages} pages".replace("_", " "))
    return files


def kept(folder: Path, corpus: Path, asked: list[Spec], ceilings: dict[str, int]) -> dict[str, dict]:
    """Les entrées du manifeste, si ses plafonds et ses fichiers sont ceux demandés, chacun dans [folder] tel quel."""
    manifest = json.loads((corpus / MANIFEST).read_text(encoding="utf-8"))
    files = manifest["files"]
    if manifest["ceilings"] != ceilings or list(files) != [PREFIX + spec.name for spec in asked]:
        raise SystemExit(f"{MANIFEST} : d'autres plafonds ou d'autres fichiers ; régénérer le corpus")
    for name, entry in files.items():
        data = (folder / name.removeprefix(PREFIX)).read_bytes()
        if hashlib.sha256(data).hexdigest() != entry["sha256"]:
            raise SystemExit(f"{name} : un autre fichier que celui du manifeste")
    return files


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("files", type=Path)
    parser.add_argument("corpus", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--essai", action="store_true", help="plafonds réduits, pour éprouver le générateur")
    mode.add_argument("--cas", action="store_true", help="les cas seuls, des fichiers gardés")
    arguments = parser.parse_args()
    ceilings, form_pages = (TRIAL, 2) if arguments.essai else (PRODUCTION, FORM_PAGES)
    asked = specs(ceilings, form_pages)
    if arguments.cas:
        files = kept(arguments.files, arguments.corpus, asked, ceilings)
    else:
        files = generated(arguments.files, asked)
    cases: list[dict] = []
    for spec in asked:
        name = PREFIX + spec.name
        cases += cases_for(name, files[name]["facts"], spec, ceilings)
    pdfium_checked([case | {"input": case["input"].removeprefix(PREFIX)} for case in cases], arguments.files)
    for index, case in enumerate(cases):
        case["rotation"] = ROTATIONS[index % len(ROTATIONS)]
    manifest = {
        "about": ("Corpus de mesure de Pivoter (D-061, E3.2 et E3.5), écrit par tools/make_corpus_mesures.py : des "
                  "PDF trop gros pour le dépôt (corpus-mesures/, poussé par adb), au plafond de production ou un cran "
                  "au-dessus, au quart et à la moitié de trois d'entre eux, et deux au plafond de deux à la fois "
                  "(combines) ; leurs faits relus par qpdf, leurs cas au format de l'oracle."),
        "ceilings": ceilings,
        "files": files,
        "cases": cases,
    }
    # LF partout, comme le veut .gitattributes (sous Windows, write_text écrirait CRLF).
    (arguments.corpus / MANIFEST).write_text(json.dumps(manifest, ensure_ascii=False, indent=1) + "\n",
                                             encoding="utf-8", newline="\n")
    print(f"{MANIFEST} : {len(files)} fichiers, {len(cases)} cas")
    return 0


if __name__ == "__main__":
    sys.exit(main())
