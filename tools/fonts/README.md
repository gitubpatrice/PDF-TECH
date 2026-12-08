# Police du corpus de test (D-054)

`LiberationSans-Regular.ttf` : **Liberation Sans 2.1.5**, sous **SIL Open Font License 1.1** (`LICENSE-OFL.txt`,
copie du dépôt amont `liberationfonts/liberation-fonts`). Nom de police réservé : « Liberation ».

- **Origine** : le fichier que PdfBox-Android 2.0.27.0 embarque déjà dans l'APK
  (`assets/com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf` de son AAR ; D-036), copié tel quel.
  SHA-256 `76d04c18ea243f426b7de1f3ad208e927008f961dc5945e5aad352d0dfde8ee8`, 410 712 octets.
- **Rôle** : la seule police qu'Edge headless emploie pour écrire le corpus (`tools/make_corpus.py`, @font-face).
  Le dépôt est public : aucun PDF du corpus n'embarque de police qu'il ne peut pas redistribuer.
  `tools/check_corpus_fonts.py` le vérifie sur chaque PDF.
- **Pourquoi pas les Liberation de `pdfjs-dist`** : ses `LiberationSans-*.ttf` sont la version 1.07.4, sous la licence
  Liberation de Red Hat (GPL v2 avec exceptions), pas l'OFL. La 2.x n'existe sur ce poste qu'en romain : le corpus
  n'a ni gras ni italique (titres en graisse normale ; Chromium n'a pas le droit d'en fabriquer, Skia les écrirait en
  polices Type3, que la garde refuse).
