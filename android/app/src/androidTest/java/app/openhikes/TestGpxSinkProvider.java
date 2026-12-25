package app.openhikes;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;

/**
 * A document provider to <em>write</em> to, behaving the way real ones do: a content:// URI, a
 * document created empty before the app writes (as the system picker does), optionally a pipe (so
 * the app's stream cannot seek), and the failures a provider can cause.
 *
 * <p>Java on purpose: the test APK's provider runs in the test package's own process, which has no
 * Kotlin runtime. It is a different process from the app, so every check goes through the
 * ContentResolver, as a real destination would.
 *
 * <p>Documents are {@code content://app.openhikes.test.gpxout/doc/<id>}. Query parameters:
 * <ul>
 *   <li>{@code pipe=1} the app writes into a pipe (never seekable); the provider copies it to the file;
 *   <li>{@code failafter=<n>} pipe whose reader stops after n bytes: the app's later write fails
 *       (0 = there is no reader at all);
 *   <li>{@code delay=<ms>} pipe whose reader starts that late, so the app's write blocks;
 *   <li>{@code readonly=1} opening for writing throws SecurityException;
 *   <li>{@code notfound=1} opening throws FileNotFoundException;
 *   <li>{@code nullstream=1} opening returns null;
 *   <li>{@code nosize=1} the size is not reported; {@code nodelete=1} delete is unsupported.
 * </ul>
 *
 * <p>{@code call()} methods (for tests): {@code create} (arg = id, extra {@code preexisting} = n
 * bytes), {@code state} (arg = id; returns exists, length, bytes), {@code reset}, and the framework's
 * {@code android:deleteDocument}.
 */
public class TestGpxSinkProvider extends ContentProvider {

    public static final String AUTHORITY = "app.openhikes.test.gpxout";

    public static Uri doc(String id) {
        return doc(id, "");
    }

    public static Uri doc(String id, String query) {
        return Uri.parse("content://" + AUTHORITY + "/doc/" + id + (query.isEmpty() ? "" : "?" + query));
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File dir() {
        File dir = new File(getContext().getCacheDir(), "gpxout");
        dir.mkdirs();
        return dir;
    }

    private File fileFor(Uri uri) {
        String id = uri.getLastPathSegment();
        if (id == null || !id.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("bad id");
        return new File(dir(), id);
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        try {
            switch (method) {
                case "create": {
                    File file = fileFor(Uri.parse("content://x/doc/" + arg));
                    int existing = extras == null ? 0 : extras.getInt("preexisting", 0);
                    try (FileOutputStream stream = new FileOutputStream(file, false)) {
                        byte[] filler = new byte[existing];
                        Arrays.fill(filler, (byte) 'x');
                        stream.write(filler);
                    }
                    return out;
                }
                case "state": {
                    File file = fileFor(Uri.parse("content://x/doc/" + arg));
                    out.putBoolean("exists", file.exists());
                    out.putLong("length", file.exists() ? file.length() : -1L);
                    if (file.exists()) {
                        byte[] bytes = new byte[(int) file.length()];
                        try (InputStream in = new FileInputStream(file)) {
                            int off = 0;
                            while (off < bytes.length) {
                                int n = in.read(bytes, off, bytes.length - off);
                                if (n < 0) break;
                                off += n;
                            }
                        }
                        out.putByteArray("bytes", bytes);
                    }
                    return out;
                }
                case "reset": {
                    File[] files = dir().listFiles();
                    if (files != null) for (File f : files) f.delete();
                    return out;
                }
                case "android:deleteDocument": {
                    Uri target = extras.getParcelable("uri");
                    if ("1".equals(target.getQueryParameter("nodelete"))) {
                        throw new UnsupportedOperationException("delete not supported");
                    }
                    if (!fileFor(target).delete()) throw new IllegalStateException("not deleted");
                    return out;
                }
                default:
                    return super.call(method, arg, extras);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file = fileFor(uri);
        boolean withSize = !"1".equals(uri.getQueryParameter("nosize"));
        MatrixCursor cursor = withSize
                ? new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE})
                : new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME});
        if (!file.exists()) return cursor;
        if (withSize) {
            cursor.addRow(new Object[] {file.getName(), file.length()});
        } else {
            cursor.addRow(new Object[] {file.getName()});
        }
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = fileFor(uri);
        if (!mode.contains("w")) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);

        if ("1".equals(uri.getQueryParameter("readonly"))) throw new SecurityException("write access revoked");
        if ("1".equals(uri.getQueryParameter("notfound"))) throw new FileNotFoundException("gone");
        if ("1".equals(uri.getQueryParameter("nullstream"))) return null;
        if (!file.exists()) throw new FileNotFoundException("the document was not created");

        boolean truncate = mode.contains("t");
        String failAfter = uri.getQueryParameter("failafter");
        String delay = uri.getQueryParameter("delay");
        boolean pipe = "1".equals(uri.getQueryParameter("pipe")) || failAfter != null || delay != null;
        if (!pipe) {
            int flags = ParcelFileDescriptor.MODE_WRITE_ONLY | (truncate ? ParcelFileDescriptor.MODE_TRUNCATE : 0);
            return ParcelFileDescriptor.open(file, flags);
        }

        final ParcelFileDescriptor[] fds;
        try {
            if (truncate) new FileOutputStream(file, false).close();
            fds = ParcelFileDescriptor.createPipe();
        } catch (IOException e) {
            throw new FileNotFoundException("no pipe");
        }
        final long limit = failAfter == null ? Long.MAX_VALUE : Long.parseLong(failAfter);
        final long delayMs = delay == null ? 0L : Long.parseLong(delay);
        if (limit == 0L) {
            // Nobody reads: the first write to the pipe fails with a broken pipe.
            try {
                fds[0].close();
            } catch (IOException ignored) {
                // nothing to do
            }
            return fds[1];
        }
        new Thread(() -> {
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(fds[0]);
                 OutputStream out = new FileOutputStream(file, true)) {
                if (delayMs > 0) Thread.sleep(delayMs);
                byte[] buffer = new byte[8 * 1024];
                long copied = 0;
                int read;
                while (copied < limit && (read = in.read(buffer, 0, (int) Math.min(buffer.length, limit - copied))) >= 0) {
                    out.write(buffer, 0, read);
                    copied += read;
                }
            } catch (IOException | InterruptedException e) {
                // The writer went away: what was copied stays, as a real provider's partial file would.
            }
        }).start();
        return fds[1];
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
