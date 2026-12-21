package pro.pixelx.pipeline;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** Desktop self-check for the zip assembler/aligner (needs only a JDK). */
public class ApkAssemblerCheck {
    public static void main(String[] args) throws Exception {
        File tmp = File.createTempFile("chk", "");
        tmp.delete();
        tmp.mkdirs();
        File res = new File(tmp, "res.apk");
        Random rnd = new Random(1);
        // Fabricated "aapt2 output": odd-length names so natural alignment is wrong on purpose.
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(res))) {
            put(z, "AndroidManifest.xml", ZipEntry.DEFLATED, bytes(rnd, 301));
            put(z, "resources.arsc", ZipEntry.STORED, bytes(rnd, 1001));
            put(z, "res/a.png", ZipEntry.STORED, bytes(rnd, 77));
            put(z, "res/layout/main.xml", ZipEntry.DEFLATED, bytes(rnd, 500));
            put(z, "lib/arm64-v8a/libx.so", ZipEntry.STORED, bytes(rnd, 5000));
        }
        File dex1 = new File(tmp, "classes.dex"), dex2 = new File(tmp, "classes2.dex");
        try (FileOutputStream o = new FileOutputStream(dex1)) { o.write(bytes(rnd, 4096)); }
        try (FileOutputStream o = new FileOutputStream(dex2)) { o.write(bytes(rnd, 100)); }
        File out = new File(tmp, "out.apk");
        ApkAssembler.assemble(res, Arrays.asList(dex1, dex2), new LinkedHashMap<>(), out);

        // 1. readable + content identical
        try (ZipFile in = new ZipFile(out); ZipFile orig = new ZipFile(res)) {
            for (String n : new String[]{"AndroidManifest.xml", "resources.arsc", "res/a.png", "res/layout/main.xml", "lib/arm64-v8a/libx.so"}) {
                check(Arrays.equals(read(in, n), read(orig, n)), "content " + n);
                check(in.getEntry(n).getMethod() == orig.getEntry(n).getMethod(), "method kept " + n);
            }
            check(in.getEntry("classes.dex") != null && in.getEntry("classes2.dex") != null, "dex entries");
            check(Arrays.equals(read(in, "classes.dex"), java.nio.file.Files.readAllBytes(dex1.toPath())), "dex content");
        }
        // 2. parse central directory by hand, check data offset of every STORED entry
        byte[] f = java.nio.file.Files.readAllBytes(out.toPath());
        ByteBuffer b = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN);
        int eocd = f.length - 22;
        check(b.getInt(eocd) == 0x06054b50, "EOCD");
        int count = b.getShort(eocd + 10), cd = b.getInt(eocd + 16);
        int p = cd, stored_checked = 0;
        for (int i = 0; i < count; i++) {
            check(b.getInt(p) == 0x02014b50, "CDH");
            int method = b.getShort(p + 10) & 0xffff;
            int nlen = b.getShort(p + 28) & 0xffff, elen = b.getShort(p + 30) & 0xffff, clen = b.getShort(p + 32) & 0xffff;
            int lho = b.getInt(p + 42);
            String name = new String(f, p + 46, nlen, StandardCharsets.UTF_8);
            int lnlen = b.getShort(lho + 26) & 0xffff, lelen = b.getShort(lho + 28) & 0xffff;
            long data_off = lho + 30 + lnlen + lelen;
            if (method == 0) {
                int align = name.endsWith(".so") ? 4096 : 4;
                check(data_off % align == 0, "aligned " + name + " @" + data_off + " mod " + align);
                System.out.println("  STORED  " + name + "  data@" + data_off + "  (align " + align + ") OK");
                stored_checked++;
            }
            p += 46 + nlen + elen + clen;
        }
        check(stored_checked == 3, "3 stored entries checked, got " + stored_checked);
        System.out.println("ApkAssemblerCheck: ALL OK");
    }

    static byte[] bytes(Random r, int n) { byte[] b = new byte[n]; r.nextBytes(b); return b; }
    static byte[] read(ZipFile z, String n) throws IOException { try (InputStream i = z.getInputStream(z.getEntry(n))) { return Files2.read_all(i); } }
    static void put(ZipOutputStream z, String name, int method, byte[] d) throws IOException {
        ZipEntry e = new ZipEntry(name); e.setMethod(method);
        if (method == ZipEntry.STORED) { CRC32 c = new CRC32(); c.update(d); e.setSize(d.length); e.setCompressedSize(d.length); e.setCrc(c.getValue()); }
        z.putNextEntry(e); z.write(d); z.closeEntry();
    }
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError("FAILED: " + what); }
    // local helper so the test does not need Files2 (package-private is fine here, same package)
    static class Files { static byte[] read_all(File f) throws IOException { try (InputStream i = new FileInputStream(f)) { return Files2.read_all(i); } }
                         static byte[] read_all(InputStream i) throws IOException { return Files2.read_all(i); } }
}
