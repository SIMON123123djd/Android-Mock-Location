package com.github.warren_bank.mock_location.service;

import com.github.warren_bank.mock_location.R;
import com.github.warren_bank.mock_location.data_model.LocPoint;
import com.github.warren_bank.mock_location.data_model.SharedPrefs;
import com.github.warren_bank.mock_location.service.looper.LocationThreadManager;
import com.github.warren_bank.mock_location.ui.MainActivity;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import android.widget.RemoteViews;
import android.widget.Toast;

public class LocationService extends Service {
    private static final int NOTIFICATION_ID = 1;
    private static final String ACTION_START = "START";
    private static final String ACTION_STOP = "STOP";
    private static final String ACTION_TIMER = "CHECK_STOP_TIMER";
    private static final String ACTION_PREFS = "SHARED_PREFS_CHANGE";
    private static final String EXTRA_STOP_DELAY = "STOP_DELAY_MS";
    private static final String EXTRA_ORIGIN_LAT = "ORIGIN_LAT";
    private static final String EXTRA_ORIGIN_LON = "ORIGIN_LON";
    private static final String EXTRA_DESTINATION_LAT = "DESTINATION_LAT";
    private static final String EXTRA_DESTINATION_LON = "DESTINATION_LON";
    private static final String EXTRA_TRIP_DURATION = "TRIP_DURATION";

    private static boolean running;
    private static LocationThreadManager manager;
    private boolean foreground;
    private int lastFixedCount;
    private long scheduledDeadline;

    @Override
    public void onCreate() {
        super.onCreate();
        manager = new LocationThreadManager(this);
        lastFixedCount = SharedPrefs.getFixedCount(this);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        handleCommand(intent);
        return running ? START_STICKY : START_NOT_STICKY;
    }

    @Override
    public void onStart(Intent intent, int startId) {
        // Android 1.6 dispatches through this callback.
        handleCommand(intent);
    }

    private void handleCommand(Intent intent) {
        String action = intent == null ? null : intent.getAction();
        try {
            if (ACTION_STOP.equals(action)) {
                endSession();
            } else if (ACTION_TIMER.equals(action)) {
                if (!running) {
                    stopSelf();
                } else if (manager.getDeadline() > 0 && SystemClock.elapsedRealtime() >= manager.getDeadline()) {
                    endSession();
                }
            } else if (ACTION_PREFS.equals(action) && running) {
                int count = SharedPrefs.getFixedCount(this);
                if (count != lastFixedCount) manager.setStopDelay(defaultStopDelay(this));
                lastFixedCount = count;
                manager.refreshPreferences();
                onSessionChanged();
            } else if (!running || ACTION_START.equals(action)) {
                if (!foreground) showStartingNotification();
                if (ACTION_START.equals(action)) {
                    LocPoint origin = new LocPoint(intent.getDoubleExtra(EXTRA_ORIGIN_LAT, Double.NaN),
                        intent.getDoubleExtra(EXTRA_ORIGIN_LON, Double.NaN));
                    LocPoint destination = new LocPoint(intent.getDoubleExtra(EXTRA_DESTINATION_LAT, Double.NaN),
                        intent.getDoubleExtra(EXTRA_DESTINATION_LON, Double.NaN));
                    int duration = intent.getIntExtra(EXTRA_TRIP_DURATION, 0);
                    if (!origin.isValid() || (duration > 0 && !destination.isValid())) {
                        if (running) return;
                        endSession();
                        return;
                    }
                    manager.start(origin, duration > 0 ? destination : null, duration,
                        intent.getLongExtra(EXTRA_STOP_DELAY, defaultStopDelay(this)));
                } else if (!manager.restore()) {
                    endSession();
                    return;
                }
                running = true;
                onSessionChanged();
            }
        } catch (RuntimeException error) {
            onProviderFailure(error);
        }
    }

    public void endSession() {
        running = false;
        scheduleStopAlarm(0);
        try {
            manager.stop(true);
        } finally {
            hideNotification();
            stopSelf();
        }
    }

    public void onProviderFailure(RuntimeException error) {
        Log.w("LocationService", "Mock location failed", error);
        endSession();
        Toast.makeText(this, R.string.mock_provider_error, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onDestroy() {
        running = false;
        scheduleStopAlarm(0);
        try {
            manager.stop(false);
        } finally {
            manager = null;
            hideNotification();
            super.onDestroy();
        }
    }

    private void showStartingNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(getPackageName(),
                getString(R.string.mock_channel), NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null, null);
            notifications().createNotificationChannel(channel);
        }
        Notification notification = buildNotification(false);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } else if (Build.VERSION.SDK_INT >= 5) {
            startForeground(NOTIFICATION_ID, notification);
        } else {
            notifications().notify(NOTIFICATION_ID, notification);
        }
        foreground = true;
    }

    public void onSessionChanged() {
        if (foreground) notifications().notify(NOTIFICATION_ID, buildNotification(true));
        scheduleStopAlarm(manager.getDeadline());
    }

    // The update loop handles the deadline while awake. This alarm also covers device sleep.
    private void scheduleStopAlarm(long deadline) {
        if (scheduledDeadline == deadline) return;
        AlarmManager alarms = (AlarmManager) getSystemService(ALARM_SERVICE);
        Intent intent = new Intent(this, LocationService.class).setAction(ACTION_TIMER);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent alarm = PendingIntent.getService(this, 1, intent, flags);
        scheduledDeadline = deadline;
        if (deadline == 0) alarms.cancel(alarm);
        else if (Build.VERSION.SDK_INT >= 23) {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, alarm);
        } else alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, alarm);
    }

    private void hideNotification() {
        if (foreground && Build.VERSION.SDK_INT >= 5) stopForeground(true);
        notifications().cancel(NOTIFICATION_ID);
        foreground = false;
    }

    private NotificationManager notifications() {
        return (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    }

    private Notification buildNotification(boolean active) {
        int title = active ? R.string.mock_on : R.string.mock_starting;
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent content = PendingIntent.getActivity(this, 0, open, flags);
        PendingIntent stop = PendingIntent.getService(this, 0,
            new Intent(this, LocationService.class).setAction(ACTION_STOP), flags);
        if (Build.VERSION.SDK_INT >= 11) {
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, getPackageName()) : new Notification.Builder(this);
            builder.setSmallIcon(R.drawable.mock_status_icon).setOngoing(true).setOnlyAlertOnce(true)
                .setContentTitle(getText(title)).setContentText(getText(R.string.mock_notification_detail))
                .setContentIntent(content);
            if (Build.VERSION.SDK_INT >= 16) {
                builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, getText(R.string.mock_stop), stop);
            }
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
            }
            return Build.VERSION.SDK_INT >= 16 ? builder.build() : builder.getNotification();
        }
        Notification notification = new Notification(R.drawable.launcher, getText(title), System.currentTimeMillis());
        RemoteViews views = new RemoteViews(getPackageName(), R.layout.service_notification);
        views.setImageViewResource(R.id.notification_icon, R.drawable.launcher);
        views.setTextViewText(R.id.notification_text_line1, getText(title));
        views.setTextViewText(R.id.notification_text_line2, getText(R.string.mock_notification_detail));
        notification.contentView = views;
        notification.contentIntent = content;
        notification.flags |= Notification.FLAG_ONGOING_EVENT;
        return notification;
    }

    public static long defaultStopDelay(Context context) {
        return Math.max(0L, (long) SharedPrefs.getFixedCount(context) * Math.max(1, SharedPrefs.getTimeInterval(context)));
    }

    public static Intent doStart(Context context, boolean send, LocPoint origin, LocPoint destination, int duration) {
        return doStart(context, send, origin, destination, duration, defaultStopDelay(context));
    }

    public static Intent doStart(Context context, boolean send, LocPoint origin, LocPoint destination, int duration, long delay) {
        if (origin == null || !origin.isValid() || (destination != null && !destination.isValid())) return null;
        Intent intent = new Intent(context, LocationService.class).setAction(ACTION_START);
        intent.putExtra(EXTRA_ORIGIN_LAT, origin.getLatitude());
        intent.putExtra(EXTRA_ORIGIN_LON, origin.getLongitude());
        intent.putExtra(EXTRA_STOP_DELAY, delay);
        if (destination != null && duration > 0) {
            intent.putExtra(EXTRA_DESTINATION_LAT, destination.getLatitude());
            intent.putExtra(EXTRA_DESTINATION_LON, destination.getLongitude());
            intent.putExtra(EXTRA_TRIP_DURATION, duration);
        }
        if (send) {
            if (Build.VERSION.SDK_INT >= 26 && !running) context.startForegroundService(intent);
            else context.startService(intent);
        }
        return intent;
    }

    public static Intent doStop(Context context, boolean send) {
        Intent intent = new Intent(context, LocationService.class).setAction(ACTION_STOP);
        if (send && running) context.startService(intent);
        return intent;
    }

    public static Intent doSharedPrefsChange(Context context, boolean send) {
        if (!running) return null;
        Intent intent = new Intent(context, LocationService.class).setAction(ACTION_PREFS);
        if (send) context.startService(intent);
        return intent;
    }

    public static boolean isStarted() { return running; }

    public static LocationThreadManager getLocationThreadManager() { return manager; }
}
