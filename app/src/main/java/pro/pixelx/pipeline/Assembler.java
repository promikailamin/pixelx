package pro.pixelx.pipeline;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * STEP 4 - build and zipalign the (still unsigned) APK.
 *
 * An APK is a zip. We take everything AAPT2 put into res.apk (binary AndroidManifest.xml,
 * resources.arsc, res/...) and add the dex files next to it.
 *
 * While copying we also do what the "zipalign" tool does: every STORED (uncompressed) entry gets
 * its data start offset padded to a 4-byte boundary (16384 for .so files). Android requires this
 * for resources.arsc when targetSdk >= 30 so it can be mmap'ed straight out of the APK. The padding
 * goes into the local header's "extra" field, using the same 0xD935 id that zipalign uses.
 */
final class ApkAssembler {
    private static final int LOCAL_HEADER_FIXED_SIZE = 30;
    private static final short ALIGNMENT_EXTRA_ID = (short) 0xD935;

    private ApkAssembler() {
    }

    static void assemble(File res_apk, List<File> dex_files, Map<String, File> extras, File out_apk) throws IOException {
        try (ZipFile in = new ZipFile(res_apk);
             Counting_output_stream counter = new Counting_output_stream(new BufferedOutputStream(new FileOutputStream(out_apk)));
             ZipOutputStream zip = new ZipOutputStream(counter)) {

            Enumeration<? extends ZipEntry> entries = in.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.isDirectory()) continue;
                byte[] data;
                try (InputStream is = in.getInputStream(e)) {
                    data = Files2.read_all(is);
                }
                if (e.getMethod() == ZipEntry.STORED) put_stored(zip, counter, e.getName(), data);
                else put_deflated(zip, e.getName(), data);
            }

            for (int i = 0; i < dex_files.size(); i++) {
                String name = i == 0 ? "classes.dex" : "classes" + (i + 1) + ".dex";
                try (InputStream is = new java.io.FileInputStream(dex_files.get(i))) {
                    put_deflated(zip, name, Files2.read_all(is));
                }
            }

            // Stored, not compressed: no time spent deflating, and never a whole file in memory.
            for (Map.Entry<String, File> extra : extras.entrySet()) {
                put_file(zip, counter, extra.getKey(), extra.getValue());
            }
        }
    }

    private static void put_deflated(ZipOutputStream zip, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setMethod(ZipEntry.DEFLATED);
        zip.putNextEntry(e);
        zip.write(data);
        zip.closeEntry();
    }

    private static void put_stored(ZipOutputStream zip, Counting_output_stream counter, String name, byte[] data)
            throws IOException {
        CRC32 crc = new CRC32();
        crc.update(data);
        begin_stored(zip, counter, name, data.length, crc.getValue());
        zip.write(data);
        zip.closeEntry();
    }

    private static void put_file(ZipOutputStream zip, Counting_output_stream counter, String name, File file)
            throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        CRC32 crc = new CRC32();         // a stored entry needs its CRC before its data
        try (InputStream in = new java.io.FileInputStream(file)) {
            while ((n = in.read(buf)) > 0) crc.update(buf, 0, n);
        }
        begin_stored(zip, counter, name, file.length(), crc.getValue());
        try (InputStream in = new java.io.FileInputStream(file)) {
            while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
        }
        zip.closeEntry();
    }

    private static void begin_stored(ZipOutputStream zip, Counting_output_stream counter, String name,
                                     long size, long crc) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setMethod(ZipEntry.STORED);
        e.setSize(size);
        e.setCompressedSize(size);
        e.setCrc(crc);

        int alignment = name.endsWith(".so") ? 16384 : 4;   // 16 KB pages on newer devices
        // putNextEntry writes the local header right away, so the data starts at:
        //   (bytes written so far) + 30 + name length + extra length
        long data_start_without_extra = counter.count + LOCAL_HEADER_FIXED_SIZE
                + name.getBytes(StandardCharsets.UTF_8).length;
        int pad = (int) ((alignment - (data_start_without_extra % alignment)) % alignment);
        if (pad > 0) {
            // An extra block needs at least 4 bytes (id + length); grow by one alignment unit if needed.
            if (pad < 4) pad += alignment;
            ByteBuffer extra = ByteBuffer.allocate(pad).order(ByteOrder.LITTLE_ENDIAN);
            extra.putShort(ALIGNMENT_EXTRA_ID);
            extra.putShort((short) (pad - 4));
            e.setExtra(extra.array());
        }
        zip.putNextEntry(e);
    }

    /** Counts bytes that are handed to the underlying stream, i.e. the current offset in the file. */
    private static final class Counting_output_stream extends FilterOutputStream {
        long count;

        Counting_output_stream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }
    }
}
