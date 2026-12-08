# Corpus de PDF d'essai — PDF Tech 2 (portage Kotlin)

Produit le 2026-12-08 par `tools/make_corpus.py` puis `tools/make_corpus_p6.py`, recopiés du prototype
`pdf_tech_kotlin_proto` (commits `70f5219` et `6450d40`). Environnement : `tools/requirements-corpus.txt` (pikepdf
10.18.3 / qpdf 12.4.2, reportlab 5.1.3, pyHanko 0.38.2, Pillow 13.0.0, Python 3.14.6) ; Edge headless 143
(`Edg/143.0.0.0`, `Skia/PDF m143`). Liste, tailles, empreintes SHA-256, pages et objet de chaque fichier :
`MANIFEST.tsv` et `p6/MANIFEST.tsv` ; ce que les tests attendent de chacun : `FACTS.json`.

**Règle (reprise de RFT) : aucun fichier n'est produit par PdfBox**, la bibliothèque du portage : on ne la teste
pas avec ses propres fichiers. Producteurs : Edge headless, reportlab, pikepdf/qpdf, pyHanko, Pillow, scripts.

**Aucune police tierce (D-054).** Le dépôt est public. Edge écrit en Liberation Sans 2.1.5 (SIL OFL 1.1,
`tools/fonts/`, la police que PdfBox-Android met déjà dans l'APK), chargée par `@font-face` sous un nom qu'aucune
police installée ne porte, sans police de repli ; reportlab n'emploie que les polices standard, non embarquées.
`tools/check_corpus_fonts.py` relit chaque PDF à la fin de chaque script : toute police embarquée qui n'est pas
Liberation Sans, toute police Type3, tout fichier qu'il ne peut pas relire en entier arrête le script. Vu échouer sur
le corpus du prototype : 17 fichiers refusés (les 16 en Segoe UI, et `cjk.pdf`), plus `p6/chiffre-xref-faux.pdf`.
Conséquence : le corpus n'a ni gras ni italique (seul le romain de Liberation 2.x est sur le poste ; un gras fabriqué
par Chromium serait écrit en Type3) ; les titres sont en graisse normale. Liberation Sans 2.1.5 ne forme pas les
ligatures fi / fl sous Edge : `texte-latin.pdf` porte les mots, pas les glyphes de ligature.

**Pas reproductible à l'octet** : dates et identifiants d'Edge, clés jetables. Les empreintes des manifestes sont
celles des fichiers produits ici ; les tests lisent les faits, pas les empreintes.

## Régénérer

Le corpus se régénère en entier (effacer `corpus/*.pdf` et `corpus/p6/` ; `make_corpus.py` refuse de tourner si
`p6/` existe, `make_corpus_p6.py` refuse un `p6/` existant) :

```
python -I -X utf8 tools/make_corpus.py corpus "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe"
python -I -X utf8 tools/make_corpus_p6.py corpus corpus/p6
python -I -X utf8 tools/check_corpus_fonts.py corpus --recursive
```

**Contrôles faits à la production** (code de sortie 1 au moindre écart, chaque écart listé) : chaque PDF sain s'ouvre
dans qpdf avec le nombre de pages déclaré ; chaque chiffré s'ouvre avec ses mots de passe utilisateur ET
propriétaire, et refuse un faux (contrôle négatif) ; ses révision et droits lus par qpdf sont ceux déclarés ; le
chiffré par certificat ne s'ouvre avec aucun mot de passe du corpus, et la clé de son destinataire (gardée en mémoire,
jamais écrite) le déchiffre ; chaque abîme est relu sur les octets ; chaque fichier sur le disque est dans
`FACTS.json`, et l'inverse ; garde des polices. Pour p6, en plus : les faits déclarés relus fichier par fichier
(révisions, structure, champs, `/UR3`, chiffrement, sentinelles, chaque signature intacte, valide, de confiance, avec
son DocMDP et son FieldMDP), puis recoupés avec `FACTS.json`.

## Mots de passe

| Fichier | Ouverture | Propriétaire |
|---|---|---|
| `chiffre-rc4-40.pdf`, `chiffre-rc4-128.pdf`, `chiffre-aes-128.pdf` | `motdepasse` | `proprietaire` |
| `chiffre-aes-256.pdf` | `été€2026` (non ASCII, R6) | `proprietaire` |
| `chiffre-aes-256-r5.pdf` | `motdepasse` (R5, déprécié : le format de « Protéger » en 1.13.7) | `proprietaire` |
| `chiffre-proprietaire-seul.pdf` | aucun | `proprietaire` (extraction et modification interdites) |
| `chiffre-certificat.pdf` | aucun mot de passe : `/Adobe.PubSec`, clé du destinataire jetable et perdue (D-004) | — |
| `p6/signe-chiffre.pdf`, `p6/chiffre-xref-faux.pdf` | `motdepasse` | `proprietaire` |

## `FACTS.json`

Les attentes des tests du moteur viennent des faits du générateur, pas de la mémoire de l'auteur du test
(architecture § 12). Une ligne par PDF, chemin relatif à `corpus/`. Tout est **relu par qpdf** (pikepdf) sur le
fichier produit, sauf `damaged`, `user`, `owner` et `structure_sound`, que seul le générateur connaît.

| Clé | Valeur |
|---|---|
| `damaged` | vrai pour les cinq fichiers abîmés, qui n'ont que cette clé |
| `pages` | nombre de pages ; null pour le chiffré par certificat (qpdf ne le lit pas) |
| `encryption` | null, ou `filter` (`Standard`, `Adobe.PubSec`) ; pour Standard : `revision` (R), `permissions` (P, entier signé de 32 bits), `user`, `owner` (mots de passe, `""` si aucun), `user_rights` (noms de `pikepdf.Permissions` vrais quand le fichier est ouvert avec le mot de passe utilisateur, triés) |
| `signatures` | champs `/FT /Sig` (arbre `/Fields` et `/Kids`) qui ont un `/V` |
| `certification` | `/P` des `/TransformParams` de la référence `/DocMDP` de `/Perms /DocMDP` (2 s'il manque), null sans `/Perms /DocMDP` |
| `usage_rights` | `/Perms` a `/UR3` ou `/UR` |
| `append_only` | bit 2 de `/AcroForm /SigFlags` |
| `perms` | `/Perms` présent |
| `structure_sound` | faux pour les fichiers au `startxref` faussé exprès (`p6/signe-xref-faux.pdf`, `p6/chiffre-xref-faux.pdf`) ; recoupé par qpdf, qui reconstruit la table des références de ces deux-là et d'eux seuls |

Pour le chiffré par certificat, tout est null sauf `damaged` et `encryption.filter`. Les faits propres à P6 (champs,
verrous FieldMDP, révisions, sentinelles) sont dans `tools/make_corpus_p6.py` (`FACTS`), et les résultats attendus
de chaque cas dans `p6/plan.json`.

## Repris du prototype, et retiré

Gardés : `texte-latin`, `long-250p`, `formulaire`, `tailles-variees`, les six `chiffre-*`, `rotation-crop`,
`flux-objets`, `annotations`, `xfa-hybride`, `signe-certificat`, les cinq abîmés, et **`signets`**, que P6 lit (deux
cas et la fusion `fusion-signets` de `p6/plan.json`). Ajouté : **`chiffre-certificat.pdf`** (D-004).

Retirés, ils reviendront avec le premier test qui les lit (D-054) : `image-exif-vignette`, `scanne-300dpi`,
`images-mixtes`, `photos-lourdes` (aucun test du moteur ne les lit encore), `cjk` (il faudra une police CJK libre),
et les `oracles/` (texte attendu). La sortie de PDF Tech 1.13.7 (`sorties-1137/`, faite sur un émulateur, qu'aucun
script ne refait) n'est pas reprise : son cas de P6 (`compresse-maximum-images-mixtes--metadata`, réécriture
complète d'un fichier non signé à deux révisions, cas que couvre aussi `historique.pdf`) est retiré ; `p6/plan.json`
a 74 cas, les 75 du prototype moins celui-là, identiques et dans le même ordre.

## Corpus de P6 (`p6/`) : enregistrer sans rien casser

13 fichiers produits (`p6/MANIFEST.tsv`) : signatures d'approbation, certifications DocMDP P = 1, 2 et 3, deux
signatures, champ verrouillé par FieldMDP, signé puis chiffré, signé sur flux d'objets, signé puis révision au
`startxref` faux, champ signature vide, droits d'usage `/UR3` seuls, historique à sentinelles, chiffré au `startxref`
faux. 13 fichiers repris du corpus de base. `p6/plan.json` : les 74 cas (fichier, ouverture, mot de passe,
modification, résultat que la règle D-049 exige), la fusion des signets et les sentinelles.

**Clé de signature jetable**, gardée en mémoire le temps du script ; seul le certificat reste,
`p6/certificat-corpus.crt` (PEM, racine de confiance du juge). Il s'appelle `.crt`, pas `.pem` comme dans le
prototype : le `.gitignore` du dépôt ignore tout `*.pem`, forme des clés. `signe-certificat.pdf` a son propre
certificat, non gardé.
