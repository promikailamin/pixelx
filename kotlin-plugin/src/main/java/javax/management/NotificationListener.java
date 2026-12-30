package javax.management;

/** Android has no javax.management; the compiler only registers memory listeners with it. */
public interface NotificationListener {
    void handleNotification(Notification notification, Object handback);
}
