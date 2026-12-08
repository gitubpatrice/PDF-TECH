# Règles R8 de PDF Tech (module :app ; celles du moteur sont ses règles de consommateur, engine/consumer-rules.pro).
# Compose et AndroidX apportent les leurs. Chaque règle ajoutée ici dit ce qu'elle garde et ce qui cassait sans elle.

# ---- Aucun appel de journal Java en release (R-25, docs/03-ARCHITECTURE.md §11) --------------------------------
# Aucun contenu de l'utilisateur (nom ou chemin de fichier, texte, mot de passe) ne doit atteindre logcat. Côté
# Java, aucun appel de journal, bibliothèques comprises : PdfBox-Android appelle android.util.Log dans 142 classes
# et printStackTrace (lu dans son bytecode) ; androidx.concurrent passe par java.util.logging. R8 retire ces
# appels. Les impressions directes sur System.out et System.err ne se retirent pas sans risque (un PrintStream peut
# écrire dans un fichier) : celles des bibliothèques sont relues une à une. tools/check-release-dex.py vérifie le
# tout sur le dex de chaque APK de release. Le natif (Tesseract, le pdfium d'Android) n'est pas concerné : un test
# sur la release relit logcat.
-assumevalues class android.util.Log {
    public static boolean isLoggable(java.lang.String, int) return false;
}
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
    public static java.lang.String getStackTraceString(java.lang.Throwable);
}
-assumenosideeffects class java.lang.Throwable {
    public void printStackTrace();
}
# java.util.logging écrit dans logcat sur Android. Mesuré le 2026-12-08 : deux Logger.log dans
# androidx.concurrent.futures.AbstractResolvableFuture, textes fixes plus l'exception.
-assumevalues class java.util.logging.Logger {
    public boolean isLoggable(java.util.logging.Level) return false;
}
-assumenosideeffects class java.util.logging.Logger {
    public void log(...);
    public void logp(...);
    public void logrb(...);
    public void severe(...);
    public void warning(...);
    public void info(...);
    public void config(...);
    public void fine(...);
    public void finer(...);
    public void finest(...);
    public void entering(...);
    public void exiting(...);
    public void throwing(...);
}
