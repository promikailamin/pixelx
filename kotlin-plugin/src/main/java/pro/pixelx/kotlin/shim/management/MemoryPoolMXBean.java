package pro.pixelx.kotlin.shim.management;

public interface MemoryPoolMXBean {
    MemoryType getType();
    MemoryUsage getUsage();
    boolean isUsageThresholdSupported();
    boolean isCollectionUsageThresholdSupported();
    void setUsageThreshold(long threshold);
    void setCollectionUsageThreshold(long threshold);
}
