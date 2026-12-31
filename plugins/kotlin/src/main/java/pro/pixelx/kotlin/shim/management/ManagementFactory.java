package pro.pixelx.kotlin.shim.management;

import android.os.Debug;

import java.util.Collections;
import java.util.List;

import javax.management.NotificationEmitter;
import javax.management.NotificationFilter;
import javax.management.NotificationListener;

/** What the compiler asks the desktop JVM about itself, answered as far as Android can. */
public final class ManagementFactory {
    private ManagementFactory() {}

    private static final class Memory implements MemoryMXBean, NotificationEmitter {
        public MemoryUsage getHeapMemoryUsage() { return new MemoryUsage(); }
        public void addNotificationListener(NotificationListener l, NotificationFilter f, Object handback) {}
        public void removeNotificationListener(NotificationListener l) {}
    }

    public static CompilationMXBean getCompilationMXBean() {
        return () -> 0;
    }

    public static List<GarbageCollectorMXBean> getGarbageCollectorMXBeans() {
        return Collections.emptyList();
    }

    public static MemoryMXBean getMemoryMXBean() {
        return new Memory();
    }

    public static List<MemoryPoolMXBean> getMemoryPoolMXBeans() {
        return Collections.emptyList();
    }

    public static RuntimeMXBean getRuntimeMXBean() {
        return Collections::emptyList;
    }

    public static ThreadMXBean getThreadMXBean() {
        return new ThreadMXBean() {
            public boolean isCurrentThreadCpuTimeSupported() { return true; }
            public void setThreadCpuTimeEnabled(boolean on) {}
            public long getCurrentThreadCpuTime() { return Debug.threadCpuTimeNanos(); }
            public long getCurrentThreadUserTime() { return Debug.threadCpuTimeNanos(); }
            public long[] getAllThreadIds() { return new long[0]; }
            public ThreadInfo[] getThreadInfo(long[] ids, int depth) { return new ThreadInfo[0]; }
            public ThreadInfo[] dumpAllThreads(boolean m, boolean s) { return new ThreadInfo[0]; }
        };
    }
}
