package org.fingerprintphone.mvp;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.UserHandle;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;
import java.util.regex.Pattern;

public final class StagedApkProvider extends ContentProvider {
    static final String APK_MIME = "application/vnd.android.package-archive";
    private static final String AUTHORITY_SUFFIX = ".verified-updates";
    private static final String APK_PATH = "apk";
    private static final Pattern TOKEN = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.apk");

    static Uri uriFor(Context context, UpdateVerifier.Artifact artifact) {
        return uriFor(context, artifact.file());
    }

    static Uri uriFor(Context context, File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(context.getPackageName() + AUTHORITY_SUFFIX)
                .appendPath(APK_PATH)
                .appendPath(file.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return resolve(uri) == null ? null : APK_MIME;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolve(uri);
        if (!"r".equals(mode) || file == null) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file = resolve(uri);
        if (file == null) return null;
        String[] columns = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            row.add(switch (column) {
                case OpenableColumns.DISPLAY_NAME -> "fingerprint-phone-update.apk";
                case OpenableColumns.SIZE -> file.length();
                default -> null;
            });
        }
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String where, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String where, String[] args) {
        throw new UnsupportedOperationException();
    }

    private File resolve(Uri uri) {
        Context context = getContext();
        if (context == null || uri == null
                || !UserHandle.getUserHandleForUid(Binder.getCallingUid()).equals(Process.myUserHandle())
                || !(context.getPackageName() + AUTHORITY_SUFFIX).equals(uri.getAuthority())
                || uri.getQuery() != null || uri.getFragment() != null) {
            return null;
        }
        List<String> parts = uri.getPathSegments();
        if (parts.size() != 2 || !APK_PATH.equals(parts.get(0))) {
            return null;
        }
        return existingFile(context, parts.get(1));
    }

    static File existingFile(Context context, String name) {
        if (name == null || !TOKEN.matcher(name).matches()) return null;
        File stage = new File(UpdateVerifier.privateStageDirectory(context), name);
        return java.nio.file.Files.isRegularFile(stage.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) ? stage : null;
    }
}
