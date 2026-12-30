package javax.management;

public interface NotificationFilter {
    boolean isNotificationEnabled(Notification notification);
}
