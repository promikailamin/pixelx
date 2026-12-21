package pro.pixelx.pipeline;

import java.util.concurrent.CancellationException;

/** Cooperative cancel: steps call check(); a running external process is killed. */
public final class CancelToken {
    private volatile boolean cancelled;
    private Process process;

    public synchronized void cancel() {
        cancelled = true;
        if (process != null) process.destroy();
    }

    public boolean is_cancelled() {
        return cancelled;
    }

    public void check() {
        if (cancelled) throw new CancellationException("Build cancelled");
    }

    /** The process to kill on cancel; null when it has ended. */
    synchronized void watch(Process p) {
        process = p;
        if (cancelled && p != null) p.destroy();
    }
}
