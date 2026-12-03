package com.monostr.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Another app's files for ShareTargetTest, in the test APK's own process and uid: {@code pic.png} a small picture,
 * {@code video.mp4} some bytes typed as a video, {@code bad-type} throws when asked its type, {@code bad-open} has a picture
 * type and throws when opened, {@code slow.png} is a picture whose open blocks for {@link #SLOW_MS} first. Java: the test APK's own process has no Kotlin standard library (the app holds it).
 */
public class ShareTestProvider extends ContentProvider {
    public static final String AUTHORITY = "sharetest.files";
    public static final int VIDEO_BYTES = 4096;
    public static final long SLOW_MS = 6_000;

    public static Uri uri(String name) {
        return Uri.parse("content://" + AUTHORITY + "/" + name);
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if ("pic.png".equals(name) || "bad-open".equals(name) || "slow.png".equals(name)) return "image/png";
        if ("video.mp4".equals(name)) return "video/mp4";
        if ("bad-type".equals(name)) throw new SecurityException("no type for you");
        return null;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if ("bad-open".equals(name) || "bad-type".equals(name)) throw new IllegalStateException("no file for you");
        if ("slow.png".equals(name)) {
            try {
                Thread.sleep(SLOW_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            name = "pic.png";
        }
        File file = new File(getContext().getCacheDir(), "sharetest-" + name);
        if (!file.exists()) {
            try (FileOutputStream out = new FileOutputStream(file)) {
                if ("pic.png".equals(name)) {
                    Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out);
                } else if ("video.mp4".equals(name)) {
                    byte[] bytes = new byte[VIDEO_BYTES];
                    for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) i;
                    out.write(bytes);
                } else {
                    throw new FileNotFoundException();
                }
            } catch (IOException e) {
                file.delete();
                throw new FileNotFoundException();
            }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
