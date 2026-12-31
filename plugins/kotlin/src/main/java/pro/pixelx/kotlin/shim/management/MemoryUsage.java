package pro.pixelx.kotlin.shim.management;

/** The Java heap of this process. */
public class MemoryUsage {
    public long getInit() { return 0; }
    public long getUsed() { return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory(); }
    public long getCommitted() { return Runtime.getRuntime().totalMemory(); }
    public long getMax() { return Runtime.getRuntime().maxMemory(); }
}
