package pro.pixelx.kotlin.shim.management;

public interface ThreadMXBean {
    boolean isCurrentThreadCpuTimeSupported();
    void setThreadCpuTimeEnabled(boolean on);
    long getCurrentThreadCpuTime();
    long getCurrentThreadUserTime();
    long[] getAllThreadIds();
    ThreadInfo[] getThreadInfo(long[] ids, int depth);
    ThreadInfo[] dumpAllThreads(boolean monitors, boolean synchronizers);
}
