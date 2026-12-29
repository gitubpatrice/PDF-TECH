package com.pdftech.pdf_tech.testing;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.EnumSet;
import java.util.Set;

/**
 * Un fournisseur de documents d'essai (D-063, G.3), dans l'APK de test, donc sous une autre identité que l'appli : elle n'y
 * accède que par les permissions qu'il lui donne, comme chez un vrai. Un document vit dans un fichier de son nom, qui peut
 * porter un dossier : « Reçus/a.pdf ». Seul « .pdf », en minuscules, dit son type : un vrai fournisseur ne sait pas tout.
 *
 * <p>Le test lui dicte son caprice ({@link Mood}) par {@link FickleControls}.
 *
 * <p>En Java, et sans rien d'autre qu'Android : son processus ne charge que l'APK de test, d'où Gradle retire tout ce que
 * l'appli contient déjà, la bibliothèque de Kotlin comprise.
 */
public final class FickleProvider extends DocumentsProvider {
    public static final String ROOT = "racine";
    static final int CAPACITY = 100_000;
    private static final int CHUNK_BYTES = 8192;
    private static final long POLL_MILLIS = 20;
    private static final long LOADING_MILLIS = 500;
    private static final Set<Mood> SMALL_DISKS = EnumSet.of(Mood.FullAfterAWhile, Mood.KeepsWhatItHas, Mood.LosesTheEnd);
    private static final String[] COLUMNS = {
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_SIZE,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS,
    };

    static volatile Mood mood = Mood.Obliging;

    private Handler proxies;

    /** Voir {@link #keepAppFuse()}. */
    private ParcelFileDescriptor anchor;

    public enum Mood {
        Obliging,

        /** Le disque se remplit au bout de {@link #CAPACITY} octets. */
        FullAfterAWhile,

        /** De même, et rien ne se supprime. */
        KeepsWhatItHas,

        /** Au-delà de {@link #CAPACITY} octets, il dit « écrit » et n'écrit plus rien. */
        LosesTheEnd,
        ServesPipes,
        LiesAboutSizes,

        /** Il sert un tube, et l'abandonne à la moitié du document. */
        BreaksWhileReading,

        /** Il se lit, et ne se laisse pas écrire. */
        RefusesWrites,

        /** Un fournisseur en ligne qui attend le réseau : rien ne s'ouvre, jusqu'à ce que l'appli renonce. */
        NeverAnswers,

        /** De même, mais c'est du nom et de la taille qu'il ne dit rien, et il n'apprend pas que l'appli renonce. */
        NeverDescribes,

        /** D'un document, il ne dit rien, pas même qu'il manque ; il l'ouvre quand même. */
        SaysNothing,

        /** Il montre deux fois ce que contient un dossier. */
        RepeatsItself,

        /** Il échoue à lire un dossier. */
        BreaksWhileListing,

        /** Un fournisseur en ligne : le dossier est d'abord vide, et il dit chercher encore ; puis il prévient. */
        LoadsThenTells,

        /** De même, et il oublie de prévenir. */
        LoadsThenForgets,
    }

    static File folderOf(Context context) {
        File folder = new File(context.getFilesDir(), "documents");
        folder.mkdirs();
        return folder;
    }

    @Override
    public boolean onCreate() {
        HandlerThread thread = new HandlerThread("proxies");
        thread.start();
        proxies = new Handler(thread.getLooper());
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        return new MatrixCursor(new String[] {DocumentsContract.Root.COLUMN_ROOT_ID});
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        while (mood == Mood.NeverDescribes) SystemClock.sleep(POLL_MILLIS);
        MatrixCursor rows = new MatrixCursor(projection == null ? COLUMNS : projection);
        if (mood != Mood.SaysNothing) addRow(rows, documentId);
        return rows;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        MatrixCursor rows = new MatrixCursor(projection == null ? COLUMNS : projection);
        if (mood == Mood.BreaksWhileListing) throw new IllegalStateException("panne");
        if (mood == Mood.LoadsThenTells || mood == Mood.LoadsThenForgets) return stillLoading(rows, parentDocumentId);
        boolean isRoot = parentDocumentId.equals(ROOT);
        String[] names = (isRoot ? folderOf(getContext()) : fileOf(parentDocumentId)).list();
        if (names == null) throw new FileNotFoundException("dossier absent");
        for (int turn = mood == Mood.RepeatsItself ? 2 : 1; turn > 0; turn--) {
            for (String name : names) addRow(rows, isRoot ? name : parentDocumentId + "/" + name);
        }
        return rows;
    }

    /** {@code rows}, vides, et bientôt périmées : le dossier sera là un instant plus tard. */
    private Cursor stillLoading(MatrixCursor rows, String folder) {
        Uri address = DocumentsContract.buildChildDocumentsUri(getContext().getPackageName() + ".documents", folder);
        ContentResolver resolver = getContext().getContentResolver();
        boolean tells = mood == Mood.LoadsThenTells;
        Bundle state = new Bundle();
        state.putBoolean(DocumentsContract.EXTRA_LOADING, true);
        rows.setExtras(state);
        rows.setNotificationUri(resolver, address);
        proxies.postDelayed(() -> {
            mood = Mood.Obliging;
            if (tells) resolver.notifyChange(address, null);
        }, LOADING_MILLIS);
        return rows;
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        return parentDocumentId.equals(ROOT);
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName) {
        String free = displayName;
        try {
            for (int number = 1; !fileOf(free).createNewFile(); number++) free = number + "-" + displayName;
        } catch (IOException failed) {
            throw new IllegalStateException(failed);
        }
        return free;
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        if (mood == Mood.KeepsWhatItHas) throw new UnsupportedOperationException("suppression refusée");
        if (!fileOf(documentId).delete()) throw new FileNotFoundException("rien à supprimer");
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        File file = fileOf(documentId);
        if (!file.exists()) throw new FileNotFoundException("document absent");
        if (mood == Mood.NeverAnswers) waitForCancellation(signal);
        boolean writes = mode.contains("w");
        if (writes && mood == Mood.RefusesWrites) throw new SecurityException("lecture seule");
        try {
            if (writes && SMALL_DISKS.contains(mood)) return smallDisk(file);
            if (writes && mood == Mood.ServesPipes) return pipeInto(file);
            if (!writes && mood == Mood.BreaksWhileReading) return brokenPipeFrom(file);
        } catch (IOException failed) {
            throw new IllegalStateException(failed);
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }

    /** Un disque qui se remplit au bout de {@link #CAPACITY} octets : l'écriture reçoit alors ENOSPC, comme sur un vrai. */
    private ParcelFileDescriptor smallDisk(File file) throws IOException {
        keepAppFuse();
        Files.write(file.toPath(), new byte[0]);
        ProxyFileDescriptorCallback callback = new ProxyFileDescriptorCallback() {
            @Override
            public long onGetSize() {
                return file.length();
            }

            @Override
            public int onWrite(long offset, int size, byte[] data) throws ErrnoException {
                if (offset + size > CAPACITY) {
                    if (mood == Mood.LosesTheEnd) return size;
                    throw new ErrnoException("write", OsConstants.ENOSPC);
                }
                try (OutputStream target = new FileOutputStream(file, true)) {
                    target.write(data, 0, size);
                } catch (IOException failed) {
                    throw new ErrnoException("write", OsConstants.EIO, failed);
                }
                return size;
            }

            @Override
            public void onFsync() {
                // Rien à faire : chaque écriture ferme son fichier.
            }

            @Override
            public void onRelease() {
                // Rien à rendre.
            }
        };
        return proxyTo(callback);
    }

    /**
     * Un descripteur ouvert pour toute la vie du processus. Quand le dernier se ferme, Android démonte AppFuse, et une
     * ouverture qui tombe pendant ce démontage ne revient jamais (« Tried to add a mount to a closed bridge ») : la remise
     * d'un original, qui rouvre aussitôt le document qu'elle vient de fermer, y tombait parfois, et `vold` avec elle.
     */
    private synchronized void keepAppFuse() throws IOException {
        if (anchor != null) return;
        anchor = proxyTo(new ProxyFileDescriptorCallback() {
            /** Demandée dès l'ouverture. */
            @Override
            public long onGetSize() {
                return 0;
            }

            @Override
            public void onRelease() {
                // Rien à rendre.
            }
        });
    }

    private ParcelFileDescriptor proxyTo(ProxyFileDescriptorCallback callback) throws IOException {
        return getContext().getSystemService(StorageManager.class)
            .openProxyFileDescriptor(ParcelFileDescriptor.MODE_WRITE_ONLY, callback, proxies);
    }

    /** Sans signal, il attend jusqu'à la fin du test, comme un vrai. */
    private static void waitForCancellation(CancellationSignal signal) {
        while (mood == Mood.NeverAnswers) {
            if (signal != null) signal.throwIfCanceled();
            SystemClock.sleep(POLL_MILLIS);
        }
    }

    private static ParcelFileDescriptor pipeInto(File file) throws IOException {
        ParcelFileDescriptor[] ends = ParcelFileDescriptor.createReliablePipe();
        new Thread(() -> {
            try (InputStream source = new ParcelFileDescriptor.AutoCloseInputStream(ends[0]);
                    OutputStream target = new FileOutputStream(file)) {
                byte[] buffer = new byte[CHUNK_BYTES];
                for (int count = source.read(buffer); count >= 0; count = source.read(buffer)) target.write(buffer, 0, count);
            } catch (IOException failed) {
                throw new IllegalStateException(failed);
            }
        }).start();
        return ends[1];
    }

    private static ParcelFileDescriptor brokenPipeFrom(File file) throws IOException {
        byte[] content = Files.readAllBytes(file.toPath());
        ParcelFileDescriptor[] ends = ParcelFileDescriptor.createReliablePipe();
        new Thread(() -> {
            try {
                new FileOutputStream(ends[1].getFileDescriptor()).write(content, 0, content.length / 2);
                ends[1].closeWithError("réseau perdu");
            } catch (IOException left) {
                // L'appli n'a lu qu'un octet, pour savoir si le document est vide.
            }
        }).start();
        return ends[0];
    }

    private void addRow(MatrixCursor rows, String documentId) throws FileNotFoundException {
        File file = fileOf(documentId);
        boolean isRoot = documentId.equals(ROOT);
        if (!isRoot && !file.exists()) throw new FileNotFoundException("document absent");
        rows.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, documentId)
            .add(Document.COLUMN_DISPLAY_NAME, file.getName())
            // Faux exprès : rien ne doit dépendre de la taille qu'un fournisseur annonce.
            .add(Document.COLUMN_SIZE, mood == Mood.LiesAboutSizes ? 0 : file.length())
            .add(Document.COLUMN_MIME_TYPE, isRoot || file.isDirectory() ? Document.MIME_TYPE_DIR : typeOf(documentId))
            .add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_WRITE | Document.FLAG_SUPPORTS_DELETE);
    }

    private static String typeOf(String documentId) {
        return documentId.endsWith(".pdf") ? "application/pdf" : "application/octet-stream";
    }

    private File fileOf(String documentId) {
        return new File(folderOf(getContext()), documentId);
    }
}
