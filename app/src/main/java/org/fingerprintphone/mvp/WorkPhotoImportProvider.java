package org.fingerprintphone.mvp;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.CrossProfileApps;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** The Android URI grant is necessary but does not by itself authorize a read. */
public final class WorkPhotoImportProvider extends ContentProvider {
    static final String PHOTO_PATH = "/photo/";
    private static final String DIRECTORY = "one-time-work-photo";
    private static final long LIFETIME_MILLIS = 5 * 60_000;
    private static final Object FILE_LOCK = new Object();

    static String authority(Context context) {
        return context.getPackageName() + "." + DIRECTORY;
    }

    static boolean isPhotoUri(Context context, Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || !authority(context).equals(uri.getHost())
                || uri.getQuery() != null || uri.getFragment() != null || uri.getPathSegments().size() != 2) {
            return false;
        }
        String token = uri.getLastPathSegment();
        try {
            return token != null && UUID.fromString(token).toString().equals(token)
                    && (PHOTO_PATH + token).equals(uri.getEncodedPath());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static Uri stage(Context context, byte[] jpeg) throws IOException {
        UserManager users = context.getSystemService(UserManager.class);
        if (users == null || users.isManagedProfile() || !PhotoImportLimits.hasNoPrivateJpegMetadata(jpeg)) {
            throw new IOException("No eligible personal photo");
        }
        Context application = context.getApplicationContext();
        String token = UUID.randomUUID().toString();
        Uri uri = new Uri.Builder().scheme("content").authority(authority(application))
                .encodedPath(PHOTO_PATH + token).build();
        synchronized (FILE_LOCK) {
            File directory = new File(application.getCacheDir(), DIRECTORY);
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("No private photo store");
            purgeExpired(directory);
            File file = path(application, uri);
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(jpeg);
            } catch (IOException unavailable) {
                if (file.exists()) file.delete();
                throw unavailable;
            }
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> discard(application, uri), LIFETIME_MILLIS);
        return uri;
    }

    static void discard(Context context, Uri uri) {
        if (!isPhotoUri(context, uri)) return;
        synchronized (FILE_LOCK) {
            File file = path(context, uri);
            if (file.exists()) file.delete();
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context context = getContext();
        if (context == null || !"r".equals(mode) || !isPhotoUri(context, uri) || !isOwnWorkCaller(context)) {
            throw new FileNotFoundException("Photo import unavailable");
        }
        synchronized (FILE_LOCK) {
            File file = path(context, uri);
            if (!file.isFile() || expired(file) || file.length() <= 0
                    || file.length() > PhotoImportLimits.MAX_TRANSFER_BYTES) {
                discard(context, uri);
                throw new FileNotFoundException("Photo import expired");
            }
            ParcelFileDescriptor stream = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            // The open descriptor retains the data while the pathname is removed before any second read.
            if (!file.delete()) {
                try { stream.close(); } catch (IOException ignored) { }
                throw new FileNotFoundException("Could not consume photo import");
            }
            return stream;
        }
    }

    private boolean isOwnWorkCaller(Context context) {
        UserHandle target = UserHandle.getUserHandleForUid(Binder.getCallingUid());
        if (Process.myUserHandle().equals(target)) return false;
        try {
            if (!context.getPackageName().equals(getCallingPackage())) return false;
            long identity = Binder.clearCallingIdentity();
            try {
                UserManager users = context.getSystemService(UserManager.class);
                CrossProfileApps profiles = context.getSystemService(CrossProfileApps.class);
                if (users == null || profiles == null || users.isManagedProfile()) return false;
                List<UserHandle> candidates = profiles.getTargetUserProfiles();
                return candidates.size() == 1 && candidates.contains(target)
                        && (Build.VERSION.SDK_INT < 35 || profiles.isManagedProfile(target));
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        } catch (SecurityException | IllegalStateException unavailable) {
            return false;
        }
    }

    private static File path(Context context, Uri uri) {
        return new File(new File(context.getCacheDir(), DIRECTORY), uri.getLastPathSegment() + ".jpg");
    }

    private static void purgeExpired(File directory) {
        File[] stale = directory.listFiles(file -> file.getName().endsWith(".jpg") && expired(file));
        if (stale != null) for (File file : stale) file.delete();
    }

    private static boolean expired(File file) {
        long age = System.currentTimeMillis() - file.lastModified();
        return age < 0 || age >= LIFETIME_MILLIS;
    }

    @Override public String getType(Uri uri) { return "image/jpeg"; }
    @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
}
