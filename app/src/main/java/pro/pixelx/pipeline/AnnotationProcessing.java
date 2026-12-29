package pro.pixelx.pipeline;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.eclipse.jdt.internal.compiler.apt.dispatch.BatchAnnotationProcessorManager;
import org.eclipse.jdt.internal.compiler.batch.Main;

/**
 * Java annotation processors inside ECJ. ECJ would load them with a URLClassLoader, which cannot run
 * on Android, so the processor jars are loaded here (dexed first, on a phone) and handed to ECJ as
 * ready objects.
 */
final class AnnotationProcessing {
    final ClassLoader loader;
    /** Processor class names to run; empty means every one the jars declare. */
    final List<String> names;
    /** -Akey=value options and -s generated-sources. */
    final List<String> args;

    AnnotationProcessing(ClassLoader loader, List<String> names, List<String> args) {
        this.loader = loader;
        this.names = names;
        this.args = args;
    }

    static boolean on_android() {
        return "Dalvik".equals(System.getProperty("java.vm.name"));
    }

    /**
     * Makes one jar Android can load: the classes of all jars as dex, plus their other files.
     * Service lists of the same name are joined.
     */
    static void dex_jar(List<File> jars, File android_jar, int api, File work, File out) throws Exception {
        File dex = new File(work, "dex");
        Files2.mkdirs(dex);
        List<File> dex_files = Dexer.run(jars, new ArrayList<>(), android_jar, dex, api);
        Map<String, ByteArrayOutputStream> entries = new LinkedHashMap<>();
        for (File jar : jars) {
            try (ZipFile zip = new ZipFile(jar)) {
                Enumeration<? extends ZipEntry> all = zip.entries();
                while (all.hasMoreElements()) {
                    ZipEntry e = all.nextElement();
                    String name = e.getName();
                    if (e.isDirectory() || name.endsWith(".class") || name.endsWith(".dex")) continue;
                    boolean service = name.startsWith("META-INF/services/");
                    if (!service && entries.containsKey(name)) continue;
                    ByteArrayOutputStream bytes = entries.computeIfAbsent(name, n -> new ByteArrayOutputStream());
                    try (InputStream in = zip.getInputStream(e)) {
                        copy(in, bytes);
                    }
                    if (service) bytes.write('\n');
                }
            }
        }
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(out))) {
            for (File f : dex_files) {
                zip.putNextEntry(new ZipEntry(f.getName()));
                try (InputStream in = new FileInputStream(f)) {
                    copy(in, zip);
                }
                zip.closeEntry();
            }
            for (Map.Entry<String, ByteArrayOutputStream> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                e.getValue().writeTo(zip);
                zip.closeEntry();
            }
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
    }

    static ClassLoader android_loader(File dex_jar, File code_cache) {
        dex_jar.setReadOnly();          // Android 14 refuses to load code from a writable file
        return new dalvik.system.DexClassLoader(dex_jar.getPath(), code_cache.getPath(), null,
                AnnotationProcessing.class.getClassLoader());
    }

    static ClassLoader desktop_loader(List<File> jars) throws IOException {
        List<URL> urls = new ArrayList<>();
        for (File jar : jars) urls.add(jar.toURI().toURL());
        return new URLClassLoader(urls.toArray(new URL[0]), AnnotationProcessing.class.getClassLoader());
    }

    private List<Object> create() throws BuildException {
        List<Object> out = new ArrayList<>();
        try {
            if (names.isEmpty()) {
                // By name: javac, building PixelX against android.jar, does not see this class.
                Class<?> processor = Class.forName("javax.annotation.processing.Processor", false,
                        AnnotationProcessing.class.getClassLoader());
                for (Object p : ServiceLoader.load(processor, loader)) out.add(p);
            } else {
                for (String name : names) {
                    out.add(loader.loadClass(name).getDeclaredConstructor().newInstance());
                }
            }
        } catch (Throwable e) {         // a processor built for desktop Java can fail in any way
            throw new BuildException("Could not load an annotation processor: " + e);
        }
        if (out.isEmpty()) {
            throw new BuildException("The annotationProcessors jars declare no processor; "
                    + "name its class in \"processorClasses\".");
        }
        return out;
    }

    /** ECJ that runs these processors. */
    Main compiler(PrintWriter out, PrintWriter err) throws BuildException {
        final Object[] processors = create().toArray();
        return new Main(out, err, false, null, null) {
            private String[] command_line;

            @Override
            public boolean compile(String[] argv) {
                command_line = argv;
                return super.compile(argv);
            }

            @Override
            protected void initializeAnnotationProcessorManager() {
                BatchAnnotationProcessorManager manager = new BatchAnnotationProcessorManager();
                manager.configure(this, command_line);
                manager.setProcessors(processors);
                manager.setOut(out);
                manager.setErr(err);
                batchCompiler.annotationProcessorManager = manager;
            }
        };
    }
}
