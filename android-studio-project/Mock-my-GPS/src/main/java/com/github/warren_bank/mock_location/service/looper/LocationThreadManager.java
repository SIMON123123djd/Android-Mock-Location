package com.github.warren_bank.mock_location.service.looper;

// Joystick and route behavior based on https://github.com/xiangtailiang/FakeGPS.
import com.github.warren_bank.mock_location.data_model.LocPoint;
import com.github.warren_bank.mock_location.data_model.SharedPrefs;
import com.github.warren_bank.mock_location.event_hooks.IJoyStickPresenter;
import com.github.warren_bank.mock_location.security_model.RuntimePermissions;
import com.github.warren_bank.mock_location.service.LocationService;
import com.github.warren_bank.mock_location.ui.components.JoyStickView;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

public final class LocationThreadManager implements IJoyStickPresenter {
    private final LocationService service;
    private final SharedPreferences saved;
    private final Handler main = new Handler(Looper.getMainLooper());
    private JoyStickView joystick;
    private LocationThread thread;
    private LocPoint current;
    private LocPoint origin;
    private LocPoint destination;
    private long tripStart;
    private long tripEnd;
    private long deadline;
    private long stopDelay;
    private int revision;
    private boolean holdDestination;
    private int interval;

    public LocationThreadManager(LocationService service) {
        this.service = service;
        saved = service.getSharedPreferences("active_mock_session", 0);
    }

    public synchronized boolean restore() {
        String position = saved.getString("origin", null);
        if (position == null) return false;
        origin = new LocPoint(position);
        String target = saved.getString("destination", null);
        destination = target == null ? null : new LocPoint(target);
        tripStart = saved.getLong("tripStart", 0);
        tripEnd = saved.getLong("tripEnd", 0);
        deadline = saved.getLong("deadline", 0);
        stopDelay = saved.getLong("stopDelay", 0);
        holdDestination = saved.getBoolean("holdDestination", true);
        long now = SystemClock.elapsedRealtime();
        if (deadline != 0 && now >= deadline) return false;
        if (destination != null && now >= tripEnd) finishTrip();
        if (deadline != 0 && now >= deadline) return false;
        beginUpdates();
        return true;
    }

    public synchronized void start(LocPoint point, LocPoint target, int duration, long stopDelay) {
        this.stopDelay = Math.max(0, stopDelay);
        origin = point;
        destination = target;
        tripStart = SystemClock.elapsedRealtime();
        tripEnd = tripStart + duration * 1000L;
        deadline = target == null && this.stopDelay > 0 ? tripStart + this.stopDelay : 0;
        holdDestination = SharedPrefs.getTripHoldDestination(service);
        beginUpdates();
    }

    private void beginUpdates() {
        revision++;
        interval = Math.max(1, SharedPrefs.getTimeInterval(service));
        if (thread == null) MockLocationProviderManager.startMockingLocation(service);
        publish(SystemClock.elapsedRealtime());
        if (thread == null) {
            thread = new LocationThread(this);
            thread.startUpdates();
        }
        save();
        updateJoystick();
        scheduleNext();
    }

    public synchronized void stop(boolean clearSession) {
        if (thread != null) {
            thread.stopUpdates();
            thread = null;
        }
        MockLocationProviderManager.stopMockingLocation();
        if (joystick != null && joystick.isShowing()) {
            try { joystick.removeFromWindow(); }
            catch (RuntimeException ignored) {}
        }
        if (clearSession) saved.edit().clear().commit();
        current = null;
        main.removeCallbacksAndMessages(null);
    }

    synchronized void tick(LocationThread source) {
        if (source != thread) return;
        long now = SystemClock.elapsedRealtime();
        if ((deadline != 0 && now >= deadline) || (destination != null && now >= tripEnd)) {
            main.post(() -> handleBoundary(source));
            return;
        }
        try {
            publish(now);
            scheduleNext();
        } catch (RuntimeException error) {
            int failedRevision = revision;
            main.post(() -> reportFailure(source, failedRevision, error));
        }
    }

    private synchronized void handleBoundary(LocationThread source) {
        if (source != thread) return;
        long now = SystemClock.elapsedRealtime();
        try {
            if (deadline != 0 && now >= deadline) {
                service.endSession();
                return;
            }
            if (destination != null && now >= tripEnd) {
                finishTrip();
                publish(now);
                save();
                updateJoystick();
                service.onSessionChanged();
            }
            if (deadline != 0 && now >= deadline) service.endSession();
            else scheduleNext();
        } catch (RuntimeException error) {
            service.onProviderFailure(error);
        }
    }

    private synchronized void reportFailure(LocationThread source, int failedRevision, RuntimeException error) {
        if (source == thread && failedRevision == revision) service.onProviderFailure(error);
    }

    private void finishTrip() {
        origin = destination;
        destination = null;
        if (!holdDestination) deadline = tripEnd;
        else if (deadline == 0 && stopDelay > 0) deadline = tripEnd + stopDelay;
    }

    private void publish(long now) {
        LocPoint point = origin;
        if (destination != null) {
            double progress = Math.min(1.0, Math.max(0.0, (double) (now - tripStart) / (tripEnd - tripStart)));
            double latitude = origin.getLatitude() + (destination.getLatitude() - origin.getLatitude()) * progress;
            double delta = (destination.getLongitude() - origin.getLongitude() + 540) % 360 - 180;
            point = new LocPoint(latitude, wrapLongitude(origin.getLongitude() + delta * progress));
        }
        MockLocationProviderManager.exec(point.getLatitude(), point.getLongitude());
        current = point;
    }

    private void scheduleNext() {
        long boundary = destination == null ? deadline : deadline == 0 ? tripEnd : Math.min(deadline, tripEnd);
        long delay = boundary == 0 ? interval : Math.min(interval, boundary - SystemClock.elapsedRealtime());
        thread.schedule(Math.max(0, delay));
    }

    private void save() {
        saved.edit().putString("origin", origin.toString())
            .putString("destination", destination == null ? null : destination.toString())
            .putLong("tripStart", tripStart).putLong("tripEnd", tripEnd).putLong("deadline", deadline)
            .putLong("stopDelay", stopDelay).putBoolean("holdDestination", holdDestination).commit();
    }

    public synchronized void setStopDelay(long delay) {
        stopDelay = Math.max(0, delay);
        deadline = stopDelay == 0 ? 0 : SystemClock.elapsedRealtime() + stopDelay;
        save();
        scheduleNext();
        service.onSessionChanged();
    }

    public synchronized void keepHere() {
        if (current != null) jumpToLocation(current);
    }

    public synchronized void jumpToLocation(LocPoint point) {
        if (thread == null || !point.isValid()) return;
        if (destination != null && deadline == 0 && stopDelay > 0) deadline = SystemClock.elapsedRealtime() + stopDelay;
        origin = point;
        destination = null;
        applyPositionChange();
    }

    public synchronized void flyToLocation(LocPoint point, int seconds) {
        if (thread == null || !point.isValid() || seconds <= 0) return;
        origin = current;
        destination = point;
        tripStart = SystemClock.elapsedRealtime();
        tripEnd = tripStart + seconds * 1000L;
        applyPositionChange();
    }

    private void applyPositionChange() {
        try {
            beginUpdates();
            service.onSessionChanged();
        } catch (RuntimeException error) {
            service.onProviderFailure(error);
        }
    }

    public synchronized LocPoint getCurrentLocPoint() {
        return current == null ? null : new LocPoint(current);
    }

    public synchronized boolean isFlyMode() {
        return destination != null;
    }

    public synchronized long getDeadline() {
        return deadline;
    }

    public synchronized long getStopDelay() {
        return stopDelay;
    }

    public synchronized void refreshPreferences() {
        interval = Math.max(1, SharedPrefs.getTimeInterval(service));
        holdDestination = SharedPrefs.getTripHoldDestination(service);
        save();
        updateJoystick();
        scheduleNext();
    }

    private void updateJoystick() {
        boolean visible = destination == null && SharedPrefs.getFixedJoystickEnabled(service)
            && RuntimePermissions.canDrawOverlays(service);
        if (visible && joystick == null) {
            joystick = new JoyStickView(service);
            joystick.setJoyStickPresenter(this);
        }
        if (joystick == null || visible == joystick.isShowing()) return;
        try {
            if (visible) joystick.addToWindow();
            else joystick.removeFromWindow();
        } catch (RuntimeException error) {
            android.util.Log.w("MockLocation", "Joystick overlay unavailable", error);
        }
    }

    private synchronized void move(double north, double east) {
        if (current == null) return;
        double step = SharedPrefs.getFixedJoystickIncrement(service);
        double lat = Math.max(-90, Math.min(90, current.getLatitude() + north * step));
        double lon = wrapLongitude(current.getLongitude() + east * step);
        jumpToLocation(new LocPoint(lat, lon));
    }

    private static double wrapLongitude(double value) {
        return ((value + 180) % 360 + 360) % 360 - 180;
    }

    @Override public void onArrowUpClick() { move(1, 0); }
    @Override public void onArrowDownClick() { move(-1, 0); }
    @Override public void onArrowLeftClick() { move(0, -1); }
    @Override public void onArrowRightClick() { move(0, 1); }
}
