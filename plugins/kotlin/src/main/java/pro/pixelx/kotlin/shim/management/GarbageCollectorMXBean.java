package pro.pixelx.kotlin.shim.management;

public interface GarbageCollectorMXBean {
    long getCollectionCount();
    long getCollectionTime();
    String getName();
}
