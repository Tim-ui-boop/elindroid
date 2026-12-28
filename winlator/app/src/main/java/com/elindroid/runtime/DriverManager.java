package com.elindroid.runtime;

import android.content.Context;

import com.winlator.core.FileUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The Vulkan driver is not part of the APK. The user imports an AdrenoTools Turnip package
 * (a zip with libvulkan_freedreno.so and meta.json); it is stored privately and installed into
 * the runtime's rootfs before each launch. Swapping drivers means picking a different zip.
 */
public final class DriverManager {
    public static final String LIB_NAME = "libvulkan_freedreno.so";
    private static final String STORED = "driver/turnip.zip";
    private static final String ICD_REL = "usr/share/vulkan/icd.d/freedreno_icd.aarch64.json";

    private DriverManager() {}

    public static File storedZip(Context context) {
        return new File(context.getFilesDir(), STORED);
    }

    public static boolean hasDriver(Context context) {
        return storedZip(context).isFile();
    }

    public static String driverLabel(Context context) {
        File zip = storedZip(context);
        if (!zip.isFile()) return "none";
        try {
            Meta meta = readMeta(zip);
            return meta == null ? "imported" : meta.driverVersion + " (" + meta.name + ")";
        }
        catch (Exception e) {
            return "imported";
        }
    }

    /** Validates and stores a user-picked driver package. Throws with a readable reason. */
    public static void importZip(Context context, InputStream in) throws IOException {
        File tmp = new File(context.getFilesDir(), "driver/import.tmp");
        tmp.getParentFile().mkdirs();
        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp)) {
            if (!com.winlator.core.StreamUtils.copy(in, fo)) throw new IOException("could not read the selected file");
        }
        try {
            Meta meta = validate(tmp);
            File dst = storedZip(context);
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) throw new IOException("cannot store the driver");
            // A new driver must be installed into the runtime before the next launch.
            File metaDir = new File(ElinRuntime.rootDir(context), ".elindroid");
            metaDir.mkdirs();
            new File(metaDir, "driver-installed").delete();
            FileUtils.writeString(new File(metaDir, "driver-note"),
                (meta == null ? "" : meta.driverVersion + "\n"));
        }
        finally {
            tmp.delete();
        }
    }

    private static final class Meta {
        String name, driverVersion, libraryName;
    }

    private static Meta readMeta(File zip) throws IOException {
        try (ZipInputStream z = new ZipInputStream(new java.io.FileInputStream(zip))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if (e.getName().equals("meta.json")) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = z.read(buf)) > 0) bo.write(buf, 0, n);
                    try {
                        org.json.JSONObject o = new org.json.JSONObject(bo.toString("UTF-8"));
                        Meta m = new Meta();
                        m.name = o.optString("name", "");
                        m.driverVersion = o.optString("driverVersion", "");
                        m.libraryName = o.optString("libraryName", LIB_NAME);
                        return m;
                    }
                    catch (org.json.JSONException ex) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private static Meta validate(File zip) throws IOException {
        Meta meta = null;
        byte[] elfHead = null;
        boolean sawLib = false;
        try (ZipInputStream z = new ZipInputStream(new java.io.FileInputStream(zip))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName();
                if (name.contains("..") || name.startsWith("/")) throw new IOException("bad path in zip: " + name);
                if (e.getName().equals("meta.json")) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = z.read(buf)) > 0) bo.write(buf, 0, n);
                    try {
                        org.json.JSONObject o = new org.json.JSONObject(bo.toString("UTF-8"));
                        meta = new Meta();
                        meta.name = o.optString("name", "");
                        meta.driverVersion = o.optString("driverVersion", "");
                        meta.libraryName = o.optString("libraryName", LIB_NAME);
                    }
                    catch (Exception ex) {
                        throw new IOException("meta.json is not valid JSON");
                    }
                }
                else if (name.endsWith(".so")) {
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

    /** Copies the stored driver into the rootfs and writes the Vulkan ICD that points at it. */
    public static void install(Context context) throws IOException {
        File zip = storedZip(context);
        if (!zip.isFile()) throw new IOException("no Adreno driver imported");
        File root = ElinRuntime.rootDir(context);
        File libDir = new File(root, "usr/lib");
        libDir.mkdirs();
        File out = new File(libDir, LIB_NAME);
        boolean copied = false;
        String libName = LIB_NAME;
        Meta meta = readMeta(zip);
        if (meta != null && meta.libraryName != null && !meta.libraryName.isEmpty()) libName = meta.libraryName;
        try (ZipInputStream z = new ZipInputStream(new java.io.FileInputStream(zip))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if (e.getName().equals(libName)) {
                    try (java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = z.read(buf)) > 0) fo.write(buf, 0, n);
                    }
                    copied = true;
                }
            }
        }
        if (!copied) throw new IOException("driver package lacks " + libName);
        FileUtils.chmod(out, 0755);
        File icdDir = new File(root, "usr/share/vulkan/icd.d");
        icdDir.mkdirs();
        File icd = new File(icdDir, "freedreno_icd.aarch64.json");
        FileUtils.writeString(icd, "{\"ICD\":{\"api_version\":\"1.1.128\",\"library_path\":\"../../../../usr/lib/" + LIB_NAME
            + "\"},\"file_format_version\":\"1.0.0\"}\n");
        File metaDir = new File(root, ".elindroid");
        metaDir.mkdirs();
        FileUtils.writeString(new File(metaDir, "driver-installed"), (meta == null ? "" : meta.driverVersion) + "\n");
    }

    public static boolean isInstalled(Context context) {
        return new File(ElinRuntime.rootDir(context), ".elindroid/driver-installed").isFile()
            && new File(ElinRuntime.rootDir(context), "usr/lib/" + LIB_NAME).isFile();
    }
}
