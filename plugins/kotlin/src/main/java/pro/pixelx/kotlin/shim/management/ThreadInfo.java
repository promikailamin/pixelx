package pro.pixelx.kotlin.shim.management;

/** Never created: thread dumps are not available. */
public class ThreadInfo {
    public String getThreadName() { return ""; }
    public Thread.State getThreadState() { return Thread.State.RUNNABLE; }
    public String getLockName() { return null; }
    public String getLockOwnerName() { return null; }
    public long getLockOwnerId() { return -1; }
    public boolean isInNative() { return false; }
    public boolean isSuspended() { return false; }
    public StackTraceElement[] getStackTrace() { return new StackTraceElement[0]; }
}
