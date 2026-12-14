"""Produit le corpus de P6 (« Enregistrer un PDF modifié ») : les PDF de corpus/p6/, certificat-corpus.crt, plan.json
et MANIFEST.tsv ; puis réécrit corpus/FACTS.json avec les faits de tout le corpus, base et p6.

Recopié de pdf_tech_kotlin_proto, tools/make_corpus_p6.py, commit 6450d40. Écarts : le cas tiré d'une sortie de
PDF Tech 1.13.7 (`sorties-1137/`, produite sur un émulateur, qu'aucun script ne refait) est retiré ; le certificat
s'appelle `.crt` (le `.gitignore` du dépôt ignore tout `*.pem`, forme des clés) ; FACTS.json et la garde des polices
(D-054) sont ajoutés. Puis, après la relecture adverse de l'étape 2.3 (pdf_tech_kotlin_proto, docs/03-ARCHITECTURE.md
§5 et §17, D-056) : un cas peut porter plusieurs genres (un enregistrement de la visionneuse en mêle) ; le plan dit
tous les refus, puis les conséquences à accepter et les avis ; « signé » veut dire un champ signé ou une
certification ; « ajouts seulement » sans signature et le verrou d'une signature d'approbation sont lus ; huit
fichiers et leurs cas départagent ce que les 74 cas de P6 ne départageaient pas.

Usage :
    python -I -X utf8 tools/make_corpus_p6.py corpus corpus/p6

Le premier dossier est le corpus de base (tools/make_corpus.py), dont des fichiers sont repris tels quels ; le
second, neuf, reçoit ce que ce script produit. Règle du corpus : aucun fichier n'est produit par PdfBox. Producteurs :
reportlab (la base), pikepdf/qpdf (XMP, chiffrement, flux d'objets, droits d'usage), pyHanko (signatures et
révisions incrémentales), ce script octet pour octet (une table hybride, que ni qpdf ni pyHanko n'écrivent ; des
startxref faux). Les signatures viennent d'une clé jetable, tenue en mémoire et jamais écrite ; seul le
certificat est gardé, racine de confiance du juge de P6 (tools/check_p6.py du prototype, qui entrera avec son test).

plan.json fixe AVANT toute mesure, pour chaque cas (une entrée, une ouverture, un ou plusieurs genres de
modification), ce que la règle de choix exige (D-049, D-056 ; prototype, docs/phase1/P6-enregistrement.md § Règle de
choix) : enregistrement complet ou incrémental, avec ses conséquences à accepter, ses avis et le sort du chiffrement,
ou tous ses refus. La règle est écrite ici une
seule fois, sur les faits que ce script connaît de chaque entrée ; le moteur l'implémente de son côté, sur ce qu'il
lit ; le contrôle compare. Chaque fait déclaré est relu sur le fichier avant que le plan soit écrit, puis recoupé avec
FACTS.json (lu par qpdf) : un écart arrête le script.
"""
from __future__ import annotations

import hashlib
import io
import itertools
import json
import re
import sys
import zlib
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
from corpus_passwords import TABS_PW  # noqa: E402
from make_corpus import (  # noqa: E402 - le corpus de base : mots de passe, chiffrés, clé jetable, faits
    CERTAIN_USER_BYTES, ENCRYPTED, LAST_RC4_REVISION, OWNER_PW, PASSWORDS, RIGHTS, USER_PW, Known, Signing,
    corpus_facts, keeps_passwords, known_of, throwaway_signing, write_facts_json)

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
        ouvert par le propriétaire, l'utilisateur se retrouve en R2 à R4 (il est chiffré dans /O) s'il fait au plus 30
        octets (au-delà, le remplissage ne le délimite plus) ; en R5 et R6, /O et /U ne sont que des empreintes : il
        se retrouve s'il est vide ou égal à celui du propriétaire (le moteur essaie les deux), sinon il est perdu
        (EncryptionFacts.kt)."""
        if opening != "owner":
            return False
        if self.revision <= LAST_RC4_REVISION:
            return len(self.user.encode("latin-1")) <= CERTAIN_USER_BYTES
        return self.user in ("", self.owner)

    def reencryptable(self, opening: str | None) -> bool:
        """Les deux mots de passe connus, et que le rechiffrement en AES-256 garde tels quels (D-057) : sinon, seul
        l'ajout garde le document tel qu'il est protégé."""
        return self.both_passwords_known(opening) and keeps_passwords(self.user, self.owner, self.revision)


@dataclass(frozen=True)
class Facts:
    """Ce que le producteur sait d'une entrée : chaque fait est relu sur le fichier par `check_facts`."""

    fields: tuple[str, ...] = ()  # champs texte que le plan remplit
    signatures: int = 0  # champs signature remplis (dans /Fields)
    certification: int | None = None  # P de /Perms /DocMDP
    signature_lock: int | None = None  # le P le plus strict des signatures d'approbation (/Lock /P, PDF 2.0)
    locked: frozenset[str] = frozenset()  # champs verrouillés par une signature (FieldMDP)
    usage_rights: bool = False  # /Perms /UR3 (droits d'usage d'Adobe)
    append_only: bool = False  # /AcroForm /SigFlags « ajouts seulement » (pyHanko le lève en signant)
    broken_structure: bool = False  # le dernier startxref ne désigne pas une table de références
    hybrid: bool = False  # une table classique dont le /XRefStm déclare des objets qu'elle n'a pas (lu par pyHanko)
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
    kinds: tuple[Kind, ...]  # dans l'ordre de Kind, celui où le moteur nomme les droits refusés
    field: str | None = None  # le champ que remplit FILL
    opening: str | None = None  # "user" ou "owner" pour une entrée chiffrée

    def __post_init__(self) -> None:
        if not self.kinds or list(self.kinds) != [kind for kind in Kind if kind in self.kinds]:
            raise ValueError(f"genres vides, en double ou dans le désordre : {self.kinds}")
        if (self.field is not None) != (Kind.FILL in self.kinds):
            raise ValueError(f"un champ va avec FILL, et seulement avec lui : {self.kinds}, {self.field}")

    @property
    def id(self) -> str:
        stem = Path(self.source.name).stem
        kinds = "+".join(kind.value.lower() + (f"-{self.field}" if kind is Kind.FILL else "") for kind in self.kinds)
        return "--".join([stem, kinds] + ([self.opening] if self.opening else []))

    @property
    def password(self) -> str | None:
        encryption = self.source.facts.encryption
        if encryption is None:
            return None
        return encryption.user if self.opening == "user" else encryption.owner


# --- La règle de choix (§ Règle de choix, tableau), écrite une seule fois ------------------------------------------


def expected(case: Case) -> dict:
    """Le résultat que la règle exige pour un cas : tous ses refus ; sinon le mode d'enregistrement, les conséquences
    à accepter, les avis et le sort du chiffrement.

    « Signé » : un champ signé ou une certification, une signature qu'une réécriture détruirait. Une structure à
    réparer se réécrit (l'ajout supposerait une chaîne saine) ; un document signé reçoit un ajout, qui garde la
    version signée ; un document « ajouts seulement » sans signature, ou chiffré sans ses deux mots de passe, aussi,
    et ce qu'il contenait reste lisible (historique gardé, à accepter) ; tout autre se réécrit. Les droits d'usage
    d'Adobe sont perdus dans tous les cas : retirés par une réécriture, invalidés par un ajout qui sort de ce qu'ils
    permettent."""
    reasons = refusals(case)
    if reasons:
        return {"mode": "refused", "reasons": reasons}
    facts, encryption = case.source.facts, case.source.facts.encryption
    signed = facts.signatures > 0 or facts.certification is not None
    lost = ["usage_rights_lost"] if facts.usage_rights else []
    rewritten, kept = ("reencrypted", "kept") if encryption else ("none", "none")
    if facts.broken_structure:
        return outcome("full", (["signature_lost"] if signed else []) + lost, [], rewritten)
    if signed:
        return outcome("incremental", lost, ["signed_revision_kept"], kept)
    if facts.append_only or not rewritable(case):
        return outcome("incremental", ["history_kept"] + lost, [], kept)
    return outcome("full", lost, [], rewritten)


def refusals(case: Case) -> list[dict]:
    """Tous les refus, dans l'ordre de la règle, chacun une fois : les droits que le chiffrement refuse à
    l'utilisateur (pour chaque genre qu'aucun de ses droits ne permet, le plus direct), la certification, le verrou
    d'une signature d'approbation, le champ écrit et verrouillé, puis une structure à réparer qui ne peut être
    réécrite : un mot de passe manque, ou les deux sont connus mais un rechiffrement ne les garderait pas."""
    facts, encryption = case.source.facts, case.source.facts.encryption
    reasons: list[dict] = []
    if encryption and case.opening == "user":
        for kind in case.kinds:
            reason = {"reason": "permission", "permission": PERMITTED_BY[kind][0]}
            if all(right in encryption.forbidden for right in PERMITTED_BY[kind]) and reason not in reasons:
                reasons.append(reason)
    for name, p in (("certification", facts.certification), ("signature_lock", facts.signature_lock)):
        if p is not None and not all(allows(p, kind) for kind in case.kinds):
            reasons.append({"reason": name, "allowed": allowed_changes(p)})
    if Kind.FILL in case.kinds and case.field in facts.locked:
        reasons.append({"reason": "locked_field", "field": case.field})
    if facts.broken_structure and not rewritable(case):
        known = encryption is not None and encryption.both_passwords_known(case.opening)
        reasons.append({"reason": "repair_cannot_keep_passwords" if known else "repair_needs_both_passwords"})
    return reasons


def rewritable(case: Case) -> bool:
    """Pas chiffré, ou chiffré, ouvert avec ses deux mots de passe, et qu'un rechiffrement garde tels quels : il peut
    être réécrit, rechiffré à l'identique."""
    encryption = case.source.facts.encryption
    return encryption is None or encryption.reencryptable(case.opening)


def allowed_changes(p: int) -> str:
    """Ce que permet le P d'une certification ou d'un verrou (ISO 32000-1 § 12.8.2.2, tableau 254), nommé comme
    AllowedChanges dans le moteur ; un P hors de 1 à 3 n'est pas conforme, et compte comme 1 (architecture R-15)."""
    return {2: "FORM_FILLING", 3: "FORM_FILLING_AND_ANNOTATIONS"}.get(p, "NONE")


def allows(p: int, kind: Kind) -> bool:
    """P = 1 rien ; P = 2 remplir (et signer) ; P = 3 remplir et annoter."""
    return (p == 2 and kind is Kind.FILL) or (p == 3 and kind in (Kind.FILL, Kind.ANNOTATE))


def outcome(mode: str, consequences: list[str], notices: list[str], encryption: str) -> dict:
    return {"mode": mode, "consequences": consequences, "notices": notices, "encryption": encryption}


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
         lock: tuple[str, ...] = (), lock_document: int | None = None) -> bytes:
    """Une signature invisible dans un nouveau champ [field], ajoutée en incrémental. [lock] : les champs qu'elle
    verrouille (FieldMDP) ; [lock_document] : le P qu'elle impose au document (PDF 2.0, /Lock /P ; pyHanko l'écrit
    aussi dans la transformation FieldMDP de la signature, comme Acrobat)."""
    if lock_document is not None and not lock:
        raise ValueError("le verrou du document s'écrit dans celui des champs")
    writer = IncrementalPdfFileWriter(io.BytesIO(source), strict=False)
    if password is not None:
        writer.encrypt(password)
    meta = signers.PdfSignatureMetadata(field_name=field, certify=certify is not None,
                                        docmdp_permissions=fields.MDPPerm(certify or lock_document or 2))
    spec = fields.SigFieldSpec(
        field, field_mdp_spec=fields.FieldMDPSpec(fields.FieldMDPAction.INCLUDE, fields=list(lock)),
        doc_mdp_update_value=fields.MDPPerm(lock_document) if lock_document is not None else None) if lock else None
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
        certified_restricted = sign(with_encryption(base, R=4, aes=True, allow=NO_ANNOTATING_NOR_FILLING),
                                    self.signing, "Signature1", password=OWNER_PW, certify=1)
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
            # Ce que les fichiers d'avant ne départageaient pas (relecture adverse de l'étape 2.3, D-056).
            "certifie-hors-formulaire.pdf": (
                incremental(sign(base, self.signing, "Signature1", certify=2), without_field("Signature1")),
                "certifié P = 2, puis une révision retire le champ signature de /Fields (son widget reste sur la "
                "page) : aucun champ signé, toujours certifié"),
            "ajouts-seulement.pdf": (with_append_only(base),
                                     "/SigFlags « ajouts seulement » sans aucune signature"),
            **{f"approbation-verrouillee-p{p}.pdf": (
                sign(base, self.signing, "Signature1", lock=("verrouille",), lock_document=p),
                f"signature d'approbation qui verrouille le champ « verrouille » et le document (/Lock /P {p}, PDF 2.0 ;"
                " transformation FieldMDP, Acrobat)") for p in (1, 2)},
            "signe-droits-usage.pdf": (sign(add_usage_rights(base), self.signing, "Signature1"),
                                       "/Perms /UR3 (droits d'usage d'Adobe), puis une signature d'approbation"),
            "certifie-chiffre.pdf": (certified_restricted, f"AES-128 (R4 ; « {USER_PW} » / « {OWNER_PW} » ; annoter "
                                                           "et remplir refusés à l'utilisateur), puis certifié P = 1"),
            "certifie-chiffre-xref-faux.pdf": (break_startxref(certified_restricted),
                                               "certifie-chiffre dont le startxref est faux"),
            "chiffre-aes256-xref-faux.pdf": (break_startxref(encrypted_base),
                                             f"AES-256 (R6 ; « {USER_PW} » / « {OWNER_PW} ») dont le startxref est "
                                             "faux : ouvert par le propriétaire, le mot de passe de l'utilisateur ne "
                                             "se retrouve pas"),
            # Deux mots de passe connus qu'un rechiffrement ne garderait pas (relecture adverse de l'étape 2.4, D-057).
            "chiffre-tabulations-xref-faux.pdf": (
                break_startxref(with_encryption(base, user=TABS_PW, R=4, aes=True)),
                "AES-128 (R4) dont le mot de passe utilisateur porte deux tabulations, que refuse le SASLprep d'un "
                "rechiffrement, et dont le startxref est faux : ouvert par le propriétaire, les deux mots de passe "
                "sont connus et ne se garderaient pas"),
            # Le chemin à deux tables de l'écrivain incrémental, jamais relu sur PC (D-061, E2).
            "signe-hybride.pdf": (sign(with_hybrid_table(base), self.signing, "Signature1"),
                                  "table hybride, comme Word (classique, et /XRefStm pour les objets d'un flux "
                                  "d'objets), puis signé"),
        }
        for name, (data, _) in produced.items():
            (self.out / name).write_bytes(data)
        (self.out / CERTIFICATE).write_bytes(self.signing.pem)
        return [source(f"p6/{name}", purpose, producer_of(name)) for name, (_, purpose) in produced.items()]


NO_ANNOTATING_NOR_FILLING = pikepdf.Permissions(modify_annotation=False, modify_form=False)


def with_encryption(source: bytes, **options) -> bytes:
    """Chiffré par qpdf, « motdepasse » / « proprietaire », en R6 ; ou ce que disent [options]."""
    with pikepdf.open(io.BytesIO(source)) as pdf:
        return saved(pdf, encryption=pikepdf.Encryption(**({"user": USER_PW, "owner": OWNER_PW, "R": 6} | options)))


def with_append_only(source: bytes) -> bytes:
    """/AcroForm /SigFlags 3 (signatures présentes, ajouts seulement), sans aucune signature : ce que laisse un outil
    qui retire les signatures sans baisser le drapeau."""
    with pikepdf.open(io.BytesIO(source)) as pdf:
        pdf.Root.AcroForm.SigFlags = 3
        return saved(pdf)


def without_field(name: str) -> Callable[[IncrementalPdfFileWriter], None]:
    """Une révision qui retire le champ [name] de /AcroForm /Fields ; son widget reste dans les /Annots de sa page."""
    def change(writer: IncrementalPdfFileWriter) -> None:
        form = writer.root["/AcroForm"]
        form["/Fields"] = generic.ArrayObject(ref for ref in form["/Fields"] if ref.get_object()["/T"] != name)
        writer.update_container(form)
    return change


def with_object_streams(source: bytes) -> bytes:
    with pikepdf.open(io.BytesIO(source)) as pdf:
        return saved(pdf, object_stream_mode=pikepdf.ObjectStreamMode.generate)


def with_hybrid_table(source: bytes) -> bytes:
    """[source] écrit en fichier hybride (ISO 32000-1 §7.5.8.4), comme en écrit Word : une table classique dont le
    trailer désigne par /XRefStm une table en flux, seule à déclarer les objets rangés dans un flux d'objets. Y vont
    les dictionnaires de génération 0, sauf le catalogue : un lecteur qui ignore /XRefStm trouve encore la racine. Ces
    objets sont absents de la table classique : marqués libres, qpdf les tiendrait pour effacés, et ne trouverait plus
    l'arbre des pages (vu le 2026-12-14). Ni qpdf ni pyHanko n'écrivent ce format ; sans ce fichier, le chemin à deux
    tables de l'écrivain incrémental du moteur n'aurait aucune entrée (D-061, E2)."""
    with pikepdf.open(io.BytesIO(source)) as pdf:
        objects = {obj.objgen: obj for obj in pdf.objects}
        packed = [ref for ref, obj in objects.items()
                  if ref[1] == 0 and ref != pdf.Root.objgen and not isinstance(obj, pikepdf.Stream)]
        object_stream = max(number for number, _ in objects) + 1
        xref_stream, size = object_stream + 1, object_stream + 2
        out = bytearray(f"%PDF-{max(pdf.pdf_version, '1.5')}\n%".encode() + bytes([0xE2, 0xE3, 0xCF, 0xD3]) + b"\n")
        entries = {0: b"0000000000 65535 f\r\n"}  # la table classique, par numéro

        def emit(number: int, generation: int, body: bytes) -> int:
            """Écrit l'objet, le déclare dans la table classique ; rend sa position."""
            offset = len(out)
            entries[number] = b"%010d %05d n\r\n" % (offset, generation)
            out.extend(b"%d %d obj\n%b\nendobj\n" % (number, generation, body))
            return offset

        for ref, obj in objects.items():
            if ref not in packed:
                emit(*ref, body_of(obj))
        bodies = [objects[ref].unparse(resolved=True) for ref in packed]
        starts = itertools.accumulate((len(body) + 1 for body in bodies[:-1]), initial=0)
        head = b" ".join(b"%d %d" % (number, start) for (number, _), start in zip(packed, starts)) + b"\n"
        emit(object_stream, 0, stream_of(
            pikepdf.Dictionary(Type=pikepdf.Name.ObjStm, N=len(packed), First=len(head),
                               Filter=pikepdf.Name.FlateDecode),
            zlib.compress(head + b"\n".join(bodies) + b"\n")))
        rows = b"".join(b"\x02" + object_stream.to_bytes(4, "big") + index.to_bytes(2, "big")
                        for index in range(len(packed)))
        xref_offset = emit(xref_stream, 0, stream_of(
            pikepdf.Dictionary(Type=pikepdf.Name.XRef, Size=size, W=[1, 4, 2],
                               Index=[value for number, _ in packed for value in (number, 1)],
                               Filter=pikepdf.Name.FlateDecode),
            zlib.compress(rows)))
        table = len(out)
        out += b"xref\n"
        for _, run in itertools.groupby(enumerate(sorted(entries)), lambda pair: pair[1] - pair[0]):
            numbers = [number for _, number in run]
            out += b"%d %d\n" % (numbers[0], len(numbers)) + b"".join(entries[number] for number in numbers)
        trailer = pikepdf.Dictionary({key: pdf.trailer[key] for key in pdf.trailer.keys()
                                      if key not in ("/Size", "/Prev", "/XRefStm")})
        trailer.Size, trailer.XRefStm = size, xref_offset
        out += b"trailer\n" + trailer.unparse() + b"\nstartxref\n%d\n%%%%EOF\n" % table
        return bytes(out)


def body_of(obj: pikepdf.Object) -> bytes:
    """Ce qu'écrit un objet entre `obj` et `endobj` : un flux, ses octets tels quels et un /Length direct."""
    if not isinstance(obj, pikepdf.Stream):
        return obj.unparse(resolved=True)
    return stream_of(pikepdf.Dictionary({key: value for key, value in obj.stream_dict.items() if key != "/Length"}),
                     obj.read_raw_bytes())


def stream_of(dictionary: pikepdf.Dictionary, data: bytes) -> bytes:
    dictionary.Length = len(data)
    return dictionary.unparse() + b"\nstream\n" + data + b"\nendstream"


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
    if name in ("ur3-seul.pdf", "ajouts-seulement.pdf"):
        return "reportlab + pikepdf/qpdf"
    if name in ("chiffre-aes256-xref-faux.pdf", "chiffre-tabulations-xref-faux.pdf"):
        return "reportlab + pikepdf/qpdf + script"
    if name == "chiffre-xref-faux.pdf":
        return "make_corpus.py + script"
    by_script = "xref-faux" in name or "hybride" in name
    return f"reportlab + pikepdf/qpdf + pyHanko {version('pyHanko')}" + (" + script" if by_script else "")


# --- Les faits de chaque entrée, et les cas ------------------------------------------------------------------------

BASE = dict(fields=BASE_FIELDS)
SIGNED = dict(fields=BASE_FIELDS, append_only=True)  # pyHanko lève « ajouts seulement » (/SigFlags 3) en signant
ALL_RIGHTS_BUT_ASSEMBLY = frozenset({"modify_assembly"})  # pikepdf.Permissions() par défaut
NEITHER_ANNOTATE_NOR_FILL = ALL_RIGHTS_BUT_ASSEMBLY | {"modify_annotation", "modify_form"}
FACTS = {
    "p6/approbation.pdf": Facts(**SIGNED, signatures=1, revisions=2),
    "p6/certifie-p1.pdf": Facts(**SIGNED, signatures=1, certification=1, revisions=2),
    "p6/certifie-p2.pdf": Facts(**SIGNED, signatures=1, certification=2, revisions=2),
    "p6/certifie-p3.pdf": Facts(**SIGNED, signatures=1, certification=3, revisions=2),
    "p6/deux-signatures.pdf": Facts(**SIGNED, signatures=2, revisions=3),
    "p6/champ-verrouille.pdf": Facts(**SIGNED, signatures=1, locked=frozenset({"verrouille"}), revisions=2),
    "p6/signe-chiffre.pdf": Facts(**SIGNED, signatures=1, revisions=2,
                                  encryption=Encryption(USER_PW, OWNER_PW, 6, ALL_RIGHTS_BUT_ASSEMBLY)),
    "p6/signe-flux-objets.pdf": Facts(**SIGNED, signatures=1, revisions=2),
    "p6/signe-xref-faux.pdf": Facts(**SIGNED, signatures=1, broken_structure=True, revisions=3),
    "p6/champ-signature-vide.pdf": Facts(**BASE, revisions=2),
    "p6/ur3-seul.pdf": Facts(**BASE, usage_rights=True),
    "p6/historique.pdf": Facts(**BASE, revisions=2, sentinels=(SENTINEL_AUTHOR, SENTINEL_VALUE, SENTINEL_NOTE)),
    "p6/chiffre-xref-faux.pdf": Facts(broken_structure=True,
                                      encryption=Encryption(USER_PW, OWNER_PW, 4, ALL_RIGHTS_BUT_ASSEMBLY)),
    "p6/certifie-hors-formulaire.pdf": Facts(**SIGNED, certification=2, revisions=3),
    "p6/ajouts-seulement.pdf": Facts(**BASE, append_only=True),
    "p6/approbation-verrouillee-p1.pdf": Facts(**SIGNED, signatures=1, signature_lock=1,
                                               locked=frozenset({"verrouille"}), revisions=2),
    "p6/approbation-verrouillee-p2.pdf": Facts(**SIGNED, signatures=1, signature_lock=2,
                                               locked=frozenset({"verrouille"}), revisions=2),
    "p6/signe-droits-usage.pdf": Facts(**SIGNED, signatures=1, usage_rights=True, revisions=2),
    "p6/certifie-chiffre.pdf": Facts(**SIGNED, signatures=1, certification=1, revisions=2,
                                     encryption=Encryption(USER_PW, OWNER_PW, 4, NEITHER_ANNOTATE_NOR_FILL)),
    "p6/certifie-chiffre-xref-faux.pdf": Facts(**SIGNED, signatures=1, certification=1, broken_structure=True,
                                               revisions=2,
                                               encryption=Encryption(USER_PW, OWNER_PW, 4, NEITHER_ANNOTATE_NOR_FILL)),
    "p6/chiffre-aes256-xref-faux.pdf": Facts(**BASE, broken_structure=True,
                                             encryption=Encryption(USER_PW, OWNER_PW, 6, ALL_RIGHTS_BUT_ASSEMBLY)),
    "p6/chiffre-tabulations-xref-faux.pdf": Facts(**BASE, broken_structure=True,
                                                  encryption=Encryption(TABS_PW, OWNER_PW, 4, ALL_RIGHTS_BUT_ASSEMBLY)),
    "p6/signe-hybride.pdf": Facts(**SIGNED, signatures=1, revisions=2, hybrid=True),
    # Repris du corpus de base (tools/make_corpus.py) ; les chiffrés tels qu'il les déclare.
    "texte-latin.pdf": Facts(),
    "formulaire.pdf": Facts(fields=("nom",)),
    "annotations.pdf": Facts(),
    "signets.pdf": Facts(),
    "rotation-crop.pdf": Facts(),
    "flux-objets.pdf": Facts(),
    "signe-certificat.pdf": Facts(signatures=1, append_only=True, revisions=2),
    **{spec.name: Facts(encryption=Encryption(spec.user, OWNER_PW, spec.revision, spec.refused))
       for spec in ENCRYPTED},
}
REUSED = {name for name in FACTS if not name.startswith("p6/")}


def source(name: str, purpose: str, producer: str) -> Source:
    return Source(name, FACTS[name], producer, purpose)


def cases(sources: dict[str, Source]) -> list[Case]:
    """Chaque ligne de la règle exercée au moins une fois, et chaque entrée par les genres qui la concernent ; puis
    des enregistrements de plusieurs genres, comme ceux de la visionneuse."""
    everything = tuple(Kind)

    def of(name: str, kinds=everything, field: str | None = "libre", openings=(None,)) -> list[Case]:
        """Un cas par genre et par ouverture."""
        return [Case(sources[name], (kind,), field if kind is Kind.FILL else None, opening)
                for opening in openings for kind in kinds]

    def together(name: str, kinds: tuple[Kind, ...], field: str | None = None, opening: str | None = None) -> Case:
        """Un cas de plusieurs genres à la fois."""
        return Case(sources[name], kinds, field, opening)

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
        # Ce que les 74 cas de P6 ne départageaient pas (relecture adverse de l'étape 2.3, D-056) : « signé » sans champ
        # signé, « ajouts seulement » sans signature, le verrou d'une signature d'approbation, les droits d'usage
        # perdus par un ajout, plusieurs refus à la fois, un AES-256 à réparer ouvert par le propriétaire.
        *of("p6/certifie-hors-formulaire.pdf", (Kind.ANNOTATE, Kind.FILL)),
        *of("p6/ajouts-seulement.pdf", (Kind.FILL, Kind.METADATA, Kind.ROTATE)),
        *of("p6/approbation-verrouillee-p1.pdf"),
        *of("p6/approbation-verrouillee-p1.pdf", (Kind.FILL,), field="verrouille"),
        *of("p6/approbation-verrouillee-p2.pdf", (Kind.ANNOTATE, Kind.FILL)),
        *of("p6/signe-droits-usage.pdf", (Kind.FILL, Kind.METADATA)),
        *of("p6/certifie-chiffre.pdf", (Kind.ANNOTATE, Kind.FILL), openings=("user",)),
        *of("p6/certifie-chiffre.pdf", (Kind.METADATA,), openings=("owner",)),
        *of("p6/certifie-chiffre-xref-faux.pdf", (Kind.ANNOTATE,), openings=("user", "owner")),
        *of("p6/chiffre-aes256-xref-faux.pdf", (Kind.ANNOTATE,), openings=("user", "owner")),
        # Deux mots de passe connus qu'un rechiffrement ne garderait pas (relecture adverse de l'étape 2.4, D-057).
        *of("p6/chiffre-tabulations-xref-faux.pdf", (Kind.ANNOTATE,), openings=("user", "owner")),
        # Une table hybride (D-061, E2) : un ajout y écrit deux tables.
        *of("p6/signe-hybride.pdf", (Kind.FILL, Kind.ROTATE)),
        # Plusieurs genres dans un même enregistrement.
        together("p6/certifie-p2.pdf", (Kind.ANNOTATE, Kind.FILL), "libre"),
        together("p6/certifie-p3.pdf", (Kind.ANNOTATE, Kind.FILL), "libre"),
        together("p6/certifie-p3.pdf", (Kind.ANNOTATE, Kind.METADATA)),
        together("p6/champ-verrouille.pdf", (Kind.ANNOTATE, Kind.FILL), "verrouille"),
        together("p6/approbation-verrouillee-p2.pdf", (Kind.ANNOTATE, Kind.FILL), "libre"),
        together("p6/ur3-seul.pdf", (Kind.ANNOTATE, Kind.FILL, Kind.METADATA), "libre"),
        together("p6/certifie-chiffre.pdf", (Kind.ANNOTATE, Kind.FILL, Kind.METADATA), "libre", "user"),
        together("chiffre-proprietaire-seul.pdf", (Kind.METADATA, Kind.ROTATE, Kind.DRAW), opening="user"),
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
        hybrid = PdfFileReader(io.BytesIO(data), strict=False).xrefs.hybrid_xrefs_present
        expect(hybrid == facts.hybrid, item, f"table hybride : {hybrid}")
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
    pas gardé son certificat : intacte et valide seulement) ; certification, verrou des signatures d'approbation et
    champs verrouillés tels que déclarés, lus par pyHanko (`docmdp_level` : la référence /DocMDP de la signature,
    sinon le /P de son /Lock)."""
    reader = PdfFileReader(io.BytesIO(data), strict=False)
    if item.facts.encryption:
        reader.decrypt(item.facts.encryption.user)
    signatures = reader.embedded_signatures
    expect(len(signatures) == item.facts.signatures, item, f"{len(signatures)} signatures")
    ours = item.name.startswith("p6/")
    certifying = reference_of(reader.root.get("/Perms", generic.DictionaryObject()), "/DocMDP")
    approval_levels = []
    for embedded in signatures:
        context = ValidationContext(trust_roots=[signing.certificate] if ours else [embedded.signer_cert],
                                    allow_fetching=False)
        status = validate_pdf_signature(embedded, context)
        expect(status.intact and status.valid and status.trusted and status.docmdp_ok, item,
               f"{embedded.field_name} : {status.summary()}")
        level = embedded.docmdp_level
        if certifying is not None and reference_of(embedded.sig_field, "/V") == certifying:
            expect(level is not None and level.value == item.facts.certification, item, f"DocMDP {level}")
        elif level is not None:
            approval_levels.append(level.value)
        locked = frozenset(embedded.fieldmdp.fields) if embedded.fieldmdp else frozenset()
        expect(locked == item.facts.locked, item, f"FieldMDP {sorted(locked)}")
    expect(min(approval_levels, default=None) == item.facts.signature_lock, item,
           f"verrou des signatures d'approbation {approval_levels}")


def reference_of(dictionary: generic.PdfObject, key: str) -> tuple[int, int] | None:
    """L'objet que désigne [key] dans [dictionary], s'il est indirect : (numéro, génération). Dans un document
    chiffré, pyHanko rend un objet direct déchiffré à la demande, à ouvrir d'abord."""
    if isinstance(dictionary, generic.DecryptedObjectProxy):
        dictionary = dictionary.decrypted
    try:
        value = dictionary.raw_get(key)
    except KeyError:
        return None
    return (value.idnum, value.generation) if isinstance(value, generic.IndirectObject) else None


def expect(condition: bool, item: Source, what: str) -> None:
    if not condition:
        raise Mismatch(f"{item.name} : {what}")


def cross_check(entry: dict, item: Source) -> list[str]:
    """FACTS.json, lu par qpdf, contre les faits que ce script déclare et que check_facts a relus (pikepdf,
    pyHanko) : deux lectures du même fichier doivent dire la même chose."""
    facts = item.facts
    declared = {"signatures": facts.signatures, "certification": facts.certification,
                "signature_lock": facts.signature_lock, "usage_rights": facts.usage_rights,
                "append_only": facts.append_only, "structure_sound": not facts.broken_structure}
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
        "about": "Corpus de P6, produit par tools/make_corpus_p6.py ; règle : D-049 et D-056 (pdf_tech_kotlin_proto, "
                 "docs/phase1/P6-enregistrement.md, docs/03-ARCHITECTURE.md §5)",
        "certificate": f"p6/{CERTIFICATE}",
        "modifications": {kind.value: params for kind, params in MODIFICATIONS.items()},
        "cases": [{"id": case.id, "input": case.source.name, "opening": case.opening, "password": case.password,
                   "kinds": [kind.value for kind in case.kinds], "field": case.field, "expected": expected(case)}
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
