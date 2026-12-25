package app.openhikes;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * Serves GPX fixtures the way a real document provider does: a content:// URI, a pipe (so the
 * stream cannot seek and its length is unknown to the reader), and failures a provider can cause.
 *
 * <p>This is Java on purpose: the test APK's provider runs in the test package's own process, which
 * has no Kotlin runtime.
 *
 * <p>Paths: {@code /asset/<path>} a fixture asset of the test APK; {@code /bytes/<n>} n filler
 * bytes (for the size limit); {@code /missing} cannot be opened.
 *
 * <p>Query parameters: {@code nosize=1} (no size reported), {@code revoked=1} (opening throws
 * SecurityException), {@code delay=<ms>} (the first byte arrives that much later), {@code
 * name=<display name>}.
 */
public class TestGpxProvider extends ContentProvider {

    public static final String AUTHORITY = "app.openhikes.test.gpx";

    public static Uri asset(String path) {
        return asset(path, "");
    }

    public static Uri asset(String path, String query) {
        return Uri.parse("content://" + AUTHORITY + "/asset/" + path + (query.isEmpty() ? "" : "?" + query));
    }

    public static Uri bytes(long count, String query) {
        return Uri.parse("content://" + AUTHORITY + "/bytes/" + count + (query.isEmpty() ? "" : "?" + query));
    }

    public static Uri missing() {
        return Uri.parse("content://" + AUTHORITY + "/missing");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        boolean withSize = !"1".equals(uri.getQueryParameter("nosize"));
        String name = uri.getQueryParameter("name");
        if (name == null) name = uri.getLastPathSegment();
        MatrixCursor cursor = withSize
                ? new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE})
                : new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME});
        if (withSize) {
            cursor.addRow(new Object[] {name, size(uri)});
        } else {
            cursor.addRow(new Object[] {name});
        }
        return cursor;
    }

    private Long size(Uri uri) {
        List<String> segments = uri.getPathSegments();
        if (segments.isEmpty()) return null;
        try {
            if ("bytes".equals(segments.get(0))) return Long.parseLong(segments.get(1));
            if ("asset".equals(segments.get(0))) {
                try (InputStream in = getContext().getAssets().open(assetPath(uri))) {
                    return (long) in.available();
                }
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return null;
    }

    private static String assetPath(Uri uri) {
        List<String> segments = uri.getPathSegments();
        StringBuilder path = new StringBuilder();
        for (int i = 1; i < segments.size(); i++) {
            if (i > 1) path.append('/');
            path.append(segments.get(i));
        }
        return path.toString();
    }

    @Override
    public ParcelFileDescriptor openFile(final Uri uri, String mode) throws FileNotFoundException {
        if ("1".equals(uri.getQueryParameter("revoked"))) throw new SecurityException("access revoked");
        List<String> segments = uri.getPathSegments();
        final String kind = segments.isEmpty() ? "" : segments.get(0);
        if (!"asset".equals(kind) && !"bytes".equals(kind)) throw new FileNotFoundException("no such document");
        String delayParameter = uri.getQueryParameter("delay");
        final long delayMs = delayParameter == null ? 0L : Long.parseLong(delayParameter);

        final ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException e) {
            throw new FileNotFoundException("no pipe");
        }
        new Thread(() -> {
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                if (delayMs > 0) Thread.sleep(delayMs);
                if ("asset".equals(kind)) {
                    try (InputStream in = getContext().getAssets().open(assetPath(uri))) {
                        byte[] buffer = new byte[16 * 1024];
                        int read;
                        while ((read = in.read(buffer)) >= 0) out.write(buffer, 0, read);
                    }
                } else {
                    byte[] chunk = new byte[64 * 1024];
                    java.util.Arrays.fill(chunk, (byte) ' ');
                    long left = Long.parseLong(uri.getPathSegments().get(1));
                    while (left > 0) {
                        int n = (int) Math.min(left, chunk.length);
                        out.write(chunk, 0, n);
                        left -= n;
                    }
                }
            } catch (IOException | InterruptedException | RuntimeException e) {
                // The reader stopped early (cancelled, or refused the size): nothing left to deliver.
            }
        }).start();
        return pipe[0];
    }

    @Override
    public String getType(Uri uri) {
        return "application/gpx+xml";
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
