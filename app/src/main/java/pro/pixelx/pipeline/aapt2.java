package pro.pixelx.pipeline;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * STEP 1 - resources.
 *
 * AAPT2 is the only native binary in the whole pipeline. It runs in two phases:
 *   compile: res/**.xml, png ... -> binary ".flat" files (packed in one zip)
 *   link:    .flat files + AndroidManifest.xml + android.jar -> res.apk
 *            (binary manifest, resources.arsc, compiled res/) and gen/<pkg>/R.java
 */
final class Aapt2 {
    private Aapt2() {
    }

    static void compile(File aapt2, File res_dir, File out_zip, Logger log, CancelToken cancel) throws BuildException {
        List<String> cmd = new ArrayList<>();
        cmd.add(aapt2.getAbsolutePath());
        cmd.add("compile");
        cmd.add("--dir");
        cmd.add(res_dir.getAbsolutePath());
        cmd.add("-o");
        cmd.add(out_zip.getAbsolutePath());
        run(cmd, log, cancel);
    }

    static void link(File aapt2, File android_jar, File manifest, List<File> compiled_res_zips,
                     List<String> extra_packages, File gen_dir, File out_res_apk, int min_sdk, int target_sdk,
                     List<String> extra_args, Logger log, CancelToken cancel) throws BuildException {
        List<String> cmd = new ArrayList<>();
        cmd.add(aapt2.getAbsolutePath());
        cmd.add("link");
        cmd.add("-I");
        cmd.add(android_jar.getAbsolutePath());
        cmd.add("--manifest");
        cmd.add(manifest.getAbsolutePath());
        cmd.add("--java");
        cmd.add(gen_dir.getAbsolutePath());
        cmd.add("--min-sdk-version");
        cmd.add(String.valueOf(min_sdk));
        cmd.add("--target-sdk-version");
        cmd.add(String.valueOf(target_sdk));
        cmd.add("--auto-add-overlay");
        cmd.addAll(extra_args);
        cmd.add("-o");
        cmd.add(out_res_apk.getAbsolutePath());
        for (String pkg : extra_packages) {
            cmd.add("--extra-packages");
            cmd.add(pkg);
        }
        // -R = overlay: a later entry overrides an earlier one instead of failing as a duplicate.
        for (File zip : compiled_res_zips) {
            cmd.add("-R");
            cmd.add(zip.getAbsolutePath());
        }
        run(cmd, log, cancel);
    }

    private static void run(List<String> cmd, Logger log, CancelToken cancel) throws BuildException {
        log.log("$ " + String.join(" ", cmd));
        StringBuilder output = new StringBuilder();
        int exit;
        cancel.check();
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            cancel.watch(p);
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) output.append(line).append('\n');
            }
            exit = p.waitFor();
            cancel.watch(null);
        } catch (IOException e) {
            cancel.check();      // a killed process can also end in a read error
            throw new BuildException("Could not start aapt2 (" + cmd.get(0) + "): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BuildException("Build interrupted", e);
        }
        cancel.check();
        if (output.length() > 0) log.log(output.toString().trim());
        if (exit != 0) throw new BuildException("aapt2 " + cmd.get(1) + " failed with exit code " + exit);
    }
}
