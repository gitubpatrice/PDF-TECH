"""Les sections de références d'un PDF, lues dans ses octets, sans bibliothèque PDF : la chaîne des révisions, et les
objets que chaque section déclare. Pour le juge de Pivoter (tools/check_pivoter.py) et ses sabotages
(tools/sabotage_juge_pivoter.py), qui doivent voir une révision telle qu'elle est écrite, là où qpdf la fondrait
dans le document.

Repris du prototype (`pdf_tech_kotlin_proto/tools/check_p6.py`, « Révisions, lues dans les octets », P6), sans
changement de règle ; s'y ajoute la table hybride (`/XRefStm`), que le corpus du prototype n'avait pas (D-061, E2).
"""
from __future__ import annotations

import re
import zlib
from dataclasses import dataclass


class StructureError(Exception):
    pass


@dataclass(frozen=True)
class Section:
    offset: int
    prev: int | None
    objects: list[tuple[int, int]]  # (numéro, génération) des objets en usage qu'elle déclare, doublons compris
    # Les flux de références qui la portent ou qu'elle déclare : de la structure, pas du contenu.
    tables: frozenset[tuple[int, int]] = frozenset()


STARTXREF = re.compile(rb"startxref\s+(\d+)")
OBJECT_HEADER = re.compile(rb"(\d+)\s+(\d+)\s+obj\b")
SUBSECTION = re.compile(rb"\s*(\d+)\s+(\d+)\s*?[\r\n]")
TABLE_ENTRY = re.compile(rb"\s*(\d{10})\s+(\d{5})\s+([nf])")
TRAILER = re.compile(rb"\s*trailer\b")
PREV = re.compile(rb"/Prev\s+(\d+)\b(?!\s+\d+\s+R)")
XREF_STM = re.compile(rb"/XRefStm\s+(\d+)\b(?!\s+\d+\s+R)")
DIRECT_LENGTH = re.compile(rb"/Length\s+(\d+)\b(?!\s+\d+\s+R)")
TABLE_KEYWORD = re.compile(rb"(?<![A-Za-z])xref\s")  # le mot-clé d'une table, pas la fin de « startxref »
MAX_SECTIONS = 1000


def last_startxref(data: bytes) -> int:
    found = list(STARTXREF.finditer(data))
    if not found:
        raise StructureError("aucun startxref")
    return int(found[-1].group(1))


def startxref_repaired(data: bytes) -> bytes | None:
    """Une entrée dont le dernier startxref ne désigne aucune section, remis sur la dernière table `xref` de ses
    octets ; None s'il n'y a rien à reprendre. Sans cela, qpdf reconstruit les références, et dans un fichier chiffré
    il lit alors le catalogue avant d'avoir la clé : ses chaînes restent chiffrées (vu en P6 sur `chiffre-xref-faux`).
    La référence du juge serait fausse, et une sortie juste refusée."""
    found = list(STARTXREF.finditer(data))
    tables = list(TABLE_KEYWORD.finditer(data))
    if not found or not tables:
        return None
    try:
        read_section(data, int(found[-1].group(1)))
        return None
    except StructureError:
        number = found[-1].span(1)
        return data[:number[0]] + str(tables[-1].start()).encode() + data[number[1]:]


def sections(data: bytes) -> list[Section]:
    """Les sections de références, de la dernière à la première : le dernier startxref, puis chaque /Prev."""
    offset: int | None = last_startxref(data)
    found: list[Section] = []
    while offset is not None:
        if any(s.offset == offset for s in found) or len(found) >= MAX_SECTIONS:
            raise StructureError(f"/Prev boucle vers l'octet {offset}")
        found.append(read_section(data, offset))
        offset = found[-1].prev
    return found


def read_section(data: bytes, offset: int) -> Section:
    if data[offset:offset + 4] == b"xref":
        return read_table(data, offset)
    header = OBJECT_HEADER.match(data, offset)
    if header:
        return read_stream(data, offset, header)
    raise StructureError(f"ni table ni flux de références à l'octet {offset}")


def read_table(data: bytes, offset: int) -> Section:
    """Une table classique ; hybride (ISO 32000-1 §7.5.8.4), elle déclare aussi les objets de la table en flux que
    désigne son `/XRefStm`. Un flux de références qu'elle déclare est de la structure : PdfBox en écrit un dans chaque
    ajout à un fichier hybride, que la table déclare sans que `/XRefStm` le désigne (D-061, E2)."""
    position, objects, tables = offset + 4, [], set()
    while not TRAILER.match(data, position):
        sub = SUBSECTION.match(data, position)
        if sub is None:
            raise StructureError(f"sous-section illisible à l'octet {position}")
        position = sub.end()
        first, count = int(sub.group(1)), int(sub.group(2))
        for number in range(first, first + count):
            entry = TABLE_ENTRY.match(data, position)
            if entry is None:
                raise StructureError(f"entrée {number} illisible à l'octet {position}")
            position = entry.end()
            if entry.group(3) == b"n":
                objects.append((number, int(entry.group(2))))
                if is_xref_stream(data, int(entry.group(1))):
                    tables.add(objects[-1])
    trailer = data[position:data.find(b"startxref", position)]
    prev = PREV.search(trailer)
    hybrid = XREF_STM.search(trailer)
    if hybrid:
        stream_offset = int(hybrid.group(1))
        header = OBJECT_HEADER.match(data, stream_offset)
        if header is None:
            raise StructureError(f"/XRefStm désigne l'octet {stream_offset}, où ne commence aucun objet")
        stream = read_stream(data, stream_offset, header)
        objects += stream.objects
        tables |= stream.tables
    return Section(offset, int(prev.group(1)) if prev else None, objects, frozenset(tables))


def is_xref_stream(data: bytes, offset: int) -> bool:
    """L'objet qui commence à [offset] est un flux `/Type /XRef`."""
    header = OBJECT_HEADER.match(data, offset)
    if header is None:
        return False
    end = data.find(b"endobj", header.end())
    start = data.find(b"stream", header.end(), end if end != -1 else len(data))
    return start != -1 and re.search(rb"/Type\s*/XRef\b", data[header.end():start]) is not None


def read_stream(data: bytes, offset: int, header: re.Match) -> Section:
    """Un flux /Type /XRef : son dictionnaire lu par expressions, ses octets décodés (Flate, prédicteur PNG)."""
    start = data.find(b"stream", header.end())
    head = data[header.end():start]
    if not re.search(rb"/Type\s*/XRef\b", head):
        raise StructureError(f"l'objet à l'octet {offset} n'est pas un flux de références")
    widths = [int(w) for w in re.search(rb"/W\s*\[([^\]]*)\]", head).group(1).split()]
    size = int(re.search(rb"/Size\s+(\d+)", head).group(1))
    index_match = re.search(rb"/Index\s*\[([^\]]*)\]", head)
    index = [int(v) for v in index_match.group(1).split()] if index_match else [0, size]
    length = DIRECT_LENGTH.search(head)
    if length is None:
        raise StructureError(f"flux de références à l'octet {offset} sans /Length direct")
    begin = start + len(b"stream") + (2 if data[start + 6:start + 8] == b"\r\n" else 1)
    raw = data[begin:begin + int(length.group(1))]
    if re.search(rb"/Filter\s*/FlateDecode", head):
        raw = zlib.decompress(raw)
    declared = re.search(rb"/Columns\s+(\d+)", head)
    columns = int(declared.group(1)) if declared else sum(widths)
    predictor = re.search(rb"/Predictor\s+(\d+)", head)
    rows = png_unpredict(raw, columns) if predictor and int(predictor.group(1)) >= 10 else \
        [raw[i:i + columns] for i in range(0, len(raw), columns)]
    numbers = [n for first, count in zip(index[::2], index[1::2]) for n in range(first, first + count)]
    objects = []
    for number, row in zip(numbers, rows):
        kind = int.from_bytes(row[:widths[0]], "big") if widths[0] else 1
        generation = int.from_bytes(row[widths[0] + widths[1]:columns], "big") if kind == 1 else 0
        if kind in (1, 2):
            objects.append((number, generation))
    prev = PREV.search(head)
    return Section(offset, int(prev.group(1)) if prev else None, objects, frozenset({(int(header[1]), int(header[2]))}))


def png_unpredict(raw: bytes, columns: int) -> list[bytes]:
    """Les lignes d'un flux encodé avec un prédicteur PNG (un octet de filtre par ligne ; un octet par pixel)."""
    rows, previous = [], bytes(columns)
    for start in range(0, len(raw), columns + 1):
        kind, line = raw[start], bytearray(raw[start + 1:start + 1 + columns])
        for i in range(len(line)):
            left = line[i - 1] if i else 0
            up = previous[i]
            upper_left = previous[i - 1] if i else 0
            if kind == 1:
                line[i] = (line[i] + left) & 0xFF
            elif kind == 2:
                line[i] = (line[i] + up) & 0xFF
            elif kind == 3:
                line[i] = (line[i] + (left + up) // 2) & 0xFF
            elif kind == 4:
                p = left + up - upper_left
                pa, pb, pc = abs(p - left), abs(p - up), abs(p - upper_left)
                line[i] = (line[i] + (left if pa <= pb and pa <= pc else up if pb <= pc else upper_left)) & 0xFF
        rows.append(bytes(line))
        previous = bytes(line)
    return rows
