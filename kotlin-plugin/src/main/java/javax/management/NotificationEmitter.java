package javax.management;

public interface NotificationEmitter {
    void addNotificationListener(NotificationListener listener, NotificationFilter filter, Object handback);
    void removeNotificationListener(NotificationListener listener) throws Exception;
}
