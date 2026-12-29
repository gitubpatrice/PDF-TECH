package com.pdftech.pdf_tech.testing;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;

/**
 * Les commandes de {@link FickleProvider}, dans le même processus : son caprice, ses documents, et les permissions qu'il
 * donne à l'appli, comme le sélecteur du système. À part, car Android refuse à une appli tout appel à un fournisseur de
 * documents tant qu'aucune permission ne lui en a été donnée. En Java pour la même raison que lui.
 */
public final class FickleControls extends ContentProvider {
    private static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final int READ_AND_WRITE = READ | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static final int LASTING = Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        try {
            return obey(method, arg, extras);
        } catch (IOException failed) {
            throw new IllegalStateException(failed);
        }
    }

    private Bundle obey(String method, String arg, Bundle extras) throws IOException {
        File folder = FickleProvider.folderOf(getContext());
        Bundle answer = new Bundle();
        switch (method) {
            case "mood":
                FickleProvider.mood = FickleProvider.Mood.valueOf(arg);
                break;
            case "clear":
                empty(folder);
                break;
            case "put":
                File target = new File(folder, arg);
                target.getParentFile().mkdirs();
                Files.write(target.toPath(), extras.getByteArray("bytes"));
                break;
            case "read":
                File file = new File(folder, arg);
                if (file.exists()) answer.putByteArray("bytes", Files.readAllBytes(file.toPath()));
                break;
            case "grant":
                getContext().grantUriPermission(getCallingPackage(), Uri.parse(arg), READ_AND_WRITE | LASTING);
                break;
            case "grantRead":
                // Ce qu'un test a offert avant reste offert, même rendu : la lecture seule ne le serait pas.
                getContext().revokeUriPermission(Uri.parse(arg), READ_AND_WRITE);
                getContext().grantUriPermission(getCallingPackage(), Uri.parse(arg), READ | LASTING);
                break;
            case "share":
                // Comme une appli qui a mis un PDF dans les téléchargements, et ne nous le prête que pour cette fois.
                Uri shared = getContext().getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pdfNamed(arg));
                try (OutputStream content = getContext().getContentResolver().openOutputStream(shared)) {
                    content.write(extras.getByteArray("bytes"));
                }
                getContext().grantUriPermission(getCallingPackage(), shared, READ);
                answer.putParcelable("document", shared);
                break;
            case "unshare":
                getContext().getContentResolver().delete(Uri.parse(arg), null, null);
                break;
            default:
                throw new IllegalArgumentException("commande inconnue : " + method);
        }
        return answer;
    }

    private static void empty(File folder) throws IOException {
        File[] files = folder.listFiles();
        for (File file : files == null ? new File[0] : files) {
            if (file.isDirectory()) empty(file);
            Files.delete(file.toPath());
        }
    }

    private static ContentValues pdfNamed(String name) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
        return values;
    }

    @Override
    public Cursor query(Uri uri, String[] columns, String where, String[] values, String order) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String where, String[] values) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String where, String[] arguments) {
        return 0;
    }
}
