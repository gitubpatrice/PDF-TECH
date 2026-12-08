"""Produit le corpus de P6 (« Enregistrer un PDF modifié ») : les PDF de corpus/p6/, certificat-corpus.crt, plan.json
et MANIFEST.tsv ; puis réécrit corpus/FACTS.json avec les faits de tout le corpus, base et p6.

Recopié de pdf_tech_kotlin_proto, tools/make_corpus_p6.py, commit 6450d40. Écarts : le cas tiré d'une sortie de
PDF Tech 1.13.7 (`sorties-1137/`, produite sur un émulateur, qu'aucun script ne refait) est retiré ; le certificat
s'appelle `.crt` (le `.gitignore` du dépôt ignore tout `*.pem`, forme des clés) ; FACTS.json et la garde des polices
(D-054) sont ajoutés.

Usage :
    python -I -X utf8 tools/make_corpus_p6.py corpus corpus/p6

Le premier dossier est le corpus de base (tools/make_corpus.py), dont des fichiers sont repris tels quels ; le
second, neuf, reçoit ce que ce script produit. Règle du corpus : aucun fichier n'est produit par PdfBox. Producteurs :
reportlab (la base), pikepdf/qpdf (XMP, chiffrement, flux d'objets, droits d'usage), pyHanko (signatures et
révisions incrémentales). Les signatures viennent d'une clé jetable, tenue en mémoire et jamais écrite ; seul le
certificat est gardé, racine de confiance du juge de P6 (tools/check_p6.py du prototype, qui entrera avec son test).

plan.json fixe AVANT toute mesure, pour chaque cas (une entrée, une ouverture, une modification), ce que la règle de
choix exige (D-049 ; prototype, docs/phase1/P6-enregistrement.md § Règle de choix) : enregistrement complet ou
incrémental, avec ses avertissements et le sort du chiffrement, ou refus et sa raison. La règle est écrite ici une
seule fois, sur les faits que ce script connaît de chaque entrée ; le moteur l'implémente de son côté, sur ce qu'il
lit ; le contrôle compare. Chaque fait déclaré est relu sur le fichier avant que le plan soit écrit, puis recoupé avec
FACTS.json (lu par qpdf) : un écart arrête le script.
"""
from __future__ import annotations

import hashlib
import io
import json
import re
import sys
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from enum import Enum
from importlib.metadata import version
from pathlib import Path

import pikepdf
from pyhanko.pdf_utils import generic
from pyhanko.pdf_utils.incremental_writer import IncrementalPdfFileWriter
from pyhanko.pdf_utils.reader import PdfFileReader
from pyhanko.sign import fields, signers
from pyhanko.sign.validation import validate_pdf_signature
from pyhanko_certvalidator import ValidationContext
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
import check_corpus_fonts  # noqa: E402
from make_corpus import (  # noqa: E402 - le corpus de base : mots de passe, chiffrés, clé jetable, faits
    ENCRYPTED, OWNER_PW, PASSWORDS, RIGHTS, USER_PW, Known, Signing, corpus_facts, known_of, throwaway_signing,
    write_facts_json)

# --- Ce que le plan demande -----------------------------------------------------------------------------------------


class Kind(Enum):
    """Les cinq genres de modification (§ Règle de choix), nommés comme dans le moteur."""

    ANNOTATE = "ANNOTATE"  # une note de P1 (Markup.addNote)
    FILL = "FILL"  # un champ texte, par le FormFiller de P2
    METADATA = "METADATA"  # l'auteur, dans /Info et le XMP
    ROTATE = "ROTATE"  # un quart de tour d'une page
    DRAW = "DRAW"  # un rectangle plein dessiné sur une page


# Les paramètres de chaque genre, lus par le moteur et par le contrôle : un seul endroit.
MODIFICATIONS = {
    # x, y : le coin haut gauche de l'icône de la note, en points PDF.
    Kind.ANNOTATE: {"page": 0, "x": 60, "y": 420, "text": "Note ajoutée par P6", "color": [1.0, 0.8, 0.0]},
    Kind.FILL: {"value": "Valeur écrite par P6"},
    Kind.METADATA: {"author": "Auteur écrit par P6"},
    Kind.ROTATE: {"page": 0, "degrees": 90},
    # rect : [gauche, bas, largeur, hauteur], en points PDF ; couleurs RVB de 0 à 1.
    Kind.DRAW: {"page": 0, "rect": [60, 60, 200, 40], "color": [0.85, 0.1, 0.1]},
}

# Le droit qui permet chaque genre à qui n'a ouvert qu'avec le mot de passe utilisateur (ISO 32000-1, table 22), nommé
# comme pikepdf.Permissions, que qpdf lit selon la révision du chiffrement (en R2, l'assemblage relève du bit 4, pas
# du bit 11). Un genre est permis si l'UN de ses droits l'est : remplir relève du bit 9 ou du bit 6.
PERMITTED_BY = {
    Kind.ANNOTATE: ("modify_annotation",),
    Kind.FILL: ("modify_form", "modify_annotation"),
    Kind.METADATA: ("modify_other",),
    Kind.ROTATE: ("modify_assembly",),
    Kind.DRAW: ("modify_other",),
}
PERMISSION_NAMES = RIGHTS  # les huit droits, nommés comme pikepdf.Permissions (make_corpus.py)

# --- Faits de chaque entrée -----------------------------------------------------------------------------------------


@dataclass(frozen=True)
class Encryption:
    user: str
    owner: str
    revision: int  # R du dictionnaire /Encrypt
    forbidden: frozenset[str]  # droits refusés à l'utilisateur, noms de PERMISSION_NAMES

    def both_passwords_known(self, opening: str | None) -> bool:
        """Rechiffrer en entier demande les deux mots de passe. Ouvert par l'utilisateur, le propriétaire est inconnu ;
        ouvert par le propriétaire, l'utilisateur se retrouve en R2 à R4 (il est chiffré dans /O), ou s'il est vide
        ou égal à celui du propriétaire (le moteur essaie les deux) ; en R5 et R6, /O et /U ne sont que des
        empreintes : sinon, il est perdu (EncryptionFacts.kt)."""
        return opening == "owner" and (self.revision <= 4 or self.user in ("", self.owner))


@dataclass(frozen=True)
class Facts:
    """Ce que le producteur sait d'une entrée : chaque fait est relu sur le fichier par `check_facts`."""

    fields: tuple[str, ...] = ()  # champs texte que le plan remplit
    signatures: int = 0  # champs signature remplis
    certification: int | None = None  # P de /DocMDP
    locked: frozenset[str] = frozenset()  # champs verrouillés par une signature (FieldMDP)
    usage_rights: bool = False  # /Perms /UR3 (droits d'usage d'Adobe), sans signature d'auteur
    broken_structure: bool = False  # le dernier startxref ne désigne pas une table de références
    encryption: Encryption | None = None
    revisions: int = 1
    sentinels: tuple[str, ...] = ()  # chaînes des révisions antérieures, absentes de la dernière


@dataclass(frozen=True)
class Source:
    name: str  # chemin dans corpus/
    facts: Facts
    producer: str
    purpose: str


@dataclass(frozen=True)
class Case:
    source: Source
    kind: Kind
    field: str | None = None
    opening: str | None = None  # "user" ou "owner" pour une entrée chiffrée

    @property
    def id(self) -> str:
        stem = Path(self.source.name).stem
        parts = [stem, self.kind.value.lower() + (f"-{self.field}" if self.field else "")]
        return "--".join(parts + ([self.opening] if self.opening else []))

    @property
    def password(self) -> str | None:
        encryption = self.source.facts.encryption
        if encryption is None:
            return None
        return encryption.user if self.opening == "user" else encryption.owner


# --- La règle de choix (§ Règle de choix, tableau), écrite une seule fois ------------------------------------------


def expected(case: Case) -> dict:
    """Le résultat que la règle exige pour un cas. L'ordre des refus est celui de la règle : un droit refusé par le
    chiffrement, puis la certification, puis le verrou d'un champ ; une structure à réparer interdit l'ajout, et
    un document chiffré ne se réécrit en entier que si l'on tient ses deux mots de passe."""
    facts, kind, encryption = case.source.facts, case.kind, case.source.facts.encryption
    if encryption and case.opening == "user" and all(right in encryption.forbidden for right in PERMITTED_BY[kind]):
        return {"mode": "refused", "reason": "permission", "permission": PERMITTED_BY[kind][0]}
    if facts.certification is not None and not certification_allows(facts.certification, kind):
        return {"mode": "refused", "reason": "certification", "p": facts.certification}
    if kind is Kind.FILL and case.field in facts.locked:
        return {"mode": "refused", "reason": "locked_field", "field": case.field}
    rewritable = encryption is None or encryption.both_passwords_known(case.opening)
    if facts.broken_structure:
        if not rewritable:  # ni ajout sûr, ni rechiffrement avec les mêmes mots de passe
            return {"mode": "refused", "reason": "broken_structure"}
        return outcome("full", rewrite_warnings(facts, "signature_lost"), "reencrypted" if encryption else "none")
    if facts.signatures:
        return outcome("incremental", ["signed"], "kept" if encryption else "none")
    if not rewritable:
        return outcome("incremental", [], "kept")
    return outcome("full", rewrite_warnings(facts, None), "reencrypted" if encryption else "none")


def rewrite_warnings(facts: Facts, lost: str | None) -> list[str]:
    """Ce qu'une réécriture fait perdre : la signature ([lost], si l'entrée est signée), les droits d'usage."""
    return ([lost] if lost and facts.signatures else []) + (["usage_rights_removed"] if facts.usage_rights else [])


def certification_allows(p: int, kind: Kind) -> bool:
    """ISO 32000-1 § 12.8.2.2 : P = 1 rien ; P = 2 remplir (et signer) ; P = 3 remplir et annoter."""
    return (p == 2 and kind is Kind.FILL) or (p == 3 and kind in (Kind.FILL, Kind.ANNOTATE))


def outcome(mode: str, warnings: list[str], encryption: str) -> dict:
    return {"mode": mode, "warnings": warnings, "encryption": encryption}


# --- Fichiers produits ----------------------------------------------------------------------------------------------

CERTIFICATE = "certificat-corpus.crt"  # PEM ; pas « .pem », que le .gitignore du dépôt ignore (forme des clés)
ORIGINAL_AUTHOR = "Auteur d'origine"
SENTINEL_AUTHOR, SENTINEL_VALUE, SENTINEL_NOTE = "SENTINELLE-AUTEUR-P6", "SENTINELLE-VALEUR-P6", "SENTINELLE-NOTE-P6"
REVISED_AUTHOR, REVISED_VALUE = "Auteur de la seconde révision", "Valeur de la seconde révision"
BASE_FIELDS = ("libre", "verrouille")
FIELD_SIZE = (300, 22)


def base_document(author: str, libre: str, note: str | None = None) -> bytes:
    """Deux pages de texte (Helvetica, non embarquée), deux champs texte, un lien, deux signets et le XMP de l'auteur :
    tout ce qu'un enregistrement doit garder. [note] : une note de plus, page 1."""
    buffer = io.BytesIO()
    page = canvas.Canvas(buffer, pagesize=A4)
    page.setAuthor(author)
    page.setTitle("Corpus P6")
    page.bookmarkPage("p1")
    page.addOutlineEntry("Première page", "p1", level=0)
    page.setFont("Helvetica-Bold", 16)
    page.drawString(72, 780, "Document de travail du corpus P6")
    page.setFont("Helvetica", 12)
    page.drawString(72, 750, "Selon le fichier, ce document est signé, certifié, verrouillé ou chiffré.")
    page.drawString(72, 712, "Champ libre :")
    page.acroForm.textfield(name="libre", x=200, y=705, width=FIELD_SIZE[0], height=FIELD_SIZE[1], value=libre,
                            forceBorder=True)
    page.drawString(72, 672, "Champ verrouillé :")
    page.acroForm.textfield(name="verrouille", x=200, y=665, width=FIELD_SIZE[0], height=FIELD_SIZE[1],
                            value="Valeur que la signature verrouille", forceBorder=True)
    page.drawString(72, 630, "Lien vers example.org")
    page.linkURL("https://example.org/", (72, 626, 210, 642), relative=0)
    if note is not None:
        page.textAnnotation(note, Rect=(500, 740, 520, 760))
    page.showPage()
    page.bookmarkPage("p2")
    page.addOutlineEntry("Seconde page", "p2", level=0)
    page.setFont("Helvetica", 12)
    page.drawString(72, 780, "Seconde page : elle porte le second signet.")
    page.showPage()
    page.save()
    with pikepdf.open(io.BytesIO(buffer.getvalue())) as pdf:
        with pdf.open_metadata(set_pikepdf_as_editor=False) as meta:
            meta.load_from_docinfo(pdf.docinfo)
        return saved(pdf)


def saved(pdf: pikepdf.Pdf, **options) -> bytes:
    buffer = io.BytesIO()
    pdf.save(buffer, **options)
    return buffer.getvalue()


def incremental(source: bytes, change: Callable[[IncrementalPdfFileWriter], None],
                password: str | None = None) -> bytes:
    """Une révision ajoutée par pyHanko ; [change] modifie le document par son écrivain."""
    writer = IncrementalPdfFileWriter(io.BytesIO(source), strict=False)
    if password is not None:
        writer.encrypt(password)
    change(writer)
    buffer = io.BytesIO()
    writer.write(buffer)
    return buffer.getvalue()


def sign(source: bytes, signing: Signing, field: str, password: str | None = None, certify: int | None = None,
         lock: tuple[str, ...] = ()) -> bytes:
    """Une signature invisible dans un nouveau champ [field], ajoutée en incrémental."""
    writer = IncrementalPdfFileWriter(io.BytesIO(source), strict=False)
    if password is not None:
        writer.encrypt(password)
    meta = signers.PdfSignatureMetadata(field_name=field, certify=certify is not None,
                                        docmdp_permissions=fields.MDPPerm(certify or 2))
    spec = fields.SigFieldSpec(field, field_mdp_spec=fields.FieldMDPSpec(fields.FieldMDPAction.INCLUDE,
                                                                         fields=list(lock))) if lock else None
    buffer = io.BytesIO()
    signers.sign_pdf(writer, meta, signer=signing.signer, output=buffer, new_field_spec=spec)
    return buffer.getvalue()


def revise(writer: IncrementalPdfFileWriter) -> None:
    """La seconde révision de l'historique : nouvel auteur (/Info et XMP, par pyHanko), nouvelle valeur et nouvelle
    apparence du champ libre, note retirée de la page. Les sentinelles ne restent que dans la première."""
    writer.document_meta.author = REVISED_AUTHOR
    field = field_named(writer, "libre")
    old_appearance = field["/AP"]["/N"]
    appearance = generic.StreamObject({
        generic.NameObject("/Type"): generic.NameObject("/XObject"),
        generic.NameObject("/Subtype"): generic.NameObject("/Form"),
        generic.NameObject("/BBox"): generic.ArrayObject([generic.NumberObject(v) for v in (0, 0, *FIELD_SIZE)]),
        generic.NameObject("/Resources"): old_appearance["/Resources"],
    }, stream_data=b"/Tx BMC q BT /Helv 12 Tf 0 g 2 6 Td (" + REVISED_VALUE.encode("cp1252") + b") Tj ET Q EMC")
    field["/V"] = field["/DV"] = generic.TextStringObject(REVISED_VALUE)  # reportlab écrit aussi la valeur en /DV
    field["/AP"] = generic.DictionaryObject({generic.NameObject("/N"): writer.add_object(appearance)})
    writer.update_container(field)
    page = writer.root["/Pages"]["/Kids"][0].get_object()
    page["/Annots"] = generic.ArrayObject(
        ref for ref in page["/Annots"] if ref.get_object().get("/Contents") != SENTINEL_NOTE)
    writer.update_container(page)


def add_usage_rights(source: bytes) -> bytes:
    """/Perms /UR3 comme l'écrit Acrobat pour étendre les droits de Reader : un dictionnaire de signature qui n'est
    celui d'aucun champ. Son contenu est factice : la règle lit la structure, pas la validité."""
    with pikepdf.open(io.BytesIO(source)) as pdf:
        params = pikepdf.Dictionary(
            Type=pikepdf.Name.TransformParams, V=pikepdf.Name("/2.2"),
            Annots=pikepdf.Array([pikepdf.Name.Create, pikepdf.Name.Delete, pikepdf.Name.Modify]),
            Form=pikepdf.Array([pikepdf.Name.FillIn]), Document=pikepdf.Array([pikepdf.Name.FullSave]))
        signature = pdf.make_indirect(pikepdf.Dictionary(
            Type=pikepdf.Name.Sig, Filter=pikepdf.Name("/Adobe.PPKLite"),
            SubFilter=pikepdf.Name("/adbe.pkcs7.detached"), Name=pikepdf.String("ARE Acrobat Product v8.0 P23"),
            M=pikepdf.String("D:20261207120000Z"),
            Reference=pikepdf.Array([pikepdf.Dictionary(Type=pikepdf.Name.SigRef, TransformMethod=pikepdf.Name.UR3,
                                                        TransformParams=params)]),
            ByteRange=pikepdf.Array([0, 0, 0, 0]), Contents=pikepdf.String(bytes(256))))
        pdf.Root.Perms = pikepdf.Dictionary(UR3=signature)
        return saved(pdf)


def break_startxref(data: bytes) -> bytes:
    """Le dernier startxref déplacé de 17 octets : il ne désigne plus le début d'une table (vérifié par
    `structure_ok`)."""
    head, tail = data.rsplit(b"startxref", 1)
    offset = int(tail.split()[0])
    return head + b"startxref" + tail.replace(str(offset).encode(), str(offset + 17).encode(), 1)


def structure_ok(data: bytes) -> bool:
    """Le dernier startxref désigne une table `xref` ou un flux /Type /XRef. Lecture du producteur ; le moteur a la
    sienne (StructureCheck), qui suit aussi les /Prev."""
    offset = int(data.rsplit(b"startxref", 1)[1].split()[0])
    window = data[offset:offset + 1024]
    return window.startswith(b"xref") or re.match(rb"\d+\s+\d+\s+obj\s*<<.*?/Type\s*/XRef", window, re.S) is not None


@dataclass
class Corpus:
    """Les entrées de P6 : celles que ce script produit, et celles du corpus de base qu'il reprend."""

    phase0: Path
    out: Path
    signing: Signing

    def produce(self) -> list[Source]:
        base = base_document(ORIGINAL_AUTHOR, "Valeur libre d'origine")
        approval = sign(base, self.signing, "Signature1")
        encrypted_base = with_encryption(base)
        historique = incremental(base_document(SENTINEL_AUTHOR, SENTINEL_VALUE, SENTINEL_NOTE), revise)
        produced = {
            "approbation.pdf": (approval, "une signature d'approbation (sans certification), champs libres"),
            **{f"certifie-p{p}.pdf": (sign(base, self.signing, "Signature1", certify=p),
                                      f"certification DocMDP P = {p}") for p in (1, 2, 3)},
            "deux-signatures.pdf": (sign(approval, self.signing, "Signature2"),
                                    "deux signatures d'approbation, deux révisions signées"),
            "champ-verrouille.pdf": (sign(base, self.signing, "Signature1", lock=("verrouille",)),
                                     "signature qui verrouille le champ « verrouille » (FieldMDP), pas « libre »"),
            "signe-chiffre.pdf": (sign(encrypted_base, self.signing, "Signature1", password=OWNER_PW),
                                  f"AES-256 (R6 ; « {USER_PW} » / « {OWNER_PW} »), puis signé"),
            "signe-flux-objets.pdf": (sign(with_object_streams(base), self.signing, "Signature1"),
                                      "flux d'objets et table en flux, puis signé"),
            "signe-xref-faux.pdf": (break_startxref(incremental(approval, fill_after_signing)),
                                    "signé, puis une révision non signée dont le startxref est faux"),
            "champ-signature-vide.pdf": (incremental(base, empty_signature_field),
                                         "un champ signature jamais signé : le document n'est pas signé"),
            "ur3-seul.pdf": (add_usage_rights(base), "/Perms /UR3 (droits d'usage d'Adobe), sans signature d'auteur"),
            "historique.pdf": (historique, "deux révisions : la première porte les sentinelles (auteur, valeur, note), "
                                           "la seconde les remplace ou les retire"),
            "chiffre-xref-faux.pdf": (break_startxref((self.phase0 / "chiffre-aes-128.pdf").read_bytes()),
                                      "chiffre-aes-128 dont le startxref est faux"),
        }
        for name, (data, _) in produced.items():
            (self.out / name).write_bytes(data)
        (self.out / CERTIFICATE).write_bytes(self.signing.pem)
        return [source(f"p6/{name}", purpose, producer_of(name)) for name, (_, purpose) in produced.items()]


def with_encryption(source: bytes) -> bytes:
    with pikepdf.open(io.BytesIO(source)) as pdf:
        return saved(pdf, encryption=pikepdf.Encryption(user=USER_PW, owner=OWNER_PW, R=6))


def with_object_streams(source: bytes) -> bytes:
    with pikepdf.open(io.BytesIO(source)) as pdf:
        return saved(pdf, object_stream_mode=pikepdf.ObjectStreamMode.generate)


def fill_after_signing(writer: IncrementalPdfFileWriter) -> None:
    """Une révision non signée : le champ libre rempli après la signature (seule, une métadonnée changée n'écrit
    aucune révision : pyHanko n'écrit que des objets marqués)."""
    field = field_named(writer, "libre")
    field["/V"] = generic.TextStringObject("Rempli après la signature")
    writer.update_container(field)


def field_named(writer: IncrementalPdfFileWriter, name: str) -> generic.DictionaryObject:
    return next(ref.get_object() for ref in writer.root["/AcroForm"]["/Fields"] if ref.get_object()["/T"] == name)


def empty_signature_field(writer: IncrementalPdfFileWriter) -> None:
    fields.append_signature_field(writer, fields.SigFieldSpec("Signature1", box=(300, 60, 520, 110)))


def producer_of(name: str) -> str:
    if name in ("ur3-seul.pdf",):
        return "reportlab + pikepdf/qpdf"
    if name == "chiffre-xref-faux.pdf":
        return "make_corpus.py + script"
    return f"reportlab + pikepdf/qpdf + pyHanko {version('pyHanko')}"


# --- Les faits de chaque entrée, et les cas ------------------------------------------------------------------------

BASE = dict(fields=BASE_FIELDS)
ALL_RIGHTS_BUT_ASSEMBLY = frozenset({"modify_assembly"})  # pikepdf.Permissions() par défaut
FACTS = {
    "p6/approbation.pdf": Facts(**BASE, signatures=1, revisions=2),
    "p6/certifie-p1.pdf": Facts(**BASE, signatures=1, certification=1, revisions=2),
    "p6/certifie-p2.pdf": Facts(**BASE, signatures=1, certification=2, revisions=2),
    "p6/certifie-p3.pdf": Facts(**BASE, signatures=1, certification=3, revisions=2),
    "p6/deux-signatures.pdf": Facts(**BASE, signatures=2, revisions=3),
    "p6/champ-verrouille.pdf": Facts(**BASE, signatures=1, locked=frozenset({"verrouille"}), revisions=2),
    "p6/signe-chiffre.pdf": Facts(**BASE, signatures=1, revisions=2,
                                  encryption=Encryption(USER_PW, OWNER_PW, 6, ALL_RIGHTS_BUT_ASSEMBLY)),
    "p6/signe-flux-objets.pdf": Facts(**BASE, signatures=1, revisions=2),
    "p6/signe-xref-faux.pdf": Facts(**BASE, signatures=1, broken_structure=True, revisions=3),
    "p6/champ-signature-vide.pdf": Facts(**BASE, revisions=2),
    "p6/ur3-seul.pdf": Facts(**BASE, usage_rights=True),
    "p6/historique.pdf": Facts(**BASE, revisions=2, sentinels=(SENTINEL_AUTHOR, SENTINEL_VALUE, SENTINEL_NOTE)),
    "p6/chiffre-xref-faux.pdf": Facts(broken_structure=True,
                                      encryption=Encryption(USER_PW, OWNER_PW, 4, ALL_RIGHTS_BUT_ASSEMBLY)),
    # Repris du corpus de base (tools/make_corpus.py) ; les chiffrés tels qu'il les déclare.
    "texte-latin.pdf": Facts(),
    "formulaire.pdf": Facts(fields=("nom",)),
    "annotations.pdf": Facts(),
    "signets.pdf": Facts(),
    "rotation-crop.pdf": Facts(),
    "flux-objets.pdf": Facts(),
    "signe-certificat.pdf": Facts(signatures=1, revisions=2),
    **{spec.name: Facts(encryption=Encryption(spec.user, OWNER_PW, spec.revision, spec.refused))
       for spec in ENCRYPTED},
}
REUSED = {name for name in FACTS if not name.startswith("p6/")}


def source(name: str, purpose: str, producer: str) -> Source:
    return Source(name, FACTS[name], producer, purpose)


def cases(sources: dict[str, Source]) -> list[Case]:
    """Chaque ligne de la règle exercée au moins une fois, et chaque entrée par les genres qui la concernent."""
    everything = (Kind.ANNOTATE, Kind.FILL, Kind.METADATA, Kind.ROTATE, Kind.DRAW)

    def of(name: str, kinds=everything, field: str | None = "libre", openings=(None,)) -> list[Case]:
        return [Case(sources[name], kind, field if kind is Kind.FILL else None, opening)
                for opening in openings for kind in kinds]

    no_fill = (Kind.ANNOTATE, Kind.METADATA, Kind.ROTATE, Kind.DRAW)
    result = [
        *of("p6/approbation.pdf"), *of("p6/certifie-p1.pdf"), *of("p6/certifie-p2.pdf"), *of("p6/certifie-p3.pdf"),
        *of("p6/deux-signatures.pdf", (Kind.FILL, Kind.ANNOTATE)),
        *of("p6/champ-verrouille.pdf", (Kind.FILL, Kind.ANNOTATE)),
        *of("p6/champ-verrouille.pdf", (Kind.FILL,), field="verrouille"),
        *of("p6/signe-chiffre.pdf", (Kind.FILL,), openings=("user",)),
        *of("p6/signe-chiffre.pdf", (Kind.ANNOTATE,), openings=("owner",)),
        *of("p6/signe-flux-objets.pdf", (Kind.FILL, Kind.METADATA)),
        *of("p6/signe-xref-faux.pdf", (Kind.ANNOTATE,)),
        *of("p6/champ-signature-vide.pdf", (Kind.FILL, Kind.ANNOTATE)),
        *of("p6/ur3-seul.pdf", (Kind.FILL, Kind.ANNOTATE)),
        *of("p6/historique.pdf", (Kind.METADATA, Kind.FILL, Kind.ANNOTATE)),
        *of("p6/chiffre-xref-faux.pdf", (Kind.ANNOTATE,), openings=("user", "owner")),
        *of("texte-latin.pdf", no_fill),
        *of("formulaire.pdf", (Kind.FILL, Kind.ANNOTATE), field="nom"),
        *of("annotations.pdf", (Kind.ANNOTATE,)),
        *of("signets.pdf", (Kind.ROTATE, Kind.METADATA)),
        *of("rotation-crop.pdf", (Kind.ROTATE, Kind.DRAW)),
        *of("flux-objets.pdf", (Kind.ANNOTATE, Kind.METADATA)),
        *of("signe-certificat.pdf", (Kind.ANNOTATE, Kind.METADATA)),
        *[case for name in ("chiffre-rc4-40.pdf", "chiffre-rc4-128.pdf", "chiffre-aes-128.pdf", "chiffre-aes-256.pdf",
                            "chiffre-aes-256-r5.pdf")
          for case in of(name, (Kind.ANNOTATE, Kind.ROTATE), openings=("user",))
          + of(name, (Kind.METADATA,), openings=("owner",))],
        *of("chiffre-proprietaire-seul.pdf", no_fill, openings=("user",)),
        *of("chiffre-proprietaire-seul.pdf", (Kind.METADATA,), openings=("owner",)),
    ]
    ids = [case.id for case in result]
    if len(ids) != len(set(ids)):
        raise ValueError(f"cas en double : {sorted({i for i in ids if ids.count(i) > 1})}")
    return result


# --- Relecture des faits sur les fichiers ---------------------------------------------------------------------------


class Mismatch(Exception):
    """Un fait déclaré que le fichier ne porte pas."""


def check_facts(path: Path, item: Source, signing: Signing) -> None:
    data = path.read_bytes()
    facts = item.facts
    expect(data.count(b"%%EOF") == facts.revisions, item, f"{data.count(b'%%EOF')} révisions")
    expect(structure_ok(data) != facts.broken_structure, item, "structure")
    password = facts.encryption.user if facts.encryption else ""
    with pikepdf.open(io.BytesIO(data), password=password) as pdf:
        names = {str(f.T): f for f in pdf.Root.AcroForm.Fields} if "/AcroForm" in pdf.Root else {}
        for name in facts.fields:
            expect(name in names and names[name].get("/FT") == pikepdf.Name.Tx, item, f"champ texte {name}")
        perms = pdf.Root.get("/Perms", pikepdf.Dictionary())
        expect(("/UR3" in perms) == facts.usage_rights, item, "/Perms /UR3")
        if facts.encryption:
            expect(pdf.encryption.R == facts.encryption.revision, item, f"R = {pdf.encryption.R}")
            refused = {right for right in PERMISSION_NAMES if not getattr(pdf.allow, right)}
            expect(refused == facts.encryption.forbidden, item, f"droits refusés {sorted(refused)}")
        # Tout en clair (flux décodés, rien de rechiffré) : sans compress_streams=False, pikepdf recompresse les flux
        # malgré qdf, et une sentinelle dans un flux échapperait (vu par un sabotage de P6, 2026-12-07).
        current = saved(pdf, qdf=True, compress_streams=False, encryption=False,
                        object_stream_mode=pikepdf.ObjectStreamMode.disable,
                        stream_decode_level=pikepdf.StreamDecodeLevel.all)
    if facts.encryption:
        check_passwords(data, item)
    for sentinel in facts.sentinels:
        expect(sentinel.encode() in data, item, f"sentinelle {sentinel} absente de l'historique")
        expect(sentinel.encode() not in current, item, f"sentinelle {sentinel} dans la dernière révision")
    if not facts.broken_structure:
        check_signatures(data, item, signing)


def check_passwords(data: bytes, item: Source) -> None:
    for password in (item.facts.encryption.user, item.facts.encryption.owner):
        pikepdf.open(io.BytesIO(data), password=password).close()
    try:
        pikepdf.open(io.BytesIO(data), password="mauvais").close()
    except pikepdf.PasswordError:
        return
    raise Mismatch(f"{item.name} : s'ouvre avec un mauvais mot de passe")


def check_signatures(data: bytes, item: Source, signing: Signing) -> None:
    """Chaque signature intacte, valide, de confiance (sauf signe-certificat.pdf, dont la clé du corpus de base n'a
    pas gardé son certificat : intacte et valide seulement) ; certification et verrou tels que déclarés."""
    reader = PdfFileReader(io.BytesIO(data), strict=False)
    if item.facts.encryption:
        reader.decrypt(item.facts.encryption.user)
    signatures = reader.embedded_signatures
    expect(len(signatures) == item.facts.signatures, item, f"{len(signatures)} signatures")
    ours = item.name.startswith("p6/")
    for embedded in signatures:
        context = ValidationContext(trust_roots=[signing.certificate] if ours else [embedded.signer_cert],
                                    allow_fetching=False)
        status = validate_pdf_signature(embedded, context)
        expect(status.intact and status.valid and status.trusted and status.docmdp_ok, item,
               f"{embedded.field_name} : {status.summary()}")
        level = embedded.docmdp_level
        expect((level.value if level else None) == item.facts.certification, item, f"DocMDP {level}")
        locked = frozenset(embedded.fieldmdp.fields) if embedded.fieldmdp else frozenset()
        expect(locked == item.facts.locked, item, f"FieldMDP {sorted(locked)}")


def expect(condition: bool, item: Source, what: str) -> None:
    if not condition:
        raise Mismatch(f"{item.name} : {what}")


def cross_check(entry: dict, item: Source) -> list[str]:
    """FACTS.json, lu par qpdf, contre les faits que ce script déclare et que check_facts a relus (pikepdf,
    pyHanko) : deux lectures du même fichier doivent dire la même chose."""
    facts = item.facts
    declared = {"signatures": facts.signatures, "certification": facts.certification,
                "usage_rights": facts.usage_rights, "structure_sound": not facts.broken_structure}
    problems = [f"{item.name} : {key} déclaré {want!r}, FACTS.json {entry.get(key)!r}"
                for key, want in declared.items() if entry.get(key) != want]
    read = entry.get("encryption")
    if facts.encryption is None:
        held = read is None
    else:
        declared_encryption = {
            "filter": "Standard", "revision": facts.encryption.revision, "user": facts.encryption.user,
            "owner": facts.encryption.owner, "user_rights": sorted(set(PERMISSION_NAMES) - facts.encryption.forbidden)}
        held = read is not None and {key: read.get(key) for key in declared_encryption} == declared_encryption
    if not held:
        problems.append(f"{item.name} : chiffrement déclaré {facts.encryption}, FACTS.json {read}")
    return problems


def known(name: str) -> Known:
    """Ce que seul le générateur sait d'un fichier (FACTS.json) : pour p6, tiré des faits déclarés ci-dessus."""
    if not name.startswith("p6/"):
        return known_of(name)
    facts = FACTS[name]
    return Known(user=facts.encryption and facts.encryption.user, owner=facts.encryption and facts.encryption.owner,
                 structure_sound=not facts.broken_structure)


# --- Plan et manifeste ----------------------------------------------------------------------------------------------


def plan(all_cases: list[Case]) -> dict:
    return {
        "about": "Corpus de P6, produit par tools/make_corpus_p6.py ; règle : D-049 (pdf_tech_kotlin_proto, "
                 "docs/phase1/P6-enregistrement.md)",
        "certificate": f"p6/{CERTIFICATE}",
        "modifications": {kind.value: params for kind, params in MODIFICATIONS.items()},
        "cases": [{"id": case.id, "input": case.source.name, "opening": case.opening, "password": case.password,
                   "modification": case.kind.value, "field": case.field, "expected": expected(case)}
                  for case in all_cases],
        "merges": [{"id": "fusion-signets", "inputs": ["signets.pdf", "texte-latin.pdf", "signets.pdf"]}],
        "sentinels": {name: list(facts.sentinels) for name, facts in FACTS.items() if facts.sentinels},
    }


def manifest(files: dict[str, Path], sources: list[Source]) -> str:
    lines = ["nom\toctets\tsha256\tproducteur\tobjet"]
    for item in sources:
        data = files[item.name].read_bytes()
        lines.append(f"{Path(item.name).name}\t{len(data)}\t{hashlib.sha256(data).hexdigest()}\t{item.producer}\t"
                     f"{item.purpose}")
    return "\n".join(lines) + "\n"


def base_names(phase0: Path) -> list[str]:
    """Les fichiers du corpus de base, tels que son MANIFEST.tsv les liste."""
    lines = (phase0 / "MANIFEST.tsv").read_text(encoding="utf-8").splitlines()[1:]
    return [line.split("\t", 1)[0] for line in lines if line]


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    phase0, out = Path(sys.argv[1]), Path(sys.argv[2])
    if out.resolve() != (phase0 / "p6").resolve():  # les entrées s'appellent « p6/… » dans plan.json et FACTS.json
        print(f"le second dossier doit être {phase0 / 'p6'}")
        return 2
    out.mkdir(parents=True, exist_ok=False)  # un corpus se régénère en entier, dans un dossier neuf
    signing = throwaway_signing("Corpus P6 de PDF Tech (essai, clé jetable)")
    produced = Corpus(phase0, out, signing).produce()
    reused = [source(name, "repris du corpus de base", "tools/make_corpus.py") for name in sorted(REUSED)]
    files = {item.name: out / Path(item.name).name for item in produced}
    files.update({item.name: phase0 / item.name for item in reused})
    sources = {item.name: item for item in produced + reused}
    failures = []
    for item in sources.values():
        try:
            check_facts(files[item.name], item, signing)
        except Mismatch as mismatch:
            failures.append(str(mismatch))
    # Les faits de tout le corpus (base et p6), relus par qpdf, recoupés avec ce que ce script déclare.
    facts, problems = corpus_facts(phase0, base_names(phase0) + [item.name for item in produced], known)
    failures += problems
    failures += [problem for name, item in sources.items() if name in facts
                 for problem in cross_check(facts[name], item)]
    if failures:
        print("Faits non tenus :\n  " + "\n  ".join(failures))
        return 1
    all_cases = cases(sources)
    # LF partout, comme le veut .gitattributes (sous Windows, write_text écrirait CRLF).
    (out / "plan.json").write_text(json.dumps(plan(all_cases), ensure_ascii=False, indent=1) + "\n", encoding="utf-8",
                                   newline="\n")
    (out / "MANIFEST.tsv").write_text(manifest(files, produced), encoding="utf-8", newline="\n")
    problems = write_facts_json(phase0, facts)
    reports = check_corpus_fonts.check([out], PASSWORDS, root=phase0)
    problems += [f"garde des polices : {report.path.name} refusé" for report in reports if not report.ok]
    if problems:
        print("Échecs :\n  " + "\n  ".join(problems))
        return 1
    modes = Counter(expected(case)["mode"] for case in all_cases)
    print(f"{len(produced)} fichiers produits, {len(reused)} repris ; faits relus et recoupés ; FACTS.json : "
          f"{len(facts)} fichiers ; {len(all_cases)} cas : {dict(modes)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
