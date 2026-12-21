package pro.pixelx;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Shows files/projects/ as "PixelX" in the system file picker and in compatible file managers. */
public class ProjectsProvider extends DocumentsProvider {
    private static final String AUTHORITY = "pro.pixelx.documents";
    private static final String ROOT_ID = "projects";

    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE, Root.COLUMN_ICON, Root.COLUMN_FLAGS};
    private static final String[] DOC_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS};

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : ROOT_COLUMNS);
        c.newRow()
                .add(Root.COLUMN_ROOT_ID, ROOT_ID)
                .add(Root.COLUMN_DOCUMENT_ID, ROOT_ID)
                .add(Root.COLUMN_TITLE, "PixelX")
                .add(Root.COLUMN_ICON, android.R.drawable.sym_def_app_icon)
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD
                        | Root.FLAG_LOCAL_ONLY);
        return c;
    }

    @Override
    public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLUMNS);
        add_row(c, file(id));
        return c;
    }

    @Override
    public Cursor queryChildDocuments(String parent_id, String[] projection, String sort)
            throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLUMNS);
        File[] children = file(parent_id).listFiles();
        if (children != null) for (File child : children) add_row(c, child);
        c.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(AUTHORITY, parent_id));
        return c;
    }

    @Override
    public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public String createDocument(String parent_id, String mime, String name) throws FileNotFoundException {
        File parent = file(parent_id);
        check_name(name);
        File target = new File(parent, name);
        int dot = name.lastIndexOf('.');
        for (int i = 2; target.exists(); i++) {
            target = new File(parent, dot > 0
                    ? name.substring(0, dot) + " (" + i + ")" + name.substring(dot)
                    : name + " (" + i + ")");
        }
        try {
            boolean ok = Document.MIME_TYPE_DIR.equals(mime) ? target.mkdir() : target.createNewFile();
            if (!ok) throw new FileNotFoundException("Could not create " + name);
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        changed(parent);
        return id_of(target);
    }

    @Override
    public void deleteDocument(String id) throws FileNotFoundException {
        File f = file(id);
        if (f.equals(root())) throw new FileNotFoundException("Cannot delete the root folder");
        delete(f);
        if (f.exists()) throw new FileNotFoundException("Could not delete " + f.getName());
        changed(f.getParentFile());
    }

    @Override
    public String renameDocument(String id, String name) throws FileNotFoundException {
        File f = file(id);
        check_name(name);
        File target = new File(f.getParentFile(), name);
        if (f.equals(root()) || target.exists() || !f.renameTo(target)) {
            throw new FileNotFoundException("Could not rename to " + name);
        }
        changed(f.getParentFile());
        return id_of(target);
    }

    @Override
    public boolean isChildDocument(String parent_id, String id) {
        return !id.contains("..") && id.startsWith(parent_id + "/");
    }

    // ---- helpers ----

    private File root() {
        File dir = new File(getContext().getFilesDir(), "projects");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /** Document ids are "projects" or "projects/<relative path>". */
    private File file(String id) throws FileNotFoundException {
        if (!id.equals(ROOT_ID) && !id.startsWith(ROOT_ID + "/")) throw new FileNotFoundException(id);
        File f = id.equals(ROOT_ID) ? root() : new File(root(), id.substring(ROOT_ID.length() + 1));
        try {
            String base = root().getCanonicalPath();
            String path = f.getCanonicalPath();
            // Nothing outside the projects folder (keys, caches) may be reached.
            if (!path.equals(base) && !path.startsWith(base + File.separator)) {
                throw new FileNotFoundException(id);
            }
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        if (!f.exists()) throw new FileNotFoundException(id);
        return f;
    }

    private String id_of(File f) {
        String base = root().getPath();
        return f.getPath().equals(base) ? ROOT_ID : ROOT_ID + f.getPath().substring(base.length());
    }

    private void add_row(MatrixCursor c, File f) {
        boolean dir = f.isDirectory();
        int flags = dir ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
        if (!f.equals(root())) flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME;
        c.newRow()
                .add(Document.COLUMN_DOCUMENT_ID, id_of(f))
                .add(Document.COLUMN_DISPLAY_NAME, f.equals(root()) ? "PixelX" : f.getName())
                .add(Document.COLUMN_MIME_TYPE, dir ? Document.MIME_TYPE_DIR : mime_of(f.getName()))
                .add(Document.COLUMN_SIZE, dir ? null : f.length())
                .add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
                .add(Document.COLUMN_FLAGS, flags);
    }

    private static String mime_of(String name) {
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
        if (ext.equals("java") || ext.equals("xml") || ext.equals("properties")) return "text/plain";
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return mime != null ? mime : "application/octet-stream";
    }

    private static void check_name(String name) throws FileNotFoundException {
        if (name.isEmpty() || name.contains("/") || name.equals(".") || name.equals("..")) {
            throw new FileNotFoundException("Invalid name: " + name);
        }
    }

    private void changed(File dir) {
        Uri uri = DocumentsContract.buildChildDocumentsUri(AUTHORITY, id_of(dir));
        getContext().getContentResolver().notifyChange(uri, null);
    }

    private static void delete(File f) {
        File[] children = f.listFiles();
        // A link is removed itself; what it points to is left alone.
        if (children != null && !java.nio.file.Files.isSymbolicLink(f.toPath())) {
            for (File c : children) delete(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
