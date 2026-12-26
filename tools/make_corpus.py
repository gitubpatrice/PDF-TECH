"""Corpus de PDF d'essai du portage Kotlin de PDF Tech : les fichiers que lisent les tests du moteur.

Recopié de pdf_tech_kotlin_proto, tools/make_corpus.py, commit 70f5219. Restreint aux fichiers que lisent les tests
(D-054 : un fichier n'entre qu'avec le premier test qui le lit), plus `chiffre-certificat.pdf` (D-004).

Règle reprise de Read Files Tech : AUCUN fichier n'est produit par PdfBox (la bibliothèque du portage), pour ne
pas la tester avec ses propres fichiers. Producteurs : Edge headless (Chromium/Skia), reportlab, pikepdf (qpdf),
pyHanko, Pillow, scripts. Les fichiers chiffrés, signés, annotés, tournés ou abîmés dérivent des fichiers de base.

Police (D-054) : le dépôt est public, il ne porte aucune police qu'il ne peut pas redistribuer. Edge n'écrit qu'en
Liberation Sans 2.1.5 (SIL OFL 1.1), `tools/fonts/`, déclarée par @font-face sous un nom qu'aucune police installée
ne porte, sans police de repli ; les titres sont en graisse normale et Chromium n'a pas le droit de fabriquer un gras
ou un italique (Skia les écrirait en polices Type3). `check_corpus_fonts.py` relit chaque PDF produit à la fin.

Usage : python -I -X utf8 tools/make_corpus.py <dossier_sortie> <chemin_msedge.exe>
Sortie : les PDF, `MANIFEST.tsv` (nom, octets, sha256, pages, producteur, objet) et `FACTS.json`, les faits de chaque
fichier que les tests lisent comme attentes (clés : corpus/README.md) : relus sur le fichier par qpdf, sauf les mots
de passe et la santé de la structure, que seul le générateur connaît. `make_corpus_p6.py` le réécrit ensuite avec les
fichiers de p6. Ce que le script déclare de chaque fichier (pages, signatures, chiffrement, droits, abîme) est relu
avant que rien ne soit écrit. Code de sortie 1 si un seul élément a échoué : chaque échec est listé.
"""

from __future__ import annotations

import datetime
import hashlib
import html
import io
import json
import shutil
import stringprep
import subprocess
import sys
import tempfile
import unicodedata
from collections.abc import Callable, Iterable
from dataclasses import dataclass
from pathlib import Path

import pikepdf
import pypdfium2 as pdfium
from asn1crypto import keys as asn1_keys
from asn1crypto import x509 as asn1_x509
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID
from PIL import Image
from pyhanko.pdf_utils.crypt import AuthStatus, SimpleEnvelopeKeyDecrypter
from pyhanko.pdf_utils.incremental_writer import IncrementalPdfFileWriter
from pyhanko.pdf_utils.reader import PdfFileReader
from pyhanko.pdf_utils.writer import copy_into_new_writer
from pyhanko.sign import signers
from pyhanko_certvalidator.registry import SimpleCertificateStore
from reportlab import rl_config

# reportlab enveloppe par défaut chaque image en ASCII85 (+25 % de taille, JPEG invisibles en clair) : peu réaliste.
# Le corpus restreint n'a plus d'image, le réglage reste pour celles qui reviendront avec leurs tests.
rl_config.useA85 = 0

from reportlab.lib.pagesizes import A3, A4, A5, LETTER, landscape  # noqa: E402 - après le réglage d'rl_config
from reportlab.pdfgen import canvas  # noqa: E402

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I retire le dossier du script du chemin d'import
import check_corpus_fonts  # noqa: E402
from corpus_passwords import NON_ASCII_PW, OWNER_PW, PASSWORDS, USER_PW  # noqa: E402, F401 - repris par p6 et limites

FONT = Path(__file__).resolve().parent / "fonts" / "LiberationSans-Regular.ttf"
FONT_FAMILY = "Corpus Liberation Sans"  # nom qu'aucune police installée ne porte : rien ne peut s'y substituer

# Les droits de l'utilisateur (ISO 32000-1, table 22), nommés comme pikepdf.Permissions et comme le moteur.
RIGHTS = ("accessibility", "extract", "modify_annotation", "modify_assembly", "modify_form", "modify_other",
          "print_highres", "print_lowres")
ASSEMBLY_REFUSED = frozenset({"modify_assembly"})  # pikepdf.Permissions() refuse l'assemblage par défaut

TEXTE_LATIN = [
    (
        "Page 1 — Accents et ligatures",
        "Élodie a reçu un cœur en pâte d'amande, « offert » à l'œil nu pour 12,50 €. "
        "Ça coûte cher, dit Noël, à Saint-Étienne-du-Rouvray. Ligatures : fifre, flûte, efficace, affluence. "
        "Œuvre, Ægir, naïveté, maïs, où, déjà, Ÿ, ß, ñ, ø, å.",
    ),
    (
        "Page 2 — Liens",
        "Lien externe vers example.org et lien interne vers la page 3. "
        "Un espace insécable sépare ces deux mots : 100 km. Fin de la page deux.",
    ),
    (
        "Page 3 — Fin",
        "Dernière page du corpus latin. Le mot recherché est hippocampe, présent ici et page 1 : non, seulement ici. "
        "Chiffres 0123456789, ponctuation ; : ! ? … — – « ».",
    ),
]


@dataclass(frozen=True)
class Encrypted:
    """Un chiffré par mot de passe : ce que pikepdf reçoit, et les droits que qpdf y lit ensuite (en R2, qpdf lit
    l'assemblage et la modification sur le même bit 4 : refuser l'un refuse l'autre)."""

    name: str
    label: str
    user: str
    revision: int
    options: dict  # le reste de pikepdf.Encryption
    refused: frozenset[str]  # droits refusés à qui ouvre avec le mot de passe utilisateur

    @property
    def rights(self) -> list[str]:
        return sorted(set(RIGHTS) - self.refused)


ENCRYPTED = (
    # R2/R3 : RC4 seulement (pikepdf met aes=True par défaut), et la norme ne connaît pas les métadonnées en clair
    # avant R4 (qpdf refuse metadata=True).
    Encrypted("chiffre-rc4-40.pdf", "RC4 40 bits (R2)", USER_PW, 2, dict(aes=False, metadata=False),
              frozenset({"modify_assembly", "modify_other"})),
    Encrypted("chiffre-rc4-128.pdf", "RC4 128 bits (R3)", USER_PW, 3, dict(aes=False, metadata=False),
              ASSEMBLY_REFUSED),
    Encrypted("chiffre-aes-128.pdf", "AES-128 (R4)", USER_PW, 4, dict(aes=True), ASSEMBLY_REFUSED),
    Encrypted("chiffre-aes-256.pdf", "AES-256 (R6), mot de passe NON ASCII", NON_ASCII_PW, 6, {}, ASSEMBLY_REFUSED),
    Encrypted("chiffre-aes-256-r5.pdf",
              "AES-256 révision 5 (dépréciée) : le format que « Protéger » produit en 1.13.7", USER_PW, 5, {},
              ASSEMBLY_REFUSED),
    Encrypted("chiffre-proprietaire-seul.pdf", "AES-256 sans mot de passe d'ouverture, permissions restreintes", "", 6,
              dict(allow=pikepdf.Permissions(extract=False, modify_other=False, print_highres=False)),
              frozenset({"modify_assembly", "modify_other", "extract", "print_highres"})),
)
ENCRYPTED_BY_NAME = {spec.name: spec for spec in ENCRYPTED}
PUBSEC = "chiffre-certificat.pdf"

# Les fichiers abîmés : (nom, abîme, pourquoi). L'abîme est relu sur les octets, comparés à texte-latin.pdf.
DAMAGES = (
    ("tronque-moitie.pdf", "truncated_half", "texte-latin coupé à 50 %"),
    ("tronque-40-octets.pdf", "truncated_40", "texte-latin sans ses 40 derniers octets (RFT : PdfRenderer le refuse)"),
    ("corrompu-milieu.pdf", "corrupted_middle",
     "2 Kio de zéros au milieu (RFT : PdfRenderer rend une page blanche sans erreur)"),
    ("pas-un-pdf.pdf", "not_a_pdf", "un PNG nommé .pdf"),
    ("vide.pdf", "empty", "0 octet"),
)


@dataclass(frozen=True)
class Declared:
    """Ce que le script sait avoir produit, relu sur le fichier avant que rien ne soit écrit."""

    pages: int | None
    signatures: int = 0
    damage: str | None = None  # truncated_half, truncated_40, corrupted_middle, not_a_pdf, empty


@dataclass(frozen=True)
class Known:
    """Ce que seul le générateur sait d'un fichier, et que FACTS.json recopie : son abîme (et s'il vient d'un fichier
    chiffré), ses mots de passe, si sa structure est saine (un startxref faussé exprès). Tout le reste y est relu sur
    le fichier."""

    damaged: bool = False
    encrypted: bool = False  # abîmé tiré d'un fichier chiffré : il ne doit jamais s'ouvrir comme s'il ne l'était pas
    user: str | None = None
    owner: str | None = None
    structure_sound: bool = True
    owner_known: bool = True  # faux pour un fichier réel (D-061, E2) : de ses mots de passe, seul l'utilisateur se sait


KNOWN = {
    # Seuls les 2 Kio de zéros au milieu laissent la chaîne des références intacte.
    **{name: Known(damaged=True, structure_sound=damage == "corrupted_middle") for name, damage, _ in DAMAGES},
    **{spec.name: Known(user=spec.user, owner=OWNER_PW) for spec in ENCRYPTED},
}


def known_of(name: str) -> Known:
    """Ce que le générateur du corpus de base sait de [name] (chemin relatif à corpus/)."""
    return KNOWN.get(name, Known())


@dataclass(frozen=True)
class Signing:
    signer: signers.SimpleSigner
    certificate: asn1_x509.Certificate
    pem: bytes


def throwaway_identity(common_name: str, *, encipherment: bool = False
                       ) -> tuple[asn1_x509.Certificate, asn1_keys.PrivateKeyInfo, bytes]:
    """Une clé RSA tenue en mémoire seulement, jamais écrite, et son certificat auto-signé (certificat, clé, PEM du
    certificat). Usage exigé par pyHanko : signature et non-répudiation pour signer ; chiffrement de clé pour le
    destinataire d'un document chiffré par certificat."""
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, common_name)])
    now = datetime.datetime.now(datetime.timezone.utc)
    usage = x509.KeyUsage(digital_signature=not encipherment, content_commitment=not encipherment,
                          key_encipherment=encipherment, data_encipherment=False, key_agreement=False,
                          key_cert_sign=False, crl_sign=False, encipher_only=False, decipher_only=False)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(days=1)).not_valid_after(now + datetime.timedelta(days=3650))
            .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
            .add_extension(usage, critical=True)
            .sign(key, hashes.SHA256()))
    certificate = asn1_x509.Certificate.load(cert.public_bytes(serialization.Encoding.DER))
    private = asn1_keys.PrivateKeyInfo.load(key.private_bytes(
        serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    return certificate, private, cert.public_bytes(serialization.Encoding.PEM)


def throwaway_signing(common_name: str) -> Signing:
    certificate, private, pem = throwaway_identity(common_name)
    signer = signers.SimpleSigner(signing_cert=certificate, signing_key=private,
                                  cert_registry=SimpleCertificateStore.from_certs([certificate]))
    return Signing(signer, certificate, pem)


class Corpus:
    def __init__(self, out: Path, edge: Path) -> None:
        self.out = out
        self.edge = edge
        self.work = Path(tempfile.mkdtemp(prefix="corpus_work_"))
        self.rows: list[tuple[str, str, str, Declared]] = []  # (nom, producteur, objet, déclaré)
        self.failures: list[str] = []
        self.recipient: tuple[asn1_x509.Certificate, asn1_keys.PrivateKeyInfo] | None = None  # en mémoire seulement
        out.mkdir(parents=True, exist_ok=True)

    # --- utilitaires -------------------------------------------------------------------------------------------

    def record(self, name: str, producer: str, purpose: str, declared: Declared) -> None:
        self.rows.append((name, producer, purpose, declared))

    def step(self, name: str, fn) -> None:
        try:
            fn()
            print(f"OK      {name}")
        except Exception as exc:  # noqa: BLE001 - chaque échec est rapporté, aucun n'est avalé
            self.failures.append(f"{name}: {type(exc).__name__}: {exc}")
            print(f"ÉCHEC   {name}: {type(exc).__name__}: {exc}")

    def edge_pdf(self, html_text: str, out_name: str, extra_flags: tuple[str, ...] = ()) -> Path:
        src = self.work / (out_name + ".html")
        src.write_text(html_text, encoding="utf-8")
        profile = self.work / "edge-profile"
        out = self.out / out_name
        if out.exists():
            out.unlink()
        cmd = [
            str(self.edge),
            "--headless=new",
            "--disable-gpu",
            "--no-first-run",
            "--disable-sync",
            "--disable-extensions",
            "--disable-background-networking",
            "--disable-component-update",
            f"--user-data-dir={profile}",
            "--no-pdf-header-footer",
            *extra_flags,
            f"--print-to-pdf={out}",
            src.as_uri(),
        ]
        subprocess.run(cmd, check=True, timeout=180, capture_output=True)
        if not out.exists() or out.stat().st_size == 0:
            raise RuntimeError("Edge n'a produit aucun fichier")
        return out

    @staticmethod
    def page_html(body: str) -> str:
        if not FONT.is_file():
            raise FileNotFoundError(FONT)
        return (
            "<!DOCTYPE html><html lang='fr'><head><meta charset='utf-8'><title>Corpus PDF Tech</title><style>"
            f"@font-face {{ font-family: '{FONT_FAMILY}'; src: url('{FONT.as_uri()}') format('truetype');"
            " font-weight: 400; font-style: normal; font-display: block; }"
            "@page { size: A4; margin: 2cm; }"
            f"body {{ font-family: '{FONT_FAMILY}'; font-size: 12pt; font-synthesis: none; }}"
            "h1, h2 { font-weight: normal; }"
            ".p { page-break-after: always; } .p:last-child { page-break-after: auto; }"
            "</style></head><body>" + body + "</body></html>"
        )

    # --- fichiers de base --------------------------------------------------------------------------------------

    def texte_latin(self) -> None:
        pages = []
        for i, (title, text) in enumerate(TEXTE_LATIN, start=1):
            body = html.escape(text)
            if i == 2:
                body = body.replace(
                    "example.org", "<a href='https://example.org/'>example.org</a>"
                ).replace("la page 3", "<a href='#p3'>la page 3</a>")
                body = body.replace("100 km", "100&nbsp;km")
            pages.append(f"<div class='p' id='p{i}'><h1>{html.escape(title)}</h1><p>{body}</p></div>")
        self.edge_pdf(self.page_html("".join(pages)), "texte-latin.pdf")
        self.record("texte-latin.pdf", "Edge headless",
                    "3 pages : accents, œ, €, « », mots à ligatures, U+00A0, lien externe et interne, "
                    "Liberation Sans embarquée en sous-ensemble", Declared(3))

    def long_250(self) -> None:
        body = "".join(
            f"<div class='p'><h2>Page {n}</h2><p>Jeton unique : jeton-{n:03d}. "
            + "Texte de remplissage pour la recherche et la pagination. " * 12
            + "</p></div>"
            for n in range(1, 251)
        )
        self.edge_pdf(self.page_html(body), "long-250p.pdf")
        self.record("long-250p.pdf", "Edge headless",
                    "250 pages, un jeton unique par page (recherche, performance, annulation)", Declared(250))

    def signets(self) -> None:
        body = "".join(
            f"<div class='p'><h1>Chapitre {c}</h1><p>Début du chapitre {c}.</p>"
            f"<h2>Section {c}.1</h2><p>Texte de la section {c}.1.</p>"
            f"<h2>Section {c}.2</h2><p>Texte de la section {c}.2.</p></div>"
            for c in range(1, 5)
        )
        out = self.edge_pdf(self.page_html(body), "signets.pdf", ("--generate-pdf-document-outline",))
        with pikepdf.open(out) as pdf:
            with pdf.open_outline() as outline:
                if not outline.root:
                    raise RuntimeError("Edge n'a produit aucun signet")
        self.record("signets.pdf", "Edge headless",
                    "4 pages, signets à 2 niveaux (Chapitre / Section) : fusion de P6, visionneuse", Declared(4))

    def formulaire(self) -> None:
        out = self.out / "formulaire.pdf"
        c = canvas.Canvas(str(out), pagesize=A4)
        c.setFont("Helvetica", 12)
        f = c.acroForm
        c.drawString(72, 780, "Nom :")
        f.textfield(name="nom", tooltip="Nom", x=180, y=770, width=300, height=22, value="Élodie Lefèvre", forceBorder=True)
        c.drawString(72, 730, "Commentaire :")
        f.textfield(name="commentaire", tooltip="Commentaire", x=180, y=650, width=300, height=90,
                    # Pas de « € » : le codage des valeurs de champ de reportlab ne le connaît pas (KeyError 8364).
                    # L'écriture de « € » dans un champ est l'affaire du moteur (P2), pas du corpus d'entrée.
                    value="Première ligne\nDeuxième ligne : 12,50 euros", fieldFlags="multiline", forceBorder=True)
        c.drawString(72, 610, "J'accepte :")
        f.checkbox(name="accepte", tooltip="J'accepte", x=180, y=605, buttonStyle="check", checked=True, size=16)
        c.drawString(72, 570, "Civilité : Mme / M.")
        f.radio(name="civilite", tooltip="Madame", value="mme", selected=True, x=180, y=565, size=16)
        f.radio(name="civilite", tooltip="Monsieur", value="m", selected=False, x=220, y=565, size=16)
        c.drawString(72, 530, "Pays :")
        f.choice(name="pays", tooltip="Pays", value="France", options=["France", "Belgique", "Suisse"],
                 x=180, y=522, width=200, height=22, forceBorder=True)
        c.drawString(72, 480, "Langues :")
        f.listbox(name="langues", tooltip="Langues", value="Français", options=["Français", "English", "Deutsch"],
                  x=180, y=420, width=200, height=70, forceBorder=True)
        c.showPage()
        c.setFont("Helvetica", 12)
        c.drawString(72, 780, "Page 2 — Ville :")
        f.textfield(name="ville", tooltip="Ville", x=180, y=770, width=300, height=22, value="", forceBorder=True)
        c.showPage()
        c.save()
        self.record("formulaire.pdf", "reportlab",
                    "AcroForm 2 pages : texte (accents), multiligne, case, radio, liste déroulante, liste ; "
                    "police standard non embarquée", Declared(2))

    def tailles_variees(self) -> None:
        out = self.out / "tailles-variees.pdf"
        c = canvas.Canvas(str(out))
        for size, label in [(A4, "A4 portrait"), (LETTER, "Letter"), (landscape(A3), "A3 paysage"), (A5, "A5")]:
            c.setPageSize(size)
            c.setFont("Helvetica", 24)
            c.drawString(50, size[1] - 80, label)
            c.showPage()
        c.save()
        self.record("tailles-variees.pdf", "reportlab",
                    "4 pages de tailles différentes (fusion, numérotation, en-tête, filigrane)", Declared(4))

    # --- dérivés -----------------------------------------------------------------------------------------------

    def chiffres(self) -> None:
        src = self.out / "texte-latin.pdf"
        for spec in ENCRYPTED:
            with pikepdf.open(src) as pdf:
                pdf.save(self.out / spec.name, encryption=pikepdf.Encryption(
                    user=spec.user, owner=OWNER_PW, R=spec.revision, **spec.options))
            self.record(spec.name, "pikepdf/qpdf",
                        f"{spec.label} ; utilisateur « {spec.user} », propriétaire « {OWNER_PW} »", Declared(3))

    def chiffre_certificat(self) -> None:
        """Chiffré par certificat (/Adobe.PubSec, AES-256) pour un destinataire jetable : le moteur le refuse avant
        PdfBox (D-004). La clé du destinataire reste en mémoire le temps de relire le fichier, puis disparaît."""
        certificate, private, _ = throwaway_identity("Destinataire du corpus PDF Tech (essai, clé jetable)",
                                                     encipherment=True)
        with open(self.out / "texte-latin.pdf", "rb") as inf:
            writer = copy_into_new_writer(PdfFileReader(inf, strict=False))
            # Sans le code d'authentification de PDF 2.0 (ISO/TS 32004), que peu de lecteurs connaissent : le cas
            # éprouvé est le filtre, pas cette extension.
            writer.encrypt_pubkey([certificate], pdf_mac=False)
            with open(self.out / PUBSEC, "wb") as outf:
                writer.write(outf)
        self.recipient = (certificate, private)
        self.record(PUBSEC, "pyHanko",
                    "texte-latin chiffré par certificat (/Adobe.PubSec, AES-256) pour un destinataire jetable dont "
                    "la clé n'a jamais été écrite : aucun mot de passe ne l'ouvre (D-004 : refus avant PdfBox)",
                    Declared(3))

    def rotations(self) -> None:
        with pikepdf.open(self.out / "texte-latin.pdf") as pdf:
            for page, angle in zip(pdf.pages, [90, 180, 270]):
                page.Rotate = angle
            mb = [float(v) for v in pdf.pages[0].MediaBox]
            pdf.pages[1].CropBox = [mb[0] + 40, mb[1] + 60, mb[2] - 40, mb[3] - 60]
            pdf.save(self.out / "rotation-crop.pdf")
        self.record("rotation-crop.pdf", "pikepdf/qpdf",
                    "pages /Rotate 90, 180, 270 ; page 2 avec CropBox ≠ MediaBox (placement filigrane, signature, "
                    "annotations)", Declared(3))

    def objstm(self) -> None:
        with pikepdf.open(self.out / "texte-latin.pdf") as pdf:
            pdf.save(self.out / "flux-objets.pdf", object_stream_mode=pikepdf.ObjectStreamMode.generate, compress_streams=True)
        self.record("flux-objets.pdf", "pikepdf/qpdf",
                    "PDF 1.5 à flux d'objets et table xref en flux (lecture, et référence de taille pour Compresser)",
                    Declared(3))

    def annotations(self) -> None:
        with pikepdf.open(self.out / "texte-latin.pdf") as pdf:
            page = pdf.pages[0]
            gs = pikepdf.Dictionary(Type=pikepdf.Name.ExtGState, BM=pikepdf.Name.Multiply, CA=0.5, ca=0.5)
            hl_ap = pikepdf.Stream(pdf, b"/GS0 gs 1 1 0 rg 0 0 220 18 re f")
            hl_ap.Type, hl_ap.Subtype = pikepdf.Name.XObject, pikepdf.Name.Form
            hl_ap.BBox = [0, 0, 220, 18]
            hl_ap.Resources = pikepdf.Dictionary(ExtGState=pikepdf.Dictionary(GS0=gs))
            highlight = pdf.make_indirect(pikepdf.Dictionary(
                Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Highlight, F=4,
                Rect=[60, 700, 280, 718], QuadPoints=[60, 718, 280, 718, 60, 700, 280, 700],
                C=[1, 1, 0], CA=0.5, T=pikepdf.String("Corpus"), Contents=pikepdf.String("Surlignage du corpus"),
                AP=pikepdf.Dictionary(N=hl_ap)))
            note = pdf.make_indirect(pikepdf.Dictionary(
                Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Text, F=4, Rect=[500, 740, 520, 760],
                Name=pikepdf.Name.Comment, Open=False, C=[1, 0.8, 0],
                T=pikepdf.String("Corpus"), Contents=pikepdf.String("Note : vérifier le montant en €")))
            ink_ap = pikepdf.Stream(pdf, b"0 0 1 RG 2 w 5 5 m 60 40 l 120 10 l 180 45 l S")
            ink_ap.Type, ink_ap.Subtype = pikepdf.Name.XObject, pikepdf.Name.Form
            ink_ap.BBox = [0, 0, 190, 50]
            ink = pdf.make_indirect(pikepdf.Dictionary(
                Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Ink, F=4, Rect=[300, 600, 490, 650],
                InkList=[[305, 605, 360, 640, 420, 610, 480, 645]], C=[0, 0, 1],
                BS=pikepdf.Dictionary(W=2), AP=pikepdf.Dictionary(N=ink_ap)))
            if "/Annots" in page:
                page.Annots.extend([highlight, note, ink])
            else:
                page.Annots = pdf.make_indirect(pikepdf.Array([highlight, note, ink]))
            pdf.save(self.out / "annotations.pdf")
        self.record("annotations.pdf", "pikepdf/qpdf",
                    "page 1 : surlignage (avec apparence), note (sans apparence), encre (avec apparence) + les 2 "
                    "liens d'Edge en page 2", Declared(3))

    def xfa(self) -> None:
        xdp = (
            "<?xml version='1.0' encoding='UTF-8'?><xdp:xdp xmlns:xdp='http://ns.adobe.com/xdp/'>"
            "<template xmlns='http://www.xfa.org/schema/xfa-template/3.3/'><subform name='form1' layout='tb'>"
            "<pageSet><pageArea name='Page1'><contentArea x='0.25in' y='0.25in' w='8in' h='10.5in'/>"
            "<medium stock='a4' short='210mm' long='297mm'/></pageArea></pageSet>"
            "<field name='nom' w='80mm' h='9mm'><ui><textEdit/></ui><caption><value><text>Nom</text></value></caption></field>"
            "</subform></template><datasets xmlns:xfa='http://www.xfa.org/schema/xfa-data/1.0/'><xfa:data><form1>"
            "<nom>Corpus</nom></form1></xfa:data></datasets></xdp:xdp>"
        ).encode("utf-8")
        with pikepdf.open(self.out / "formulaire.pdf") as pdf:
            pdf.Root.AcroForm.XFA = pikepdf.Stream(pdf, xdp)
            pdf.save(self.out / "xfa-hybride.pdf")
        self.record("xfa-hybride.pdf", "pikepdf/qpdf",
                    "formulaire AcroForm + flux XFA minimal (hybride) : remplissage, refus ou retrait propre de l'XFA",
                    Declared(2))

    def signe(self) -> None:
        signing = throwaway_signing("Corpus PDF Tech (essai)")  # clé jetable, tenue en mémoire seulement
        with open(self.out / "texte-latin.pdf", "rb") as inf, open(self.out / "signe-certificat.pdf", "wb") as outf:
            writer = IncrementalPdfFileWriter(inf, strict=False)
            signers.sign_pdf(writer, signers.PdfSignatureMetadata(field_name="Signature1"), signer=signing.signer,
                             output=outf)
        self.record("signe-certificat.pdf", "pyHanko",
                    "signature PAdES par certificat auto-signé (jetable), en ajout incrémental : toute modification "
                    "l'invalide", Declared(3, signatures=1))

    def abimes(self) -> None:
        data = (self.out / "texte-latin.pdf").read_bytes()
        png = self.work / "x.png"
        Image.new("RGB", (10, 10), (255, 0, 0)).save(png)
        for name, damage, why in DAMAGES:
            (self.out / name).write_bytes(damaged_bytes(damage, data, png.read_bytes()))
            self.record(name, "script", f"fichier abîmé : {why} (aucune exception ne doit échapper)",
                        Declared(None, damage=damage))

    # --- relecture, manifeste, faits, garde des polices --------------------------------------------------------

    def check_declared(self, name: str, declared: Declared, facts: dict) -> list[str]:
        """Les écarts entre ce que le script déclare d'un fichier et ce qui s'en relit : l'abîme sur les octets ; le
        chiffré par certificat par pyHanko et la clé du destinataire ; le reste dans les faits lus par qpdf."""
        raw = (self.out / name).read_bytes()
        if declared.damage == "not_a_pdf":
            return [] if raw.startswith(PNG_SIGNATURE) else ["n'est pas un PNG"]
        if declared.damage:
            expected = damaged_bytes(declared.damage, (self.out / "texte-latin.pdf").read_bytes(), b"")
            return [] if raw == expected else [f"octets différents de « {declared.damage} » appliqué à texte-latin"]
        if name == PUBSEC:
            return self.check_pubsec(raw, declared, facts)
        problems = [f"{key} : déclaré {want!r}, lu {facts[key]!r}"
                    for key, want in (("pages", declared.pages), ("signatures", declared.signatures))
                    if facts[key] != want]
        spec = ENCRYPTED_BY_NAME.get(name)
        expected = None if spec is None else {"filter": "Standard", "revision": spec.revision,
                                              "user_rights": spec.rights}
        read = facts["encryption"] and {key: facts["encryption"][key] for key in ("filter", "revision", "user_rights")}
        if read != expected:
            problems.append(f"chiffrement : déclaré {expected}, lu {read}")
        return problems

    def check_pubsec(self, raw: bytes, declared: Declared, facts: dict) -> list[str]:
        """Le chiffré par certificat : qpdf ne l'ouvre avec aucun mot de passe du corpus (contrôle négatif) ; la clé
        du destinataire le déchiffre (pyHanko) et le texte en clair a les pages déclarées."""
        problems = [f"qpdf l'ouvre avec le mot de passe « {password} »" for password in PASSWORDS
                    if qpdf_opens(raw, password)]
        if facts["encryption"] != {"filter": "Adobe.PubSec"}:
            problems.append(f"chiffrement lu {facts['encryption']}")
        if self.recipient is None:
            return problems + ["clé du destinataire perdue avant la relecture"]
        reader = PdfFileReader(io.BytesIO(raw), strict=False)
        result = reader.decrypt_pubkey(SimpleEnvelopeKeyDecrypter(*self.recipient))
        if result.status is not AuthStatus.USER:
            return problems + [f"la clé du destinataire ne le déchiffre pas : {result.status}"]
        plain = io.BytesIO()
        copy_into_new_writer(reader).write(plain)
        with pikepdf.open(io.BytesIO(plain.getvalue())) as pdf:
            if len(pdf.pages) != declared.pages:
                problems.append(f"{len(pdf.pages)} pages en clair, {declared.pages} déclarées")
        return problems

    def verify_and_write(self) -> None:
        names = [name for name, *_ in self.rows]
        facts, problems = corpus_facts(self.out, names, known_of)
        for name, _, _, declared in self.rows:
            if name not in facts:
                continue  # déjà compté par corpus_facts
            try:
                problems += [f"{name} : {problem}" for problem in self.check_declared(name, declared, facts[name])]
            except Exception as exc:  # noqa: BLE001 - un fichier que la relecture ne lit pas est un écart, listé
                problems.append(f"{name} : {type(exc).__name__}: {exc}")
        self.recipient = None  # la clé du destinataire n'a plus d'usage : elle disparaît avec le processus
        if problems:
            raise RuntimeError("faits non tenus :\n    " + "\n    ".join(problems))
        lines = ["nom\toctets\tsha256\tpages\tproducteur\tobjet"]
        for name, producer, purpose, declared in self.rows:
            path = self.out / name
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
            pages = "-" if declared.pages is None else str(declared.pages)
            lines.append(f"{name}\t{path.stat().st_size}\t{digest}\t{pages}\t{producer}\t{purpose}")
        (self.out / "MANIFEST.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
        problems = write_facts_json(self.out, facts)
        if problems:
            raise RuntimeError("FACTS.json et le disque divergent :\n    " + "\n    ".join(problems))

    def font_guard(self) -> None:
        reports = check_corpus_fonts.check([self.out], PASSWORDS, root=self.out)
        refused = [r.path.name for r in reports if not r.ok]
        missing = {name for name, *_ in self.rows} - {r.path.name for r in reports}
        if refused or missing:
            raise RuntimeError(f"refusés {refused}, non relus {sorted(missing)}")

    def run(self) -> int:
        steps = [
            ("texte-latin", self.texte_latin), ("long-250p", self.long_250), ("signets", self.signets),
            ("formulaire", self.formulaire), ("tailles-variees", self.tailles_variees),
            ("chiffres", self.chiffres), ("chiffre-certificat", self.chiffre_certificat),
            ("rotations", self.rotations), ("flux-objets", self.objstm),
            ("annotations", self.annotations), ("xfa", self.xfa), ("signe", self.signe), ("abimes", self.abimes),
            ("relecture+manifeste+faits", self.verify_and_write), ("garde des polices", self.font_guard),
        ]
        try:
            for name, fn in steps:
                self.step(name, fn)
        finally:
            shutil.rmtree(self.work, ignore_errors=True)
        print(f"\n{len(self.rows)} fichiers, {len(self.failures)} échec(s)")
        for f in self.failures:
            print("  - " + f)
        return 1 if self.failures else 0


PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


def damaged_bytes(damage: str, base: bytes, png: bytes) -> bytes:
    """Les octets d'un fichier abîmé, tirés de texte-latin.pdf ([base]) ou d'un PNG : une seule définition, pour la
    production et la relecture."""
    mid = len(base) // 2
    return {
        "truncated_half": lambda: base[:mid],
        "truncated_40": lambda: base[:-40],
        "corrupted_middle": lambda: base[:mid] + b"\x00" * 2048 + base[mid + 2048:],
        "not_a_pdf": lambda: png,
        "empty": lambda: b"",
    }[damage]()


def qpdf_opens(raw: bytes, password: str) -> bool:
    try:
        pikepdf.open(io.BytesIO(raw), password=password).close()
    except Exception:  # noqa: BLE001 - mot de passe refusé, ou chiffrement que qpdf ne connaît pas : il ne l'ouvre pas
        return False
    return True


def pdfium_opens(raw: bytes, password: str | None) -> bool:
    """PDFium, le lecteur de PdfRenderer (pypdfium2), ouvre [raw] avec [password] ; aucun, s'il est nul, comme
    PdfRenderer avant l'API 35."""
    try:
        pdfium.PdfDocument(raw, password=password).close()
    except pdfium.PdfiumError:
        return False
    return True


# --- FACTS.json : les faits de chaque fichier, relus par qpdf -------------------------------------------------------
#
# Partagé avec make_corpus_p6.py et make_corpus_limites.py, qui le réécrivent avec leurs fichiers. Clés
# (corpus/README.md) : damaged (et encrypted pour un abîmé), pages, encryption (filter, revision, permissions, user,
# owner, user_rights), signatures, certification, signature_lock, locks, usage_rights, append_only, structure_sound. Seuls
# damaged, encrypted, user, owner et structure_sound viennent du générateur (`Known`) ; structure_sound est recoupé
# par qpdf (reconstruction de la table des références à l'ouverture).

FACTS_ABOUT = ("Faits de chaque PDF du corpus, attentes des tests du moteur : relus par qpdf (pikepdf) sur le fichier "
               "produit, sauf damaged, user, owner et structure_sound, que seul le générateur connaît "
               "(tools/make_corpus.py, tools/make_corpus_p6.py, tools/make_corpus_limites.py) ; clés : "
               "corpus/README.md")
LATER_KEYS = ("signatures", "certification", "signature_lock", "locks", "usage_rights", "append_only",
              "structure_sound")
# Le dossier des jumeaux en clair des chiffrés (tools/make_corpus_jumeaux.py) : à côté du corpus, pas dedans.
TWINS = "jumeaux"


def read_facts(path: Path, known: Known) -> tuple[dict, list[str]]:
    """Les faits d'un fichier tels que qpdf les lit, et les écarts vus en le lisant (mot de passe refusé, structure
    que qpdf reconstruit alors que le générateur la dit saine, ou l'inverse)."""
    if known.damaged:
        return {"damaged": True, "encrypted": known.encrypted, "user": known.user,
                "structure_sound": known.structure_sound}, []
    raw = path.read_bytes()
    try:
        pdf = pikepdf.open(io.BytesIO(raw), password=known.user or "")
    except Exception:  # noqa: BLE001 - relancée plus bas, sauf pour le chiffrement par certificat
        # qpdf ne connaît que le chiffrement standard : d'un autre (certificat, filtre inconnu), seul le filtre se
        # lit, par pyHanko, sans clé.
        # `encrypt_dict` et non `encrypted`, qui instancie le gestionnaire et lève sur un filtre inconnu.
        encrypt = PdfFileReader(io.BytesIO(raw), strict=False).encrypt_dict
        encrypt_filter = str(encrypt["/Filter"])[1:] if encrypt is not None else None
        if encrypt_filter in (None, "Standard"):
            raise
        return {"damaged": False, "pages": None, "encryption": {"filter": encrypt_filter},
                **dict.fromkeys(LATER_KEYS)}, []
    problems: list[str] = []
    with pdf:
        perms = pdf.Root.get("/Perms")
        acroform = pdf.Root.get("/AcroForm")
        facts = {
            "damaged": False,
            "pages": len(pdf.pages),
            "encryption": standard_encryption(pdf, raw, known, problems) if pdf.is_encrypted else None,
            "signatures": sum(1 for kind, node in terminal_fields(pdf) if kind == pikepdf.Name.Sig and "/V" in node),
            "certification": certification(perms),
            "signature_lock": signature_lock(pdf, perms),
            "locks": [lock for kind, node in terminal_fields(pdf) if kind == pikepdf.Name.Sig and "/V" in node
                      for lock in locks_of(node)],
            "usage_rights": perms is not None and ("/UR3" in perms or "/UR" in perms),
            "append_only": acroform is not None and bool(int(acroform.get("/SigFlags", 0)) & 2),
            "structure_sound": known.structure_sound,
        }
        rebuilt = any("reconstruct cross-reference table" in warning for warning in pdf.get_warnings())
    if rebuilt == known.structure_sound:
        problems.append(f"structure dite {'saine' if known.structure_sound else 'à réparer'}, et qpdf "
                        f"{'la reconstruit' if rebuilt else 'la lit sans la reconstruire'}")
    return facts, problems


def standard_encryption(pdf: pikepdf.Pdf, raw: bytes, known: Known, problems: list[str]) -> dict:
    """Le chiffrement relu par qpdf sur le fichier ouvert avec le mot de passe utilisateur : filtre, R, P (entier
    signé de 32 bits), droits de l'utilisateur. Les mots de passe du générateur sont rejoués (utilisateur,
    propriétaire), et un faux doit être refusé (contrôle négatif). Le propriétaire d'un fichier réel n'est pas connu,
    sauf s'il est le mot de passe utilisateur, que qpdf voit : PdfBox, qui l'essaie d'abord, ouvre alors en
    propriétaire."""
    if known.user is None or (known.owner is None and known.owner_known):
        problems.append("chiffré, et le générateur n'en donne pas les mots de passe")
    if not pdf.user_password_matched:
        problems.append(f"« {known.user} » n'est pas le mot de passe utilisateur")
    owner = known.owner if known.owner_known or not pdf.owner_password_matched else known.user
    if owner is not None:
        with pikepdf.open(io.BytesIO(raw), password=owner) as as_owner:
            if not as_owner.owner_password_matched:
                problems.append(f"« {owner} » n'est pas le mot de passe propriétaire")
    if qpdf_opens(raw, "mauvais"):
        problems.append("s'ouvre avec un mauvais mot de passe")
    encrypt = pdf.trailer.Encrypt
    p = int(encrypt.P) & 0xFFFFFFFF
    return {
        "filter": str(encrypt.Filter)[1:],
        "revision": int(encrypt.R),
        "permissions": p - (1 << 32) if p & (1 << 31) else p,
        "user": known.user,
        "owner": owner,
        "user_rights": sorted(right for right in RIGHTS if getattr(pdf.allow, right)),
        "reencryptable": None if known.user is None or owner is None
        else keeps_passwords(known.user, owner, int(encrypt.R)),
    }


LAST_RC4_REVISION = 4  # la dernière révision où un mot de passe est fait d'octets, complétés à 32 (RC4, AES-128)
CERTAIN_USER_BYTES = 30  # en R2 à R4, le mot de passe utilisateur que /O délimite avec certitude (EncryptionFacts.kt)
R6_PASSWORD_BYTES = 127  # en R6, ce que PdfBox garde d'un mot de passe préparé, en octets UTF-8


def keeps_passwords(user: str, owner: str, revision: int) -> bool:
    """Un rechiffrement en AES-256 par PdfBox garde-t-il ces deux mots de passe tels quels (D-057) ? Écrit ici sans
    PdfBox, d'après les normes et le bytecode de PdfBox-Android 2.0.27.0 ; le moteur, lui, en fait juger PdfBox sur un
    document d'essai (EncryptionFacts.kt, Reencryption.of) : les tests confrontent les deux. Il faut :
    - en R2 à R4, que chacun s'écrive pareil en ISO 8859-1, où PdfBox le lit, et en PDFDocEncoding, où la norme le lit ;
    - que SASLprep, que PdfBox applique aux deux en R6, les accepte ;
    - que la sortie s'ouvre comme l'entrée : le propriétaire en propriétaire, l'utilisateur en utilisateur (en
      propriétaire s'il est le même), et rien sans mot de passe si l'utilisateur en a un. PdfBox remplace un
      propriétaire vide par l'utilisateur, et, à l'ouverture, essaie d'abord le propriétaire."""
    if revision <= LAST_RC4_REVISION and not (reads_alike_in_both_encodings(user)
                                              and reads_alike_in_both_encodings(owner)):
        return False
    stored_owner, stored_user = prepared(owner or user), prepared(user)
    if stored_owner is None or stored_user is None:
        return False

    def opener(password: str) -> str | None:
        typed = prepared(password)
        return "owner" if typed == stored_owner else "user" if typed == stored_user else None

    return (opener(owner) == "owner" and opener(user) == ("owner" if user == owner else "user")
            and (user == "" or opener("") is None))


def reads_alike_in_both_encodings(password: str) -> bool:
    """[password] s'écrit pareil en ISO 8859-1 et en PDFDocEncoding : des caractères imprimables, sauf 0xA0 (« € » en
    PDFDocEncoding, espace insécable en ISO 8859-1) et 0xAD (absent de PDFDocEncoding, trait d'union conditionnel en
    ISO 8859-1)."""
    return all(0x20 <= ord(char) <= 0x7E or (0xA1 <= ord(char) <= 0xFF and ord(char) != 0xAD) for char in password)


def prepared(password: str) -> bytes | None:
    """Ce que fait R6 d'un mot de passe : SASLprep, puis ses 127 premiers octets UTF-8 ; nul si SASLprep le refuse."""
    text = saslprep(password)
    return None if text is None else text.encode("utf-8")[:R6_PASSWORD_BYTES]


def saslprep(password: str) -> str | None:
    """[password] préparé par SASLprep (RFC 4013) comme chaîne enregistrée ; nul s'il le refuse. Correspondances (B.1
    effacés, espaces non ASCII rendus en espace), NFKC, caractères interdits (C.1.2 à C.9), sens d'écriture (RFC 3454
    §6), caractères non assignés (A.1). Les tables sont celles d'Unicode 3.2 (`stringprep`) ; PdfBox juge « assigné »
    selon l'Unicode de l'appareil, plus récent : sur un caractère assigné depuis, ce jugement-ci est plus strict, et le
    corpus n'en a pas."""
    mapped = "".join(" " if stringprep.in_table_c12(char) else char
                     for char in password if not stringprep.in_table_b1(char))
    text = unicodedata.normalize("NFKC", mapped)
    prohibited = (stringprep.in_table_a1, stringprep.in_table_c12, stringprep.in_table_c21_c22,
                  stringprep.in_table_c3, stringprep.in_table_c4, stringprep.in_table_c5, stringprep.in_table_c6,
                  stringprep.in_table_c7, stringprep.in_table_c8, stringprep.in_table_c9)
    if any(test(char) for char in text for test in prohibited):
        return None
    if any(stringprep.in_table_d1(char) for char in text):
        sound = (not any(stringprep.in_table_d2(char) for char in text)
                 and stringprep.in_table_d1(text[0]) and stringprep.in_table_d1(text[-1]))
        return text if sound else None
    return text


def terminal_fields(pdf: pikepdf.Pdf) -> Iterable[tuple[pikepdf.Object | None, pikepdf.Dictionary]]:
    """(type, nœud) de chaque champ terminal de l'arbre /Fields et /Kids ; le type s'hérite du parent (boutons
    radio). Un nœud déjà vu n'est pas relu : un arbre bouclé ne fait pas tourner la lecture."""
    seen: set[tuple[int, int]] = set()

    def walk(node, kind):
        if node.is_indirect:
            if node.objgen in seen:
                return
            seen.add(node.objgen)
        kind = node.get("/FT", kind)
        kids = [kid for kid in node.get("/Kids", []) if "/T" in kid]  # sans /T : un widget, pas un champ
        if not kids:
            yield kind, node
        for kid in kids:
            yield from walk(kid, kind)

    acroform = pdf.Root.get("/AcroForm")
    for node in (acroform.get("/Fields", []) if acroform is not None else []):
        yield from walk(node, None)


NO_CHANGES = 1  # le /P d'une certification ou d'un verrou qui ne permet rien (ISO 32000-1, tableau 254)
DEFAULT_P = 2  # un /P absent (tableau 254)


def certification(perms: pikepdf.Dictionary | None) -> int | None:
    """Le /P de la référence /DocMDP de la signature de /Perms /DocMDP, null sans /Perms /DocMDP. Lu par prudence
    (architecture R-15) : /TransformParams ou /P absent, 2 ; un /P qui n'est pas un entier, ou un /DocMDP mal formé
    (pas un dictionnaire, sans référence /DocMDP, paramètres qui ne sont pas un dictionnaire), 1 : une certification
    qui ne permet rien."""
    if perms is None or "/DocMDP" not in perms:
        return None
    signature = perms.DocMDP
    if not isinstance(signature, pikepdf.Dictionary):
        return NO_CHANGES
    for reference in signature.get("/Reference", []):
        if isinstance(reference, pikepdf.Dictionary) and reference.get("/TransformMethod") == pikepdf.Name.DocMDP:
            if "/TransformParams" not in reference:
                return DEFAULT_P
            params = reference.TransformParams
            return p_of(params.get("/P", DEFAULT_P)) if isinstance(params, pikepdf.Dictionary) else NO_CHANGES
    return NO_CHANGES


def signature_lock(pdf: pikepdf.Pdf, perms: pikepdf.Dictionary | None) -> int | None:
    """Ce que les signatures d'approbation permettent encore, le plus strict de leurs /P : le /P du /Lock de chaque
    champ signé (PDF 2.0) et celui des /TransformParams de chaque référence /FieldMDP ou /DocMDP de sa signature (ce
    qu'écrit Acrobat) ; hors de la signature de certification, déjà lue par `certification`. Null si aucune n'en
    porte ; un /P qui n'est pas un entier compte comme 1."""
    certifying = perms.get("/DocMDP") if perms is not None else None
    # Un /DocMDP direct, ou qui n'est pas un objet (un entier), ne désigne aucune signature.
    certifying_objgen = certifying.objgen if isinstance(certifying, pikepdf.Object) and certifying.is_indirect \
        else None
    levels: list[int] = []
    for kind, node in terminal_fields(pdf):
        if kind != pikepdf.Name.Sig or "/V" not in node:
            continue
        signature = node.V
        if certifying_objgen is not None and signature.is_indirect and signature.objgen == certifying_objgen:
            continue
        lock = node.get("/Lock")
        if isinstance(lock, pikepdf.Dictionary) and "/P" in lock:
            levels.append(p_of(lock.P))
        if isinstance(signature, pikepdf.Dictionary):
            for reference in signature.get("/Reference", []):
                if not isinstance(reference, pikepdf.Dictionary) or \
                        reference.get("/TransformMethod") not in (pikepdf.Name.FieldMDP, pikepdf.Name.DocMDP):
                    continue
                params = reference.get("/TransformParams")
                if isinstance(params, pikepdf.Dictionary) and "/P" in params:
                    levels.append(p_of(params.P))
    return min(levels, default=None)


def p_of(value: object) -> int:
    """Un /P tel qu'il est écrit s'il est entier (un P hors de 1 à 3 se juge plus loin), 1 sinon."""
    return value if isinstance(value, int) and not isinstance(value, bool) else NO_CHANGES


def locks_of(field: pikepdf.Dictionary) -> list[dict]:
    """Les verrous d'un champ signature rempli : son /Lock, puis chaque référence FieldMDP de sa signature ; chacun en
    {action, fields} (/Action sans sa barre, null s'il manque, /TransformParams compris ; /Fields, les chaînes seules,
    triées)."""
    params = [field.Lock] if "/Lock" in field else []
    signature = field.V
    if isinstance(signature, pikepdf.Dictionary):
        params += [reference.get("/TransformParams", pikepdf.Dictionary())
                   for reference in signature.get("/Reference", [])
                   if isinstance(reference, pikepdf.Dictionary)
                   and reference.get("/TransformMethod") == pikepdf.Name.FieldMDP]
    return [{"action": str(p.Action)[1:] if "/Action" in p else None,
             "fields": sorted(str(name) for name in p.get("/Fields", []) if isinstance(name, pikepdf.String))}
            for p in params]


def corpus_facts(root: Path, scope: list[str], known: Callable[[str], Known]) -> tuple[dict[str, dict], list[str]]:
    """Les faits des PDF de [scope] (chemins relatifs à [root]), et les écarts : un PDF sous [root] hors de [scope],
    un fichier de [scope] absent, un fait que la lecture contredit."""
    on_disk = pdfs_under(root)
    problems = [f"{name} : sur le disque, hors des fichiers produits" for name in sorted(on_disk - set(scope))]
    problems += [f"{name} : produit, absent du disque" for name in scope if name not in on_disk]
    facts: dict[str, dict] = {}
    for name in scope:
        if name not in on_disk:
            continue
        try:
            facts[name], found = read_facts(root / name, known(name))
        except Exception as exc:  # noqa: BLE001 - un fichier illisible est un écart, listé avec les autres
            problems.append(f"{name} : {type(exc).__name__}: {exc}")
            continue
        problems += [f"{name} : {problem}" for problem in found]
    return facts, problems


def write_facts_json(root: Path, facts: dict[str, dict]) -> list[str]:
    """Écrit [root]/FACTS.json, un fichier par ligne, puis le relit : chaque PDF sous [root] doit y être, et rien
    d'autre."""
    path = root / "FACTS.json"
    write_facts(path, FACTS_ABOUT, facts)
    written = set(json.loads(path.read_text(encoding="utf-8"))["files"])
    on_disk = pdfs_under(root)
    return ([f"{name} : sur le disque, absent de FACTS.json" for name in sorted(on_disk - written)]
            + [f"{name} : dans FACTS.json, absent du disque" for name in sorted(written - on_disk)])


def write_facts(path: Path, about: str, facts: dict[str, dict]) -> None:
    """Des faits au format de FACTS.json : [about], puis un fichier par ligne ; LF partout, comme le veut
    .gitattributes (sous Windows, write_text écrirait CRLF)."""
    entries = ",\n".join(f"  {json.dumps(name, ensure_ascii=False)}: {json.dumps(value, ensure_ascii=False)}"
                         for name, value in facts.items())
    path.write_text(f'{{\n "about": {json.dumps(about, ensure_ascii=False)},\n "files": {{\n{entries}\n }}\n}}\n',
                    encoding="utf-8", newline="\n")


def pdfs_under(root: Path) -> set[str]:
    """Les PDF du corpus sous [root], sans les jumeaux en clair ([TWINS]), qui n'en sont pas."""
    return {path.relative_to(root).as_posix() for path in root.rglob("*.pdf")
            if path.relative_to(root).parts[0] != TWINS}


if __name__ == "__main__":
    if len(sys.argv) != 3:
        print(__doc__)
        sys.exit(2)
    output = Path(sys.argv[1]).resolve()
    if (output / "p6").exists():
        print(f"{output / 'p6'} existe : régénérer le corpus de base périmerait p6. Le corpus se régénère en entier :"
              " effacer ses PDF et p6/, puis lancer make_corpus.py, puis make_corpus_p6.py.")
        sys.exit(2)
    sys.exit(Corpus(output, Path(sys.argv[2])).run())
