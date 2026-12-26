"""Produit les fichiers aux limites du corpus (corpus/limites/), puis réécrit corpus/FACTS.json avec les faits de tout
le corpus : base, p6 et limites.

Ils éprouvent ce que la relecture adverse de l'étape 2.2 du socle a trouvé sans preuve (pdf_tech_kotlin_proto,
docs/03-ARCHITECTURE.md §17). Chacun porte une seule particularité, dite dans MANIFEST.tsv :
- chiffrement : AESV2 sans /Length (conforme : /Length ne vaut que pour V 2 et 3), impression fidèle sans impression
  (bit 12 sans le bit 3), filtre inconnu, R6 dont les deux mots de passe sont le même, R6 à l'/ID vide ; puis, à
  l'étape 2.4 (D-057), deux chiffrés dont un rechiffrement de PdfBox ne garderait pas les mots de passe : un R4 au
  propriétaire vide, un R4 dont le mot de passe utilisateur porte des tabulations ; et, après sa relecture adverse, un
  R4 dont le mot de passe utilisateur fait 40 octets, que le propriétaire ne retrouve pas avec certitude ;
- signatures : droits d'usage sous /UR (la clé d'avant /UR3), verrous multiples (un /Lock d'action inconnue, deux
  références FieldMDP) ; puis, après la relecture adverse de l'étape 2.3 (lecture prudente de ce qu'une signature
  permet encore, R-15) : une certification au /P illisible, un /DocMDP qui n'est pas un dictionnaire, une signature de
  certification sans /Reference, le verrou d'une signature d'approbation dans sa seule transformation FieldMDP, et un
  /Lock /P illisible ;
- malformés exprès, « abîmés » dans FACTS.json : un champ dont /Kids n'est pas un tableau, un champ sans /FT qui est
  son propre parent, des tableaux imbriqués sur 60 000 niveaux, un chiffré à table des références en flux privé de ses
  40 derniers octets (sa réparation ne retrouve pas /Encrypt) ; celui-ci garde son mot de passe utilisateur dans
  FACTS.json : avec lui non plus, il ne doit pas s'ouvrir comme en clair, ni s'entendre dire que le mot de passe est
  faux ; puis, après la relecture adverse de l'étape 2.4 (D-061, E4), le même dont la chaîne est saine mais la table
  indécodable : PdfBox la reconstruit aussi sans /Encrypt ;
- chiffrés forgés, à l'étape B.5.3 de la visionneuse (D-062) : deux R6 « propriétaire seul » que PDFium refuse et que
  PdfBox ouvre (/P réécrit sans /Perms, /Perms sans « adb »), puis un R5 et un R6 privés de /Perms, « abîmés » : PdfBox
  lève même avec le bon mot de passe, et l'ouverture ne doit pas le dire faux.
Écarté après essai : un RC4 dont /Length est hors de 40 à 128 (0, 8, 256, en R3 comme en R4) n'est pas abîmé, qpdf
l'ouvre avec ses deux mots de passe.

Règle du corpus : aucun fichier n'est produit par PdfBox. Producteurs : reportlab (la base, en Helvetica, police
standard que reportlab n'embarque pas : D-054), pikepdf/qpdf, pyHanko, octets écrits ici. Chaque particularité est
relue sur le fichier avant que rien ne soit écrit ; les faits de chaque fichier sont ensuite relus par qpdf
(FACTS.json), et la garde des polices passe sur limites/.

Usage : python -I -X utf8 tools/make_corpus_limites.py corpus
Après tools/make_corpus.py et tools/make_corpus_p6.py ; corpus/limites/ ne doit pas exister (un corpus se régénère en
entier, corpus/README.md). limites/ peut aussi se régénérer seul : il dérive de p6 sans le changer, et FACTS.json est
relu sur tout le corpus.
"""
from __future__ import annotations

import functools
import hashlib
import io
import operator
import re
import sys
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

import pikepdf
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from pyhanko.pdf_utils.crypt.permissions import StandardPermissions
from pyhanko.pdf_utils.crypt.standard import StandardSecurityHandler, StandardSecuritySettingsRevision
from pyhanko.pdf_utils.reader import PdfFileReader
from pyhanko.pdf_utils.writer import copy_into_new_writer
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
import check_corpus_fonts  # noqa: E402
import make_corpus_p6  # noqa: E402 - ce que le générateur de p6 sait de ses fichiers
from corpus_passwords import LONG_USER_PW, TABS_PW  # noqa: E402
from make_corpus import (  # noqa: E402 - mots de passe, faits relus par qpdf
    CERTAIN_USER_BYTES, OWNER_PW, PASSWORDS, USER_PW, Known, certification, corpus_facts, keeps_passwords, known_of,
    locks_of, pdfium_opens, qpdf_opens, signature_lock, write_facts_json)

FOLDER = "limites"
NESTING = 60_000  # niveaux de tableaux imbriqués : bien plus que ce que tient la pile d'un fil Android
TRUNCATED = 40  # octets ôtés à la fin du chiffré à table en flux, comme pour tronque-40-octets.pdf
PERMS = rb"/Perms\s*<[0-9A-Fa-f\s]*>"  # /Perms tel que l'écrit pikepdf : une chaîne hexadécimale


class Mismatch(Exception):
    """Une particularité que le fichier produit ne porte pas."""


def expect(condition: object, what: str) -> None:
    if not condition:
        raise Mismatch(what)


@dataclass(frozen=True)
class Limit:
    name: str  # chemin relatif à corpus/
    producer: str
    purpose: str
    known: Known
    data: bytes


# --- Briques ---------------------------------------------------------------------------------------------------------


def base(title: str) -> bytes:
    """Une page dont le texte est [title], en Helvetica (police standard, non embarquée)."""
    buffer = io.BytesIO()
    pdf = canvas.Canvas(buffer, pagesize=A4, invariant=1)
    pdf.setTitle(title)
    pdf.setFont("Helvetica", 14)
    pdf.drawString(72, 770, title)
    pdf.showPage()
    pdf.save()
    return buffer.getvalue()


def saved(pdf: pikepdf.Pdf, **options) -> bytes:
    """Sans flux d'objets : le dictionnaire de chiffrement et le trailer restent en clair, que l'on retouche."""
    buffer = io.BytesIO()
    pdf.save(buffer, object_stream_mode=pikepdf.ObjectStreamMode.disable, **options)
    return buffer.getvalue()


def encrypted_with_pikepdf(title: str, **encryption) -> bytes:
    with pikepdf.open(io.BytesIO(base(title))) as pdf:
        return saved(pdf, encryption=pikepdf.Encryption(**encryption))


def encrypted_with_pyhanko(title: str, stream_xrefs: bool = False, **options) -> bytes:
    """Chiffré par pyHanko (R6, AES-256), sans flux d'objets ; table des références en flux si [stream_xrefs]."""
    writer = copy_into_new_writer(PdfFileReader(io.BytesIO(base(title)), strict=False),
                                  writer_kwargs={"stream_xrefs": stream_xrefs})
    writer.encrypt(OWNER_PW, USER_PW, pdf_mac=False, **options)
    buffer = io.BytesIO()
    writer.write(buffer)
    return buffer.getvalue()


def encryption_object(data: bytes) -> tuple[int, int]:
    """Le début et la fin de l'objet que désigne le dernier /Encrypt du fichier."""
    number = int(re.findall(rb"/Encrypt\s+(\d+)\s+0\s+R", data)[-1])
    found = re.search(rb"(?<![0-9])%d\s+0\s+obj\b.*?\bendobj" % number, data, re.S)
    expect(found, f"objet {number} du chiffrement introuvable")
    return found.start(), found.end()


def overwritten(data: bytes, start: int, end: int, pattern: bytes, replacement: bytes = b"") -> bytes:
    """[pattern], présent une seule fois entre [start] et [end], remplacé par [replacement] complété d'espaces : rien
    ne se décale, la table des références reste juste."""
    found = list(re.finditer(pattern, data[start:end]))
    expect(len(found) == 1, f"{pattern!r} : {len(found)} occurrence(s)")
    match = found[0]
    width = match.end() - match.start()
    expect(len(replacement) <= width, f"{replacement!r} plus long que {match.group()!r}")
    return data[:start + match.start()] + replacement.ljust(width, b" ") + data[start + match.end():]


def raw_pdf(objects: list[bytes]) -> bytes:
    """Un PDF écrit octet par octet : les objets numérotés à partir de 1, le premier étant le catalogue."""
    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for number, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += b"%d 0 obj\n" % number + body + b"\nendobj\n"
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objects) + 1)
    out += b"".join(b"%010d 00000 n \n" % offset for offset in offsets)
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, xref)
    return bytes(out)


def with_field(title: str, field: Callable[[pikepdf.Pdf], pikepdf.Object]) -> bytes:
    """La base, avec un formulaire dont le seul champ est ce que rend [field]."""
    with pikepdf.open(io.BytesIO(base(title))) as pdf:
        pdf.Root.AcroForm = pikepdf.Dictionary(Fields=pikepdf.Array([field(pdf)]))
        return saved(pdf)


# --- Chiffrement -----------------------------------------------------------------------------------------------------


def aesv2_without_length() -> bytes:
    """R4 AES-128 sans /Length au dictionnaire de chiffrement : la clé fait 16 octets, que dit /CFM /AESV2."""
    data = encrypted_with_pikepdf("AES-128 sans /Length", user=USER_PW, owner=OWNER_PW, R=4, aes=True)
    start, end = encryption_object(data)
    data = overwritten(data, start, end, rb"/Length\s+128(?![0-9])")  # celle du dictionnaire, pas « /Length 16 » de /StdCF
    with pikepdf.open(io.BytesIO(data), password=OWNER_PW) as pdf:
        encrypt = pdf.trailer.Encrypt
        expect("/Length" not in encrypt and encrypt.CF.StdCF.CFM == pikepdf.Name.AESV2, "AESV2 sans /Length")
    return data


def print_highres_without_print() -> bytes:
    """R6 dont /P accorde l'impression fidèle (bit 12) sans l'impression (bit 3) : le bit 12 ne précise qu'une
    impression que le bit 3 accorde (ISO 32000-1, tableau 22)."""
    granted = [p for p in StandardPermissions if p is not StandardPermissions.ALLOW_PRINTING]
    data = encrypted_with_pyhanko("Impression fidèle sans impression", perms=functools.reduce(operator.or_, granted))
    with pikepdf.open(io.BytesIO(data), password=USER_PW) as pdf:
        p = int(pdf.trailer.Encrypt.P)
        expect(not p & (1 << 2) and p & (1 << 11), f"/P {p} : bit 3 levé ou bit 12 absent")
    return data


def unknown_filter() -> bytes:
    """Le filtre /Standard d'un R4 renommé /Inconnu : aucun gestionnaire ne le connaît."""
    data = encrypted_with_pikepdf("Filtre de chiffrement inconnu", user=USER_PW, owner=OWNER_PW, R=4, aes=True)
    start, end = encryption_object(data)
    data = overwritten(data, start, end, rb"/Filter\s*/Standard(?![A-Za-z0-9])", b"/Filter /Inconnu")
    expect(not qpdf_opens(data, USER_PW) and not qpdf_opens(data, OWNER_PW), "qpdf ouvre le filtre inconnu")
    return data


def same_passwords() -> bytes:
    """R6 dont le mot de passe utilisateur est celui du propriétaire : ouvert, c'est toujours par le propriétaire."""
    return encrypted_with_pikepdf("Mots de passe identiques", user=OWNER_PW, owner=OWNER_PW, R=6)


def empty_owner() -> bytes:
    """R4, RC4 de 128 bits, au mot de passe propriétaire vide : sans mot de passe, il s'ouvre en propriétaire. qpdf
    remplace un propriétaire vide par l'utilisateur (ISO 32000-1, algorithme 3, étape a), pyHanko non ; son API
    publique ne chiffre qu'en R6, d'où le gestionnaire assigné à la main (pyHanko 0.38.2)."""
    writer = copy_into_new_writer(PdfFileReader(io.BytesIO(base("Propriétaire vide")), strict=False))
    handler = StandardSecurityHandler.build_from_pw_legacy(
        StandardSecuritySettingsRevision.RC4_OR_AES128, writer.document_id[0], desired_owner_pass=b"",
        desired_user_pass=USER_PW.encode("ascii"), keylen_bytes=16, use_aes128=False)
    writer._assign_security_handler(handler)  # noqa: SLF001 - voir plus haut
    buffer = io.BytesIO()
    writer.write(buffer)
    data = buffer.getvalue()
    with pikepdf.open(io.BytesIO(data), password="") as pdf:
        expect(pdf.owner_password_matched and pdf.encryption.R == 4
               and pdf.encryption.stream_method.name == "rc4", "R4 RC4 ouvert en propriétaire")
    expect(not keeps_passwords(USER_PW, "", 4), "propriétaire vide que garderait un rechiffrement")
    return data


def tabs_in_password() -> bytes:
    """R4 AES-128 dont le mot de passe utilisateur porte deux tabulations : admises en R2 à R4, refusées par le
    SASLprep d'un rechiffrement en R6."""
    data = encrypted_with_pikepdf("Tabulations dans le mot de passe", user=TABS_PW, owner=OWNER_PW, R=4, aes=True)
    expect(not keeps_passwords(TABS_PW, OWNER_PW, 4), "mot de passe que SASLprep accepte")
    return data


def long_user_password() -> bytes:
    """R4 AES-128 dont le mot de passe utilisateur fait 40 octets : /O n'en garde que les 32 premiers, sans le
    remplissage qui en marquerait la fin. Ouvert par le propriétaire, il ne se retrouve pas avec certitude."""
    data = encrypted_with_pikepdf("Mot de passe utilisateur long", user=LONG_USER_PW, owner=OWNER_PW, R=4, aes=True)
    expect(len(LONG_USER_PW.encode("latin-1")) > CERTAIN_USER_BYTES, "mot de passe utilisateur court")
    expect(keeps_passwords(LONG_USER_PW, OWNER_PW, 4), "mot de passe qu'un rechiffrement ne garderait pas")
    return data


def empty_id() -> bytes:
    """R6 au trailer /ID [] : R6 ne tire pas sa clé de /ID, le fichier s'ouvre."""
    data = encrypted_with_pikepdf("Identifiant vide", user=USER_PW, owner=OWNER_PW, R=6)
    data = overwritten(data, data.rindex(b"trailer"), len(data),
                       rb"/ID\s*\[\s*<[0-9A-Fa-f]*>\s*<[0-9A-Fa-f]*>\s*\]", b"/ID []")
    expect(re.search(rb"/ID \[\]", data), "/ID [] absent")
    return data


# --- Chiffrés forgés : /Perms et /P (D-062, précisions de B.5.3) ------------------------------------------------------
#
# PDFium vérifie /Perms, le bloc que la clé du fichier chiffre en R5 et R6 (« adb », /P, /EncryptMetadata ; ISO
# 32000-2, algorithme 13) ; PdfBox l'ignore, s'il est présent. Des R6 « propriétaire seul » dont /P ou /Perms
# s'écarte de la norme : PdfBox les ouvre, PDFium les refuse, et seule la copie réécrite les montre (point 1). Et des R5
# et R6 privés de /Perms : PdfBox lève alors même avec le bon mot de passe, ce que `refusalOf` ne doit pas prendre
# pour un mot de passe faux (point 8). Mesurés sur pypdfium2 et sur cinq appareils le 2026-12-20, d'accord entre eux.


def hash_r6(password: bytes, salt: bytes) -> bytes:
    """ISO 32000-2, algorithme 2.B, pour le mot de passe utilisateur (sans les 48 octets de /U)."""
    k = hashlib.sha256(password + salt).digest()
    rounds = 0
    while True:
        encryptor = Cipher(algorithms.AES(k[:16]), modes.CBC(k[16:32])).encryptor()
        e = encryptor.update((password + k) * 64) + encryptor.finalize()
        k = (hashlib.sha256, hashlib.sha384, hashlib.sha512)[sum(e[:16]) % 3](e).digest()
        rounds += 1
        if rounds >= 64 and e[-1] <= rounds - 32:
            return k[:32]


def hex_string(dictionary: bytes, key: bytes) -> bytes:
    """La chaîne hexadécimale /[key] de [dictionary], où pikepdf écrit /U, /UE et /Perms."""
    found = re.search(rb"/" + key + rb"\s*<([0-9A-Fa-f\s]*)>", dictionary)
    expect(found, f"/{key.decode()} : chaîne hexadécimale introuvable")
    return bytes.fromhex(re.sub(rb"\s", b"", found.group(1)).decode())


def empty_user_key(dictionary: bytes) -> bytes:
    """La clé du fichier d'un R6 au mot de passe utilisateur vide (ISO 32000-2, algorithme 2.A) : /U vérifie le vide,
    /UE porte la clé, chiffrée par le hachage du vide et du sel de clé."""
    u = hex_string(dictionary, b"U")
    expect(hash_r6(b"", u[32:40]) == u[:32], "le mot de passe utilisateur vide n'ouvre pas")
    decryptor = Cipher(algorithms.AES(hash_r6(b"", u[40:48])), modes.CBC(bytes(16))).decryptor()
    return decryptor.update(hex_string(dictionary, b"UE")) + decryptor.finalize()


def perms_cipher(key: bytes) -> Cipher:
    """/Perms : un bloc de 16 octets, AES-256 en ECB par la clé du fichier."""
    return Cipher(algorithms.AES(key), modes.ECB())


def perms_of(data: bytes) -> bytes:
    """Le bloc /Perms déchiffré d'un R6 « propriétaire seul »."""
    start, end = encryption_object(data)
    dictionary = data[start:end]
    decryptor = perms_cipher(empty_user_key(dictionary)).decryptor()
    return decryptor.update(hex_string(dictionary, b"Perms")[:16]) + decryptor.finalize()


def with_perms(data: bytes, change: Callable[[bytes], bytes]) -> bytes:
    """[data], R6 « propriétaire seul », dont le bloc /Perms déchiffré passe par [change], rechiffré à sa place."""
    block = perms_of(data)
    expect(block[9:12] == b"adb", "/Perms d'origine sans « adb »")
    start, end = encryption_object(data)
    encryptor = perms_cipher(empty_user_key(data[start:end])).encryptor()
    new = encryptor.update(change(block)) + encryptor.finalize()
    return overwritten(data, start, end, PERMS, b"/Perms <" + new.hex().encode() + b">")


def owner_only_r6(title: str) -> bytes:
    """R6 « propriétaire seul » (mot de passe utilisateur vide), aux droits restreints, comme
    chiffre-proprietaire-seul.pdf, d'où PdfRenderer l'ouvre sans mot de passe."""
    data = encrypted_with_pikepdf(title, user="", owner=OWNER_PW, R=6,
                                  allow=pikepdf.Permissions(print_lowres=False, print_highres=False, modify_other=False))
    expect(pdfium_opens(data, None), "PDFium refuse le R6 « propriétaire seul » d'origine")
    return data


def refused_by_pdfium_only(data: bytes) -> bytes:
    """[data], que PDFium refuse sans mot de passe comme avec celui du propriétaire, et que qpdf ouvre sans."""
    expect(not pdfium_opens(data, None) and not pdfium_opens(data, OWNER_PW), "PDFium l'ouvre")
    expect(qpdf_opens(data, ""), "qpdf ne l'ouvre pas")
    return data


def p_changed() -> bytes:
    """R6 « propriétaire seul » dont /P accorde l'impression (bit 3) que /Perms refuse : /P réécrit seul, comme
    le ferait un outil qui lève une restriction sans la clé."""
    data = owner_only_r6("Droits réécrits sans /Perms")
    start, end = encryption_object(data)
    p = int(re.search(rb"/P\s*(-?\d+)", data[start:end]).group(1))
    expect(not p & 4, f"/P {p} accorde déjà l'impression")
    data = overwritten(data, start, end, rb"/P\s*-?\d+(?![0-9])", b"/P %d" % (p | 4))
    expect(int.from_bytes(perms_of(data)[:4], "little", signed=True) == p, "/Perms suit le nouveau /P")
    with pikepdf.open(io.BytesIO(data)) as pdf:
        expect(int(pdf.trailer.Encrypt.P) == p | 4, "qpdf ne lit pas le nouveau /P")
    return refused_by_pdfium_only(data)


def adb_broken() -> bytes:
    """R6 « propriétaire seul » dont /Perms, déchiffré, ne porte plus « adb » à ses octets 9 à 11."""
    data = with_perms(owner_only_r6("/Perms sans « adb »"), lambda block: block[:9] + b"xyz" + block[12:])
    expect(perms_of(data)[9:12] == b"xyz", "« adb » toujours là")
    return refused_by_pdfium_only(data)


def without_perms(data: bytes, password: str) -> bytes:
    """[data], R5 ou R6, privé de /Perms : ni qpdf ni PDFium ne l'ouvrent avec [password], son bon mot de passe."""
    start, end = encryption_object(data)
    data = overwritten(data, start, end, PERMS)
    start, end = encryption_object(data)
    expect(b"/Perms" not in data[start:end], "/Perms toujours là")
    expect(not qpdf_opens(data, password) and not pdfium_opens(data, password), "ouvert sans /Perms")
    return data


# --- Signatures ------------------------------------------------------------------------------------------------------


def signed_field(pdf: pikepdf.Pdf) -> pikepdf.Dictionary:
    """Le premier champ signature rempli du formulaire."""
    return next(f for f in pdf.Root.AcroForm.Fields if f.get("/FT") == pikepdf.Name.Sig and "/V" in f)


def usage_rights_ur() -> bytes:
    """/Perms /UR, la clé des droits d'usage d'Acrobat 6 et 7, avant /UR3 ; contenu factice, comme ur3-seul.pdf de
    p6 : la règle lit la structure."""
    with pikepdf.open(io.BytesIO(base("Droits d'usage sous /UR"))) as pdf:
        params = pikepdf.Dictionary(Type=pikepdf.Name.TransformParams, Annots=pikepdf.Array([pikepdf.Name.Create]),
                                    Document=pikepdf.Array([pikepdf.Name.FullSave]))
        signature = pdf.make_indirect(pikepdf.Dictionary(
            Type=pikepdf.Name.Sig, Filter=pikepdf.Name("/Adobe.PPKLite"),
            SubFilter=pikepdf.Name("/adbe.pkcs7.detached"),
            Reference=pikepdf.Array([pikepdf.Dictionary(Type=pikepdf.Name.SigRef, TransformMethod=pikepdf.Name.UR,
                                                        TransformParams=params)]),
            ByteRange=pikepdf.Array([0, 0, 0, 0]), Contents=pikepdf.String(bytes(256))))
        pdf.Root.Perms = pikepdf.Dictionary(UR=signature)
        data = saved(pdf)
    with pikepdf.open(io.BytesIO(data)) as pdf:
        expect("/UR" in pdf.Root.Perms and "/UR3" not in pdf.Root.Perms, "/Perms sans /UR seul")
    return data


def multiple_locks(p6: Path) -> bytes:
    """p6/champ-verrouille.pdf, dont le /Lock prend une action inconnue (qui doit tout verrouiller) et dont la
    signature reçoit une seconde référence FieldMDP (Exclude « libre ») : trois verrous, à lire tous. Récrit par
    qpdf, la signature n'est plus valide ; la règle lit la structure, pas la validité."""
    with pikepdf.open(p6 / "champ-verrouille.pdf") as pdf:
        field = signed_field(pdf)
        field.Lock = pikepdf.Dictionary(Type=pikepdf.Name.SigFieldLock, Action=pikepdf.Name("/Inconnue"),
                                        Fields=pikepdf.Array([pikepdf.String("libre")]))
        field.V.Reference.append(pikepdf.Dictionary(
            Type=pikepdf.Name.SigRef, TransformMethod=pikepdf.Name.FieldMDP,
            TransformParams=pikepdf.Dictionary(Type=pikepdf.Name.TransformParams, Action=pikepdf.Name.Exclude,
                                               Fields=pikepdf.Array([pikepdf.String("libre")]),
                                               V=pikepdf.Name("/1.2"))))
        data = saved(pdf)
    with pikepdf.open(io.BytesIO(data)) as pdf:
        field = signed_field(pdf)
        actions = [lock["action"] for lock in locks_of(field)]
        expect(actions == ["Inconnue", "Include", "Exclude"], f"verrous lus {actions}")
    return data


def rewritten(p6: Path, name: str, change: Callable[[pikepdf.Pdf], None], certified: int | None,
              locked: int | None) -> bytes:
    """p6/[name], changé par [change] et récrit par qpdf (la signature n'est plus valide : la règle lit la structure),
    puis relu : la certification et le verrou des signatures d'approbation doivent valoir [certified] et [locked],
    lus avec la prudence de R-15 (make_corpus.py)."""
    with pikepdf.open(p6 / name) as pdf:
        change(pdf)
        data = saved(pdf)
    with pikepdf.open(io.BytesIO(data)) as pdf:
        perms = pdf.Root.get("/Perms")
        read = (certification(perms), signature_lock(pdf, perms))
    expect(read == (certified, locked), f"{name} changé : certification et verrou lus {read}")
    return data


def certifying_reference(pdf: pikepdf.Pdf) -> pikepdf.Dictionary:
    """La référence DocMDP de la signature de certification."""
    return next(r for r in pdf.Root.Perms.DocMDP.Reference if r.TransformMethod == pikepdf.Name.DocMDP)


def certification_p_unreadable(p6: Path) -> bytes:
    """Le /P de la certification de p6/certifie-p2.pdf devient le nom /Deux : illisible, il compte comme 1."""
    def change(pdf: pikepdf.Pdf) -> None:
        certifying_reference(pdf).TransformParams.P = pikepdf.Name("/Deux")
    return rewritten(p6, "certifie-p2.pdf", change, certified=1, locked=None)


def certification_parameters_not_a_dictionary(p6: Path) -> bytes:
    """Les /TransformParams de la certification de p6/certifie-p3.pdf deviennent l'entier 3 : mal formés, ils comptent
    comme une certification qui ne permet rien."""
    def change(pdf: pikepdf.Pdf) -> None:
        certifying_reference(pdf).TransformParams = 3
    return rewritten(p6, "certifie-p3.pdf", change, certified=1, locked=None)


def certification_without_parameters(p6: Path) -> bytes:
    """La certification de p6/certifie-p3.pdf perd ses /TransformParams : P vaut 2, sa valeur par défaut (ISO 32000-1
    tableau 254)."""
    def change(pdf: pikepdf.Pdf) -> None:
        del certifying_reference(pdf).TransformParams
    return rewritten(p6, "certifie-p3.pdf", change, certified=2, locked=None)


def certification_without_p(p6: Path) -> bytes:
    """Les /TransformParams de la certification de p6/certifie-p3.pdf perdent leur /P : 2, sa valeur par défaut."""
    def change(pdf: pikepdf.Pdf) -> None:
        del certifying_reference(pdf).TransformParams.P
    return rewritten(p6, "certifie-p3.pdf", change, certified=2, locked=None)


def certification_not_a_dictionary(p6: Path) -> bytes:
    """/Perms /DocMDP de p6/certifie-p3.pdf devient l'entier 3 : mal formé, il compte comme une certification qui ne
    permet rien. Sa signature n'est plus celle de la certification : sa référence /DocMDP (P = 3) se lit en verrou."""
    def change(pdf: pikepdf.Pdf) -> None:
        pdf.Root.Perms.DocMDP = 3
    return rewritten(p6, "certifie-p3.pdf", change, certified=1, locked=3)


def certification_without_reference(p6: Path) -> bytes:
    """La signature de certification de p6/certifie-p3.pdf perd sa /Reference : mal formée, P = 1."""
    def change(pdf: pikepdf.Pdf) -> None:
        del pdf.Root.Perms.DocMDP.Reference
    return rewritten(p6, "certifie-p3.pdf", change, certified=1, locked=None)


def lock_in_transform_only(p6: Path) -> bytes:
    """Le /Lock de p6/approbation-verrouillee-p1.pdf perd son /P : le verrou se lit encore dans la transformation
    FieldMDP de la signature, où Acrobat l'écrit."""
    def change(pdf: pikepdf.Pdf) -> None:
        del signed_field(pdf).Lock.P
    return rewritten(p6, "approbation-verrouillee-p1.pdf", change, certified=None, locked=1)


def lock_p_unreadable(p6: Path) -> bytes:
    """Le /P du /Lock de p6/approbation-verrouillee-p2.pdf devient le nom /Deux : illisible, il compte comme 1, plus
    strict que le 2 de la transformation : c'est le plus strict qui vaut."""
    def change(pdf: pikepdf.Pdf) -> None:
        signed_field(pdf).Lock.P = pikepdf.Name("/Deux")
    return rewritten(p6, "approbation-verrouillee-p2.pdf", change, certified=None, locked=1)


def lock_in_docmdp_reference(p6: Path) -> bytes:
    """La signature d'approbation de p6/approbation-verrouillee-p2.pdf reçoit une seconde référence, DocMDP, de P = 1 :
    hors norme (seule la certification en porte une, ISO 32000-1 §12.8.2.2), elle se lit pourtant en verrou, et c'est
    la plus stricte qui vaut."""
    def change(pdf: pikepdf.Pdf) -> None:
        parameters = pikepdf.Dictionary(Type=pikepdf.Name.TransformParams, P=1, V=pikepdf.Name("/1.2"))
        signed_field(pdf).V.Reference.append(pikepdf.Dictionary(
            Type=pikepdf.Name.SigRef, TransformMethod=pikepdf.Name.DocMDP, TransformParams=parameters))
    return rewritten(p6, "approbation-verrouillee-p2.pdf", change, certified=None, locked=1)


# --- Malformés exprès ------------------------------------------------------------------------------------------------


def kids_not_an_array() -> bytes:
    """Un champ texte dont /Kids est un entier : PdfBox le convertit en tableau sans le vérifier."""
    data = with_field("/Kids qui n'est pas un tableau", lambda pdf: pdf.make_indirect(
        pikepdf.Dictionary(FT=pikepdf.Name.Tx, T=pikepdf.String("a"), Kids=1)))
    expect(re.search(rb"/Kids 1\b", data), "/Kids 1 absent")
    return data


def own_parent() -> bytes:
    """Un champ sans /FT qui est son propre /Parent : qui cherche son type en remontant ne s'arrête pas."""
    def field(pdf: pikepdf.Pdf) -> pikepdf.Object:
        node = pdf.make_indirect(pikepdf.Dictionary(T=pikepdf.String("cyclique")))
        node.Parent = node
        return node

    data = with_field("Champ qui est son propre parent", field)
    with pikepdf.open(io.BytesIO(data)) as pdf:
        node = pdf.Root.AcroForm.Fields[0]
        expect(node.Parent.objgen == node.objgen and "/FT" not in node, "le champ n'est pas son propre parent")
    return data


def nested_arrays() -> bytes:
    """Un tableau dans un tableau, sur NESTING niveaux, que le catalogue désigne : qui l'analyse en se rappelant
    lui-même épuise sa pile."""
    return raw_pdf([
        b"<< /Type /Catalog /Pages 2 0 R /Profond 4 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>",
        b"[" * NESTING + b"]" * NESTING,
    ])


def truncated_encrypted_xref_stream() -> bytes:
    """Un chiffré à table des références en flux, sans flux d'objets ni mot-clé « trailer », privé de ses 40 derniers
    octets : la table est à reconstruire, et /Encrypt n'est écrit que dans le dictionnaire du flux de la table."""
    data = encrypted_with_pyhanko("Chiffré à table en flux, tronqué", stream_xrefs=True)
    expect(re.search(rb"/Type\s*/XRef", data) and not re.search(rb"/Type\s*/ObjStm", data)
           and b"trailer" not in data, "pas une table en flux seule")
    return data[:-TRUNCATED]


def damaged_encrypted_xref_stream() -> bytes:
    """Un chiffré à table des références en flux, sans flux d'objets ni mot-clé « trailer », dont les données
    compressées du flux de la table sont remplacées, après les deux octets de l'en-tête zlib, par autant d'octets 0xFF :
    rien ne se décale, la chaîne reste saine, mais la table ne se décode plus. PdfBox la reconstruit sans /Encrypt
    (mesuré sur l'API 34 : ouvert en clair, avec ou sans mot de passe ; D-061, E4)."""
    data = encrypted_with_pyhanko("Chiffré à table en flux, abîmé", stream_xrefs=True)
    expect(not re.search(rb"/Type\s*/ObjStm", data) and b"trailer" not in data, "pas une table en flux seule")
    table = list(re.finditer(rb"\d+\s+0\s+obj\s*<<[^>]*?/Type\s*/XRef", data))
    expect(len(table) == 1, f"{len(table)} flux de références")
    keyword = data.index(b"stream", table[0].start()) + len(b"stream")
    start = keyword + (2 if data[keyword:keyword + 2] == b"\r\n" else 1)
    end = data.index(b"endstream", start)
    expect(end - start > 2 and b"/Encrypt" in data[table[0].start():start], "flux de références sans /Encrypt")
    return data[:start + 2] + b"\xff" * (end - start - 2) + data[end:]


# --- Le corpus des limites -------------------------------------------------------------------------------------------


def produce(p6: Path) -> list[Limit]:
    encrypted = Known(user=USER_PW, owner=OWNER_PW)
    return [
        Limit(f"{FOLDER}/chiffre-aesv2-sans-longueur.pdf", "pikepdf/qpdf, puis octets", "R4 AES-128 sans /Length au "
              "dictionnaire de chiffrement (conforme) : la clé fait 16 octets", encrypted, aesv2_without_length()),
        Limit(f"{FOLDER}/chiffre-impression-fidele-seule.pdf", "pyHanko", "R6 dont /P accorde l'impression fidèle "
              "(bit 12) sans l'impression (bit 3)", encrypted, print_highres_without_print()),
        Limit(f"{FOLDER}/chiffre-filtre-inconnu.pdf", "pikepdf/qpdf, puis octets", "R4 dont le filtre /Standard est "
              "renommé /Inconnu", Known(), unknown_filter()),
        Limit(f"{FOLDER}/chiffre-r6-meme-mot-de-passe.pdf", "pikepdf/qpdf", "R6 dont le mot de passe utilisateur est "
              f"celui du propriétaire, « {OWNER_PW} »", Known(user=OWNER_PW, owner=OWNER_PW), same_passwords()),
        Limit(f"{FOLDER}/chiffre-r6-id-vide.pdf", "pikepdf/qpdf, puis octets", "R6 au trailer /ID []", encrypted,
              empty_id()),
        Limit(f"{FOLDER}/chiffre-proprietaire-vide.pdf", "pyHanko", "R4 RC4 de 128 bits au mot de passe propriétaire "
              "vide : un rechiffrement de PdfBox le remplacerait par l'utilisateur", Known(user=USER_PW, owner=""),
              empty_owner()),
        Limit(f"{FOLDER}/chiffre-tabulations.pdf", "pikepdf/qpdf", "R4 AES-128 dont le mot de passe utilisateur porte "
              "deux tabulations, que le SASLprep d'un rechiffrement R6 refuse", Known(user=TABS_PW, owner=OWNER_PW),
              tabs_in_password()),
        Limit(f"{FOLDER}/chiffre-utilisateur-long.pdf", "pikepdf/qpdf", "R4 AES-128 dont le mot de passe utilisateur "
              "fait 40 octets : /O n'en garde que 32, sans le remplissage qui en marquerait la fin",
              Known(user=LONG_USER_PW, owner=OWNER_PW), long_user_password()),
        Limit(f"{FOLDER}/chiffre-r6-p-reecrit.pdf", "pikepdf/qpdf, puis octets", "R6 « propriétaire seul » dont /P "
              "accorde l'impression que /Perms refuse : PdfBox et qpdf l'ouvrent, PDFium le refuse",
              Known(user="", owner=OWNER_PW), p_changed()),
        Limit(f"{FOLDER}/chiffre-r6-perms-sans-adb.pdf", "pikepdf/qpdf, puis octets", "R6 « propriétaire seul » dont "
              "/Perms, déchiffré, ne porte plus « adb » : PdfBox et qpdf l'ouvrent, PDFium le refuse",
              Known(user="", owner=OWNER_PW), adb_broken()),
        Limit(f"{FOLDER}/droits-usage-ur.pdf", "pikepdf/qpdf", "/Perms /UR (avant /UR3), signature factice",
              Known(), usage_rights_ur()),
        Limit(f"{FOLDER}/verrous-multiples.pdf", "pikepdf/qpdf, de p6/champ-verrouille.pdf", "/Lock d'action "
              "inconnue, et deux références FieldMDP (Include « verrouille », Exclude « libre »)", Known(),
              multiple_locks(p6)),
        Limit(f"{FOLDER}/certification-p-illisible.pdf", "pikepdf/qpdf, de p6/certifie-p2.pdf", "certification dont "
              "le /P est le nom /Deux", Known(), certification_p_unreadable(p6)),
        Limit(f"{FOLDER}/certification-pas-un-dictionnaire.pdf", "pikepdf/qpdf, de p6/certifie-p3.pdf",
              "/Perms /DocMDP est l'entier 3", Known(), certification_not_a_dictionary(p6)),
        Limit(f"{FOLDER}/certification-sans-reference.pdf", "pikepdf/qpdf, de p6/certifie-p3.pdf", "signature de "
              "certification sans /Reference", Known(), certification_without_reference(p6)),
        Limit(f"{FOLDER}/certification-parametres-pas-un-dictionnaire.pdf", "pikepdf/qpdf, de p6/certifie-p3.pdf",
              "/TransformParams de la certification est l'entier 3", Known(),
              certification_parameters_not_a_dictionary(p6)),
        Limit(f"{FOLDER}/certification-sans-parametres.pdf", "pikepdf/qpdf, de p6/certifie-p3.pdf", "certification "
              "sans /TransformParams", Known(), certification_without_parameters(p6)),
        Limit(f"{FOLDER}/certification-p-absent.pdf", "pikepdf/qpdf, de p6/certifie-p3.pdf", "certification dont les "
              "/TransformParams n'ont pas de /P", Known(), certification_without_p(p6)),
        Limit(f"{FOLDER}/verrou-signature-transformation-seule.pdf", "pikepdf/qpdf, de "
              "p6/approbation-verrouillee-p1.pdf", "verrou du document dans la transformation FieldMDP seule (/Lock "
              "sans /P)", Known(), lock_in_transform_only(p6)),
        Limit(f"{FOLDER}/verrou-signature-p-illisible.pdf", "pikepdf/qpdf, de p6/approbation-verrouillee-p2.pdf",
              "/Lock /P est le nom /Deux, la transformation dit 2", Known(), lock_p_unreadable(p6)),
        Limit(f"{FOLDER}/verrou-signature-docmdp.pdf", "pikepdf/qpdf, de p6/approbation-verrouillee-p2.pdf",
              "signature d'approbation qui porte aussi une référence DocMDP de P = 1", Known(),
              lock_in_docmdp_reference(p6)),
        Limit(f"{FOLDER}/champ-kids-pas-un-tableau.pdf", "pikepdf/qpdf", "champ texte dont /Kids est l'entier 1",
              Known(damaged=True), kids_not_an_array()),
        Limit(f"{FOLDER}/champ-son-propre-parent.pdf", "pikepdf/qpdf", "champ sans /FT dont /Parent est lui-même",
              Known(damaged=True), own_parent()),
        Limit(f"{FOLDER}/tableaux-imbriques.pdf", "octets écrits ici", f"{NESTING} tableaux imbriqués, désignés par "
              "le catalogue", Known(damaged=True), nested_arrays()),
        Limit(f"{FOLDER}/chiffre-xref-flux-tronque.pdf", "pyHanko, puis octets", "R6 à table des références en flux, "
              f"sans ses {TRUNCATED} derniers octets",
              Known(damaged=True, encrypted=True, user=USER_PW, owner=OWNER_PW, structure_sound=False),
              truncated_encrypted_xref_stream()),
        Limit(f"{FOLDER}/chiffre-xref-flux-abime.pdf", "pyHanko, puis octets", "R6 à table des références en flux, "
              "chaîne saine, dont les données de la table ne se décodent plus",
              Known(damaged=True, encrypted=True, user=USER_PW, owner=OWNER_PW, structure_sound=True),
              damaged_encrypted_xref_stream()),
        Limit(f"{FOLDER}/chiffre-r6-sans-perms.pdf", "pikepdf/qpdf, puis octets", "R6 « propriétaire seul » privé de "
              "/Perms : ni PdfBox, ni qpdf, ni PDFium ne l'ouvrent, pas même avec le mot de passe vide",
              Known(damaged=True, encrypted=True, user="", owner=OWNER_PW),
              without_perms(owner_only_r6("R6 sans /Perms"), "")),
        Limit(f"{FOLDER}/chiffre-r5-sans-perms.pdf", "pikepdf/qpdf, puis octets", "R5 privé de /Perms : ni PdfBox, ni "
              f"qpdf, ni PDFium ne l'ouvrent, pas même avec son mot de passe, « {USER_PW} »",
              Known(damaged=True, encrypted=True, user=USER_PW, owner=OWNER_PW),
              without_perms(encrypted_with_pikepdf("R5 sans /Perms", user=USER_PW, owner=OWNER_PW, R=5), USER_PW)),
    ]


def manifest(limits: list[Limit]) -> str:
    lines = ["nom\toctets\tsha256\tproducteur\tobjet"]
    lines += [f"{Path(limit.name).name}\t{len(limit.data)}\t{hashlib.sha256(limit.data).hexdigest()}\t"
              f"{limit.producer}\t{limit.purpose}" for limit in limits]
    return "\n".join(lines) + "\n"


def p6_names(root: Path) -> list[str]:
    lines = (root / "p6" / "MANIFEST.tsv").read_text(encoding="utf-8").splitlines()[1:]
    return [f"p6/{line.split(chr(9), 1)[0]}" for line in lines if line]


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    root = Path(sys.argv[1])
    out = root / FOLDER
    if out.exists():
        print(f"{out} existe : un corpus se régénère en entier (corpus/README.md)")
        return 2
    try:
        limits = produce(root / "p6")
    except Mismatch as mismatch:
        print(f"Particularité non tenue : {mismatch}")
        return 1
    out.mkdir()
    for limit in limits:
        (root / limit.name).write_bytes(limit.data)
    (out / "MANIFEST.tsv").write_text(manifest(limits), encoding="utf-8", newline="\n")  # LF, comme le veut .gitattributes

    known_here = {limit.name: limit.known for limit in limits}

    def known(name: str) -> Known:
        if name in known_here:
            return known_here[name]
        return make_corpus_p6.known(name) if name.startswith("p6/") else known_of(name)

    names = make_corpus_p6.base_names(root) + p6_names(root) + list(known_here)
    facts, problems = corpus_facts(root, names, known)
    if not problems:
        problems = write_facts_json(root, facts)
    reports = check_corpus_fonts.check([out], PASSWORDS, root=root)
    problems += [f"garde des polices : {report.path.name} refusé" for report in reports if not report.ok]
    if problems:
        print("Échecs :\n  " + "\n  ".join(problems))
        return 1
    print(f"{len(limits)} fichiers aux limites produits ; FACTS.json : {len(facts)} fichiers")
    return 0


if __name__ == "__main__":
    sys.exit(main())
