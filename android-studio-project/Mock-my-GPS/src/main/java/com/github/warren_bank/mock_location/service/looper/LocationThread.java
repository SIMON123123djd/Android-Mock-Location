package com.github.warren_bank.mock_location.service.looper;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;

final class LocationThread extends HandlerThread {
    private final LocationThreadManager manager;
    private Handler handler;

    LocationThread(LocationThreadManager manager) {
        super("MockLocation", Process.THREAD_PRIORITY_DEFAULT);
        this.manager = manager;
    }

    void startUpdates() {
        start();
        handler = new Handler(getLooper());
    }

    void schedule(long delay) {
        handler.removeCallbacks(update);
        handler.postDelayed(update, delay);
    }

    void stopUpdates() {
        handler.removeCallbacksAndMessages(null);
        getLooper().quit();
    }

    private final Runnable update = this::runUpdate;

    private void runUpdate() {
        manager.tick(this);
    }
}
