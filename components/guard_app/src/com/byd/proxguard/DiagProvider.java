package com.byd.proxguard;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * v0.21.0 D10: minimal content provider (no androidx dependency) to hand the diagnostic zip
 * to the system share sheet (ACTION_SEND + FLAG_GRANT_READ_URI_PERMISSION).
 * Serves only cache/diag/BYDBeacon-diag-*.zip; read-only.
 */
public class DiagProvider extends ContentProvider {
    public static final String AUTHORITY = DiagExport.AUTHORITY;

    @Override
    public boolean onCreate() {
        return true;
    }

    private File fileFor(Uri uri) throws FileNotFoundException {
        String name = uri == null ? null : uri.getLastPathSegment();
        if (name == null || !name.startsWith("BYDBeacon-diag-") || !name.endsWith(".zip")
                || name.indexOf('/') >= 0 || name.indexOf("..") >= 0) {
            throw new FileNotFoundException("bad name " + name);
        }
        if (getContext() == null) throw new FileNotFoundException("no ctx");
        File f = new File(new File(getContext().getCacheDir(), DiagExport.DIR_NAME), name);
        if (!f.isFile()) throw new FileNotFoundException(name);
        return f;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "application/zip";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = fileFor(uri);
            MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            c.addRow(new Object[]{f.getName(), f.length()});
            return c;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
