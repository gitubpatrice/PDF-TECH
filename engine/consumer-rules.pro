# Règles R8 du moteur, appliquées à l'APK de `:app` qui l'embarque (règles de consommateur). Chaque règle dit ce
# qu'elle garde et ce qui cassait sans elle. Celles du service arrivent avec lui.

# ---- PdfBox-Android 2.0.27.0 (docs/03-ARCHITECTURE.md §13) ---------------------------------------------------
# Ses propres règles de consommateur gardent les SecurityHandler qu'il construit par réflexion. Elles ne couvrent
# pas son décodeur JPEG 2000 optionnel (com.gemalto.jp2, non livré) : R8 échoue sur ses classes absentes sans
# cette ligne (mesuré par Read Files Tech, `app/proguard-rules.pro:40-44`, commit 3f474a8, aussi en négatif).
-dontwarn com.gemalto.jp2.**
