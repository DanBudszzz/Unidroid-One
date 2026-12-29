package dev.unidroid.controls;

import android.util.AtomicFile;
import org.json.JSONException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Shared per-game file, read by both launcher and external runner. */
public final class ControlStore {
    public static final String EXTRA_VISIBLE = "dev.unidroid.controls.visible";
    public static final String EXTRA_GAME = "dev.unidroid.controls.game";
    private final File file;
    public ControlStore(File file) { this.file = file; }
    public ControlLayout load(boolean fallbackVisible) throws IOException {
        if (!file.isFile() && !new File(file.getPath() + ".bak").isFile()) return ControlLayout.defaults(fallbackVisible);
        AtomicFile atomic = new AtomicFile(file);
        try (FileInputStream in = atomic.openRead(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int n;
            while ((n = in.read(buffer)) != -1) {
                if (out.size() + n > ControlLayout.MAX_BYTES) throw new IOException("Controls file is too large");
                out.write(buffer, 0, n);
            }
            try { return ControlLayout.decode(new String(out.toByteArray(), StandardCharsets.UTF_8)); }
            catch (JSONException e) { throw new IOException("Cannot read controls: " + e.getMessage(), e); }
        }
    }
    public void save(ControlLayout layout) throws IOException {
        byte[] data;
        try {
            // Validate in-memory edits as strictly as imported data.
            String json = layout.encode(); ControlLayout.decode(json);
            data = json.getBytes(StandardCharsets.UTF_8);
            if (data.length > ControlLayout.MAX_BYTES) throw new IOException("Controls file is too large");
        } catch (JSONException e) { throw new IOException(e.getMessage(), e); }
        File parent = file.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) throw new IOException("Cannot create controls folder");
        AtomicFile atomic = new AtomicFile(file); FileOutputStream out = null;
        try { out = atomic.startWrite(); out.write(data); atomic.finishWrite(out); }
        catch (IOException e) { if (out != null) atomic.failWrite(out); throw e; }
    }
    public void setVisible(boolean visible) throws IOException {
        ControlLayout layout = load(visible); layout.visible = visible; save(layout);
    }
    void preserveUnreadable() throws IOException {
        for (File source : new File[]{file, new File(file.getPath() + ".bak")}) {
            if (source.exists() && !source.renameTo(new File(source.getPath() + ".unreadable-" + System.currentTimeMillis())))
                throw new IOException("Cannot preserve unreadable controls file");
        }
    }
}
