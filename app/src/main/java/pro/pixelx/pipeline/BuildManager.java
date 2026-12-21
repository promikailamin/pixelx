package pro.pixelx.pipeline;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The only way to start a build. One instance per process, so two builds can never
 * write into the same work folder, even if the screen is recreated.
 */
public final class BuildManager {
    /** Called on the build thread (or on the caller of set_listener); post to the UI yourself. */
    public interface Listener {
        void on_update(String message);
        void on_build_complete(File apk);
        void on_build_cancel();
        void on_build_failed(String reason, Throwable error);
    }

    public interface Task {
        /** @return the built APK */
        File run(Logger log, CancelToken cancel) throws Exception;
    }

    private interface Result {
        void send(Listener l);
    }

    private static final BuildManager INSTANCE = new BuildManager();
    private static final int HISTORY_LINES = 2000;

    public static BuildManager get() {
        return INSTANCE;
    }

    private final List<String> history = new ArrayList<>();
    private Listener listener;
    private CancelToken running;    // null when idle
    private String owner;           // who started the running or latest build
    private Result last_result;

    private BuildManager() {
    }

    /** @return false, and does nothing, if a build is already running */
    public synchronized boolean start(String id, Task task, Listener l) {
        if (running != null) return false;
        CancelToken token = new CancelToken();
        running = token;
        owner = id;
        listener = l;
        history.clear();
        last_result = null;
        new Thread(() -> work(task, token), "pixelx-build").start();
        return true;
    }

    /** @return false if that build is not running. on_build_cancel follows once the step stops. */
    public synchronized boolean cancel(String id) {
        if (!is_running(id) || running.is_cancelled()) return false;
        update("Cancelling ...");
        running.cancel();
        return true;
    }

    public synchronized boolean is_running() {
        return running != null;
    }

    public synchronized boolean is_running(String id) {
        return running != null && id.equals(owner);
    }

    public synchronized String owner() {
        return owner;
    }

    /** If the running or latest build is this id's, replays it to the listener. */
    public synchronized void listen(String id, Listener l) {
        if (!id.equals(owner)) return;      // never takes over someone else's build
        listener = l;
        for (String line : history) l.on_update(line);
        if (last_result != null) last_result.send(l);
    }

    public synchronized void unlisten(Listener l) {
        if (listener == l) listener = null;
    }

    private synchronized void update(String message) {
        if (history.size() == HISTORY_LINES) history.remove(0);
        history.add(message);
        if (listener != null) listener.on_update(message);
    }

    private void work(Task task, CancelToken token) {
        File apk = null;
        Throwable error = null;
        try {
            apk = task.run(this::update, token);
        } catch (Throwable t) {          // includes OutOfMemoryError: the manager must not stay busy
            error = t;
        }
        finish(token, apk, error);
    }

    /** Exactly one of complete / cancel / failed per started build. */
    private synchronized void finish(CancelToken token, File apk, Throwable error) {
        running = null;
        Throwable failure = error;
        File result = apk;
        if (token.is_cancelled()) {
            last_result = Listener::on_build_cancel;
        } else if (failure != null) {
            last_result = l -> l.on_build_failed(String.valueOf(failure.getMessage()), failure);
        } else {
            last_result = l -> l.on_build_complete(result);
        }
        if (listener != null) last_result.send(listener);
    }
}
