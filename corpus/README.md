# Corpus de PDF d'essai — PDF Tech 2 (portage Kotlin)

Produit le 2026-12-08 par `tools/make_corpus.py` puis `tools/make_corpus_p6.py`, recopiés du prototype
`pdf_tech_kotlin_proto` (commits `70f5219` et `6450d40`), puis `tools/make_corpus_limites.py` (les fichiers aux
limites, écrits pour la relecture adverse de l'étape 2.2 du socle) ; `p6/` et `limites/` régénérés le 2026-12-14
pour le fichier hybride signé de D-061 (faits et cas des autres fichiers inchangés, recoupés avant et après).
Environnement : `tools/requirements-corpus.txt`
(pikepdf 10.18.3 / qpdf 12.4.2, reportlab 5.1.3, pyHanko 0.38.2, Pillow 13.0.0, fontTools 4.68.0, Python 3.14.6) ;
Edge headless 143 (`Edg/143.0.0.0`, `Skia/PDF m143`). Liste, tailles, empreintes SHA-256, pages et objet de chaque
fichier : `MANIFEST.tsv`, `p6/MANIFEST.tsv` et `limites/MANIFEST.tsv` ; ce que les tests attendent de chacun :
`FACTS.json`.

**Règle (reprise de RFT) : aucun fichier n'est produit par PdfBox**, la bibliothèque du portage : on ne la teste
pas avec ses propres fichiers. Producteurs : Edge headless, reportlab, pikepdf/qpdf, pyHanko, Pillow, scripts.

**Aucune police tierce (D-054).** Le dépôt est public. Edge écrit en Liberation Sans 2.1.5 (SIL OFL 1.1,
`tools/fonts/`, la police que PdfBox-Android met déjà dans l'APK), chargée par `@font-face` sous un nom qu'aucune
police installée ne porte, sans police de repli ; reportlab n'emploie que les polices standard, non embarquées.
`tools/check_corpus_fonts.py` relit chaque PDF à la fin de chaque script : toute police embarquée qui n'est pas
Liberation Sans, ou pas dans sa version 2.1.5 (la 1.07.4 de pdf.js, sous GPL v2 avec exceptions, porte le même nom :
la garde lit la version dans le programme de la police, et vérifie d'abord l'empreinte de celle de `tools/fonts/`),
toute police Type3, tout fichier qu'il ne peut pas relire en entier arrête le script. D'un fichier que qpdf n'ouvre
pas (chiffré par certificat, abîmé), seul le nom se lit : le rapport le dit (« version non lue »). Vu échouer sur
le corpus du prototype : 17 fichiers refusés (les 16 en Segoe UI, et `cjk.pdf`), plus `p6/chiffre-xref-faux.pdf`.
Conséquence : le corpus n'a ni gras ni italique (seul le romain de Liberation 2.x est sur le poste ; un gras fabriqué
par Chromium serait écrit en Type3) ; les titres sont en graisse normale. Liberation Sans 2.1.5 ne forme pas les
ligatures fi / fl sous Edge : `texte-latin.pdf` porte les mots, pas les glyphes de ligature.

**Pas reproductible à l'octet** : dates et identifiants d'Edge, clés jetables. Les empreintes des manifestes sont
celles des fichiers produits ici ; les tests lisent les faits, pas les empreintes.

## Régénérer

Le corpus se régénère en entier, dans cet ordre (effacer `corpus/*.pdf`, `corpus/p6/` et `corpus/limites/` ;
`make_corpus.py` refuse de tourner si `p6/` existe, `make_corpus_p6.py` refuse un `p6/` existant,
`make_corpus_limites.py` un `limites/` existant). Chacun réécrit `FACTS.json` ; le dernier, avec tout le corpus.
`limites/` peut aussi se régénérer seul (effacer `corpus/limites/`, lancer la troisième ligne) : il dérive de
`p6/` sans le changer, et `FACTS.json` est relu sur tout le corpus (fait le 2026-12-09, étape 2.4, et le
2026-12-20, B.5.3). Les jumeaux en clair des chiffrés suivent (effacer d'abord `corpus/jumeaux/`), puis les oracles
(§ Corpus réel, § Oracle de l'analyse) :

```
python -I -X utf8 tools/make_corpus.py corpus "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe"
python -I -X utf8 tools/make_corpus_p6.py corpus corpus/p6
python -I -X utf8 tools/make_corpus_limites.py corpus
python -I -X utf8 tools/make_corpus_jumeaux.py corpus
python -I -X utf8 tools/check_corpus_fonts.py corpus --recursive
```

Les mots de passe sont écrits une seule fois, dans `tools/corpus_passwords.py`, que lit aussi la garde des polices
(qui n'a besoin d'aucun générateur : `tools/requirements-font-guard.txt`, ce qu'installe la CI).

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
| `limites/chiffre-aesv2-sans-longueur.pdf`, `limites/chiffre-impression-fidele-seule.pdf`, `limites/chiffre-r6-id-vide.pdf`, `limites/chiffre-xref-flux-tronque.pdf` | `motdepasse` | `proprietaire` |
| `limites/chiffre-r6-meme-mot-de-passe.pdf` | `proprietaire` | `proprietaire` (le même) |
| `limites/chiffre-proprietaire-vide.pdf` | `motdepasse` | aucun : sans mot de passe, il s'ouvre en propriétaire |
| `limites/chiffre-tabulations.pdf` | `mot⇥de⇥passe` (deux tabulations, U+0009) | `proprietaire` |
| `limites/chiffre-filtre-inconnu.pdf` | aucun : `/Filter /Inconnu`, que rien ne sait ouvrir | — |
| `limites/chiffre-r6-p-reecrit.pdf`, `limites/chiffre-r6-perms-sans-adb.pdf`, `limites/chiffre-r6-sans-perms.pdf` | aucun | `proprietaire` |
| `limites/chiffre-r5-sans-perms.pdf` | `motdepasse` | `proprietaire` |

## `FACTS.json`

Les attentes des tests du moteur viennent des faits du générateur, pas de la mémoire de l'auteur du test
(architecture § 12). Une ligne par PDF, chemin relatif à `corpus/`. Tout est **relu par qpdf** (pikepdf) sur le
fichier produit, sauf `damaged`, `encrypted`, `user`, `owner` et `structure_sound`, que seul le générateur connaît.

| Clé | Valeur |
|---|---|
| `damaged` | vrai pour les douze fichiers abîmés (les cinq de la base, sept de `limites/`), qui n'ont que cette clé, `encrypted` (vrai pour un chiffré abîmé : il ne doit jamais s'ouvrir comme en clair, même avec son mot de passe), `user` (ce mot de passe, null s'il n'est pas chiffré) et `structure_sound` |
| `pages` | nombre de pages ; null pour le chiffré par certificat (qpdf ne le lit pas) |
| `encryption` | null, ou `filter` (`Standard`, `Adobe.PubSec`, `Inconnu`) ; pour Standard : `revision` (R), `permissions` (P, entier signé de 32 bits), `user`, `owner` (mots de passe, `""` si aucun), `user_rights` (noms de `pikepdf.Permissions` vrais quand le fichier est ouvert avec le mot de passe utilisateur, triés), `reencryptable` (un rechiffrement en AES-256 garde les deux mots de passe tels quels : faux pour un propriétaire vide et un utilisateur qui ne l'est pas, ou pour un mot de passe que refuse SASLprep ; jugé par le générateur d'après RFC 4013, sans PdfBox, D-057) |
| `signatures` | champs `/FT /Sig` (arbre `/Fields` et `/Kids`) qui ont un `/V` |
| `certification` | `/P` des `/TransformParams` de la première référence `/DocMDP` de la signature que désigne `/Perms /DocMDP`, lu par prudence (D-056) : 2 si les paramètres ou leur `/P` manquent ; 1 si `/Perms /DocMDP` n'est pas un dictionnaire, n'a pas de référence `/DocMDP` ou des paramètres qui n'en sont pas un, ou si `/P` n'est pas un entier ; null sans `/Perms /DocMDP` |
| `signature_lock` | le `/P` le plus strict des signatures d'approbation (toutes, sauf celle de la certification) : celui du `/Lock` de leur champ et celui des `/TransformParams` de chaque référence `/FieldMDP` ou `/DocMDP` de leur signature ; 1 pour un `/P` qui n'est pas un entier ; null si aucune n'en porte |
| `locks` | les verrous des champs signature remplis : le `/Lock` du champ, puis chaque référence `/FieldMDP` de sa signature ; chacun `{action, fields}` (`/Action` sans sa barre, null s'il manque, paramètres compris ; les `/Fields` en chaînes, triés) |
| `usage_rights` | `/Perms` a `/UR3` ou `/UR` |
| `append_only` | bit 2 de `/AcroForm /SigFlags` |
| `structure_sound` | faux pour les quatre fichiers au `startxref` faussé exprès (`p6/signe-xref-faux.pdf`, `p6/chiffre-xref-faux.pdf`, `p6/certifie-chiffre-xref-faux.pdf`, `p6/chiffre-aes256-xref-faux.pdf`) ; recoupé par qpdf, qui reconstruit la table des références de ces quatre-là et d'eux seuls. Pour un abîmé : faux, sauf `corrompu-milieu` et les trois malformés de `limites/` dont la chaîne des références tient |

Pour un filtre de chiffrement inconnu, tout est null sauf `damaged` et `encryption.filter`, comme pour le certificat.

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
complète d'un fichier non signé à deux révisions, cas que couvre aussi `historique.pdf`) est retiré : `p6/plan.json`
reprenait 74 cas, les 75 du prototype moins celui-là, identiques et dans le même ordre ; D-056 en a ajouté 30
(§ Corpus de P6).

## Les limites (`limites/`) : ce que la relecture adverse a trouvé sans preuve

28 fichiers (`limites/MANIFEST.tsv`), chacun porteur d'une seule particularité, relue sur le fichier avant que rien
ne soit écrit. Les 11 premiers, mesurés sous Android (API 34) avec le moteur d'avant leurs correctifs, en
montraient chacun un défaut, ou prouvaient une branche jamais vue :

| Fichier | Particularité | Avant correctif |
|---|---|---|
| `chiffre-aesv2-sans-longueur` | R4 AES-128 sans `/Length` (conforme) | mot de passe utilisateur non retrouvé par le propriétaire |
| `chiffre-impression-fidele-seule` | R6, bit 12 sans le bit 3 | impression fidèle accordée sans impression |
| `chiffre-filtre-inconnu` | `/Filter /Inconnu` | refus juste (`UnknownEncryption`), branche jamais vue |
| `chiffre-r6-meme-mot-de-passe` | R6, utilisateur = propriétaire | juste, branche jamais vue |
| `chiffre-r6-id-vide` | R6, `/ID []` | `IndexOutOfBoundsException` à l'ouverture par le propriétaire |
| `droits-usage-ur` | `/Perms /UR` (la clé d'avant `/UR3`) | juste, branche jamais vue |
| `verrous-multiples` | `/Lock` d'action inconnue, deux références FieldMDP | la seconde FieldMDP perdue |
| `champ-kids-pas-un-tableau` | `/Kids 1` | `ClassCastException` |
| `champ-son-propre-parent` | un champ sans `/FT` qui est son propre `/Parent` | `StackOverflowError` |
| `tableaux-imbriques` | 60 000 tableaux imbriqués | `StackOverflowError` |
| `chiffre-xref-flux-tronque` | R6, table des références en flux, 40 derniers octets ôtés | ouvert **comme en clair**, quel que soit le mot de passe |

Les 9 suivants (étape 2.3, D-056) prouvent chacun une branche de la lecture prudente de ce que les signatures
permettent encore, écrite avec eux : tirés d'un fichier de `p6/` modifié par pikepdf (signature invalide : la règle
ne lit que la structure), relus par `certification` et `signature_lock` de `make_corpus.py` avant d'être écrits.

| Fichier | Tiré de, particularité | `certification`, `signature_lock` |
|---|---|---|
| `certification-p-illisible` | `certifie-p2`, `/P` est le nom `/Deux` | 1, null |
| `certification-pas-un-dictionnaire` | `certifie-p3`, `/Perms /DocMDP` est l'entier 3 | 1, 3 (sa signature n'est plus celle de la certification : sa référence DocMDP se lit en verrou) |
| `certification-sans-reference` | `certifie-p3`, signature sans `/Reference` | 1, null |
| `certification-parametres-pas-un-dictionnaire` | `certifie-p3`, `/TransformParams` est l'entier 3 | 1, null |
| `certification-sans-parametres` | `certifie-p3`, sans `/TransformParams` | 2, null |
| `certification-p-absent` | `certifie-p3`, `/TransformParams` sans `/P` | 2, null |
| `verrou-signature-transformation-seule` | `approbation-verrouillee-p1`, `/Lock` sans `/P` | null, 1 (lu dans la transformation FieldMDP) |
| `verrou-signature-p-illisible` | `approbation-verrouillee-p2`, `/Lock /P` est le nom `/Deux` | null, 1 (plus strict que le 2 de la transformation) |
| `verrou-signature-docmdp` | `approbation-verrouillee-p2`, plus une référence DocMDP de P = 1 (hors norme) | null, 1 |

Les 4 derniers (D-062, précisions de B.5.3) éprouvent `/Perms`, le bloc que la clé du fichier chiffre en R5 et R6
(« adb », `/P`, `/EncryptMetadata`), que PDFium vérifie et PdfBox ignore. Écrits octet par octet sur un chiffré de
pikepdf, à la même place (la clé du « propriétaire seul » se tire du mot de passe vide, par `/U` et `/UE`), puis
relus par qpdf et par PDFium (pypdfium2), d'accord avec cinq appareils le 2026-12-20 :

| Fichier | Particularité | PdfBox, qpdf, PDFium |
|---|---|---|
| `chiffre-r6-p-reecrit` | R6 « propriétaire seul », `/P` accorde l'impression que `/Perms` refuse | ouvert, ouvert, refusé |
| `chiffre-r6-perms-sans-adb` | R6 « propriétaire seul », `/Perms` déchiffré sans « adb » | ouvert, ouvert, refusé |
| `chiffre-r6-sans-perms` | R6 « propriétaire seul » sans `/Perms`, abîmé | illisible (jamais un mot de passe dit faux), refusé, refusé |
| `chiffre-r5-sans-perms` | R5 sans `/Perms`, abîmé | de même, avec son mot de passe ; sans, il le demande |

Base en reportlab (Helvetica, non embarquée), modifiée par pikepdf, pyHanko ou des octets écrits par le script.
Écarté après essai : un RC4 dont `/Length` est hors de 40 à 128 (0, 8, 256, en R3 comme en R4) n'est pas abîmé, qpdf
l'ouvre avec ses deux mots de passe.

## Jumeaux en clair (`jumeaux/`, D-062, précisions de B.5.3, point 9)

`tools/make_corpus_jumeaux.py` écrit, pour chaque chiffré sain par mot de passe de `FACTS.json` (21 le 2026-12-20),
le même document enregistré sans chiffrement par pikepdf, sous `jumeaux/` et au même chemin, relu en clair et au même
nombre de pages (`jumeaux/MANIFEST.tsv`). C'est l'oracle indépendant de la copie réécrite de la visionneuse, que
PdfBox écrit déchiffrée : elle doit se rendre comme le jumeau, page par page. Ce ne sont pas des fichiers du corpus :
`FACTS.json` ne les porte pas, aucun autre oracle ne les parcourt.

## Corpus de P6 (`p6/`) : enregistrer sans rien casser

23 fichiers produits (`p6/MANIFEST.tsv`). Les 13 repris du prototype : signature d'approbation, certifications
DocMDP P = 1, 2 et 3, deux signatures, champ verrouillé par FieldMDP, signé puis chiffré, signé sur flux d'objets,
signé puis révision au `startxref` faux, champ signature vide, droits d'usage `/UR3` seuls, historique à sentinelles,
chiffré au `startxref` faux. Les 8 de D-056 : certifié sans champ signé dans `/Fields` (`certifie-hors-formulaire`),
« ajouts seulement » sans signature (`ajouts-seulement`), signatures d'approbation qui verrouillent le document à
P = 1 et 2 (`approbation-verrouillee-p1`, `-p2`), signé avec droits d'usage (`signe-droits-usage`), chiffré en R4
AES sans droit d'annoter ni de remplir puis certifié P = 1 (`certifie-chiffre`), le même au `startxref` faux
(`certifie-chiffre-xref-faux`), chiffré R6 au `startxref` faux (`chiffre-aes256-xref-faux`). Celui de D-057 : un
R4 dont le mot de passe utilisateur porte deux tabulations, au `startxref` faux (`chiffre-tabulations-xref-faux`).
Celui de D-061 (E2) : une table hybride écrite octet pour octet par le script, comme Word (une table classique dont
`/XRefStm` désigne une table en flux, seule à déclarer les objets d'un flux d'objets), puis signée
(`signe-hybride`) ; ni qpdf ni pyHanko n'écrivent ce format, et un ajout du moteur y écrit deux tables. 13 fichiers
repris du corpus de base.

`p6/plan.json` : 108 cas (fichier, ouverture, mot de passe, genres de la modification, champ écrit, verdict que la
règle de D-049 et D-056 exige : tous les motifs d'un refus dans leur ordre, ou le mode, les conséquences, les avis et
le chiffrement d'un enregistrement permis), la fusion des signets et les sentinelles. Les 30 cas de D-056 couvrent
les refus à plusieurs motifs (jusqu'à trois), les modifications à plusieurs genres, le verrou des signatures
d'approbation, les droits d'usage perdus par un ajout, l'historique gardé d'un « ajouts seulement », et la
réparation d'un R6 ouvert par son seul propriétaire.

**Clé de signature jetable**, gardée en mémoire le temps du script ; seul le certificat reste,
`p6/certificat-corpus.crt` (PEM, racine de confiance du juge). Il s'appelle `.crt`, pas `.pem` comme dans le
prototype : le `.gitignore` du dépôt ignore tout `*.pem`, forme des clés. `signe-certificat.pdf` a son propre
certificat, non gardé.

## Corpus réel (`reel.json`, `reel-facts.json`) : des PDF publics, hors du dépôt (D-061, E2)

Ce qu'aucun générateur n'écrit : Word et sa table hybride, LibreOffice, deux moteurs TeX, un formulaire LiveCycle à
XFA et droits d'usage, une vraie signature CAdES ajoutée par une révision, un scan de copieur, un gros document
chiffré en RC4 au mot de passe utilisateur vide, un AES-256 aux droits retirés, 60 Mio de cartes en JPEG. Onze
fichiers, 88,5 Mio, choisis le 2026-12-15 pour leur adresse stable (Zenodo, commits épinglés, journal officiel) ;
`reel.json` dit pour chacun l'adresse, l'empreinte SHA-256, la taille, le producteur et la raison.

**Jamais dans le dépôt ni dans l'APK** : ils ne sont pas à nous. `tools/fetch_corpus_reel.py` les télécharge dans
`corpus-reel/` (ignoré par Git), refuse un fichier dont l'empreinte diffère, puis écrit `reel-facts.json`, leurs faits
relus comme ceux de `FACTS.json` (mêmes clés), sous `reel/<nom>`. Le propriétaire d'un chiffré n'est pas connu
(`owner` null), sauf s'il est le mot de passe utilisateur, que qpdf voit. `tools/make_oracle_pivoter.py` en tire les
cas réels de `pivoter.json`, après ceux du corpus versionné, que leur ajout ne change pas.

```
python -I -X utf8 tools/fetch_corpus_reel.py corpus corpus-reel
python -I -X utf8 tools/make_oracle_pivoter.py corpus
python -I -X utf8 tools/make_oracle_analyse.py corpus corpus-reel
adb -s <série> push corpus-reel/. /sdcard/Android/data/com.pdftech.pdf_tech.engine.test/files/corpus-reel/
```

La matrice et les familles (tube, annulations) jouent chacune les deux parts du corpus : sans le corpus réel sur l'appareil
(la CI), la part réelle s'arrête sur une hypothèse non tenue, sautée et jamais verte ; un corpus réel incomplet est un
échec. Le juge (`tools/check_pivoter.py --reel corpus-reel`) compare l'entrée exportée d'un cas réel à l'empreinte de
`reel.json`.

## Oracle de l'analyse d'une session (`analyse.json`, D-062, B.4, point 12)

`tools/make_oracle_analyse.py` le tire de `pivoter.json` (ce que PdfRenderer et PdfBox ouvrent sans mot de passe ;
une session montre aussi, par la copie réécrite de B.5.3, un chiffré que PdfRenderer refuse et que PdfBox ouvre par
le mot de passe utilisateur vide) et des fichiers des deux parts, le corpus réel vérifié par ses empreintes : taille, chiffrement nommé, bornes du compte
d'objets de la passe d'avant PdfBox, régularité et places de l'arbre des pages, par la règle du moteur réécrite en
Python. `SessionAnalysisCorpusTest` en calcule l'issue de chaque analyse sous les plafonds de l'appareil. Il dit aussi les
pages où un lecteur dessine des annotations (`markup`) et des champs de formulaire (`fields`), lues par la règle de PDFium
(D-062, D.4, points 3 et 4) : `SessionCorpusTest` y attend un calque, et seulement là. À régénérer après `pivoter.json`,
donc après tout changement du corpus.

## Oracle des mots d'une page (`texte.json`, D-062, D.1)

`tools/make_oracle_texte.py` le tire de PDFium (pypdfium2) : pour chaque fichier versionné que PdfBox ouvre dans une
session (`analyse.json`), et chaque page, les caractères visibles dans l'ordre où PDFium les lit, et leurs centres en
dixièmes de point ; d'un chiffré, son jumeau en clair. `PageWordsCorpusTest` y compare les mots du moteur, au caractère
et à la place. À régénérer après `analyse.json`, donc après tout changement du corpus.
