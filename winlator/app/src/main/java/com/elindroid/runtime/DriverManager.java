package com.elindroid.runtime;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manages optional user-imported AdrenoTools Turnip Vulkan driver packages.
 *
 * No Vulkan driver is bundled in the APK. When the user imports a zip containing meta.json and
 * an ARM64 Android Vulkan driver .so (e.g. libvulkan_freedreno.so), it is validated, stored under
 * files/driver/turnip.zip, and extracted to files/driver/current/ for NativeLaunch / vkshim.
 */
public final class DriverManager {
    public static final String DEFAULT_LIB_NAME = "libvulkan_freedreno.so";
    private static final String BASE_DIR = "driver";
    private static final String STORED = "driver/turnip.zip";
    private static final String EXTRACT_REL = "current";
    private static final String META_FILE = "driver-installed";
    private static final String DRIVER_LIB_FILE = "driver-lib";
    private static final String DRIVER_NOTE_FILE = "driver-note";

    private DriverManager() {}

    private static File baseDir(Context context) {
        return new File(context.getFilesDir(), BASE_DIR);
    }

    public static File storedZip(Context context) {
        return new File(context.getFilesDir(), STORED);
    }

    public static File driverDir(Context context) {
        return new File(baseDir(context), EXTRACT_REL);
    }

    public static String driverLibraryName(Context context) {
        File f = new File(baseDir(context), DRIVER_LIB_FILE);
        if (f.isFile()) {
            String s = readString(f);
            if (s != null && !s.trim().isEmpty()) return s.trim();
        }
        File zip = storedZip(context);
        if (zip.isFile()) {
            try {
                Meta meta = readMeta(zip);
                if (meta != null && meta.libraryName != null && !meta.libraryName.isEmpty()) {
                    return meta.libraryName;
                }
            } catch (IOException ignored) {}
        }
        return DEFAULT_LIB_NAME;
    }

    public static boolean hasDriver(Context context) {
        return storedZip(context).isFile() || new File(driverDir(context), "meta.json").isFile();
    }

    public static String driverLabel(Context context) {
        File zip = storedZip(context);
        if (!zip.isFile()) {
            File metaFile = new File(driverDir(context), "meta.json");
            if (metaFile.isFile()) {
                Meta meta = parseMeta(readString(metaFile));
                return meta == null ? "bundled" : meta.driverVersion + " (" + meta.name + ")";
            }
            return "none";
        }
        try {
            Meta meta = readMeta(zip);
            return meta == null ? "imported" : meta.driverVersion + " (" + meta.name + ")";
        } catch (Exception e) {
            return "imported";
        }
    }

    /** Validates and stores a user-picked driver package. Throws with a readable reason. */
    public static void importZip(Context context, InputStream in) throws IOException {
        File dir = baseDir(context);
        dir.mkdirs();
        File tmp = new File(dir, "import.tmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            copyStream(in, fo);
        }
        try {
            Meta meta = validate(tmp);
            File dst = storedZip(context);
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) throw new IOException("cannot store the driver");
            new File(dir, META_FILE).delete();
            new File(dir, DRIVER_LIB_FILE).delete();
            writeString(new File(dir, DRIVER_NOTE_FILE), (meta == null ? "" : meta.driverVersion + "\n"));
        } finally {
            tmp.delete();
        }
    }

    private static final class Meta {
        String name, driverVersion, libraryName;
    }

    private static Meta parseMeta(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(json);
            Meta m = new Meta();
            m.name = o.optString("name", "");
            m.driverVersion = o.optString("driverVersion", "");
            m.libraryName = o.optString("libraryName", DEFAULT_LIB_NAME);
            return m;
        } catch (JSONException ex) {
            return null;
        }
    }

    private static Meta readMeta(File zip) throws IOException {
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if (e.getName().equals("meta.json")) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = z.read(buf)) > 0) bo.write(buf, 0, n);
                    return parseMeta(bo.toString("UTF-8"));
                }
            }
        }
        return null;
    }

    private static Meta validate(File zip) throws IOException {
        Meta meta = null;
        byte[] elfHead = null;
        boolean sawLib = false;
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName();
                if (name.startsWith("._")) continue;
                if (name.contains("..") || name.startsWith("/")) {
                    throw new IOException("bad path in zip: " + name);
                }
                if (name.equals("meta.json")) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = z.read(buf)) > 0) bo.write(buf, 0, n);
                    meta = parseMeta(bo.toString("UTF-8"));
                    if (meta == null) throw new IOException("meta.json is not valid JSON");
                } else if (name.endsWith(".so")) {
                    byte[] head = new byte[20];
                    int n = z.read(head);
                    if (n == 20) elfHead = head;
                    sawLib = true;
                }
            }
        }
        if (meta == null) throw new IOException("not a Turnip driver package (no meta.json)");
        if (!sawLib) throw new IOException("the package has no driver library");
        if (elfHead == null) throw new IOException("the driver library is empty");
        if (elfHead[0] != 0x7f || elfHead[1] != 'E' || elfHead[2] != 'L' || elfHead[3] != 'F'
            || elfHead[4] != 2 || ((elfHead[18] & 0xff) | ((elfHead[19] & 0xff) << 8)) != 183) {
            throw new IOException("the driver is not an ARM64 Android library");
        }
        return meta;
    }

    /** Extracts the imported AdrenoTools driver package into files/driver/current/. */
    public static void install(Context context) throws IOException {
        File zip = storedZip(context);
        if (!zip.isFile()) {
            if (isInstalled(context)) return;
            throw new IOException("no Adreno driver imported");
        }
        File dir = baseDir(context);
        File targetDir = driverDir(context);
        deleteRecursive(targetDir);
        if (!targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new IOException("cannot create driver directory");
        }

        Meta meta = readMeta(zip);
        String libName = (meta != null && meta.libraryName != null && !meta.libraryName.isEmpty())
            ? meta.libraryName : DEFAULT_LIB_NAME;
        boolean sawLib = false;
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName();
                if (name.contains("..") || name.startsWith("/")) {
                    throw new IOException("bad path in driver zip: " + name);
                }
                if (name.startsWith("._")) continue;
                File out = new File(targetDir, name);
                if (e.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    int n;
                    while ((n = z.read(buf)) > 0) fo.write(buf, 0, n);
                }
                if (name.endsWith(".so")) chmod(out, 0755);
                if (name.equals(libName)) sawLib = true;
            }
        }
        if (!sawLib) throw new IOException("driver package lacks " + libName);
        if (!new File(targetDir, "meta.json").isFile()) {
            throw new IOException("driver package lacks meta.json");
        }

        dir.mkdirs();
        writeString(new File(dir, DRIVER_LIB_FILE), libName + "\n");
        writeString(new File(dir, META_FILE), (meta == null ? "" : meta.driverVersion) + "\n");
    }

    public static boolean isInstalled(Context context) {
        File dir = baseDir(context);
        String libName = driverLibraryName(context);
        return new File(dir, META_FILE).isFile()
            && new File(driverDir(context), "meta.json").isFile()
            && new File(driverDir(context), libName).isFile();
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        out.flush();
    }

    private static String readString(File file) {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            copyStream(in, bo);
            return bo.toString("UTF-8");
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeString(File file, String data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void deleteRecursive(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] kids = target.listFiles();
            if (kids != null) {
                for (File k : kids) deleteRecursive(k);
            }
        }
        target.delete();
    }

    private static void chmod(File file, int mode) {
        try {
            Os.chmod(file.getAbsolutePath(), mode);
        } catch (ErrnoException ignored) {}
    }
}
