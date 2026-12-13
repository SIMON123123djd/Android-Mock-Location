package com.github.warren_bank.mock_location.service.microg_nlp_backend;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.RemoteException;

public class UnifiedNlpManager {
    private volatile ILocationService locationService;
    private final Context context;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            locationService = ILocationService.Stub.asInterface(service);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            locationService = null;
        }
    };
    private boolean bound;

    public UnifiedNlpManager(Context context) {
        this.context = context;
        try {
            bound = context.bindService(ServiceIntentBuilder.getLocationServiceBindIntent(),
                connection, Context.BIND_AUTO_CREATE);
        } catch (SecurityException ignored) {}
    }

    public void close() {
        if (bound) {
            context.unbindService(connection);
            bound = false;
        }
        locationService = null;
    }

    public void update(double lat, double lon) {
        ILocationService target = locationService;
        if (target != null) {
            try {
                target.update(lat, lon);
            }
            catch (RemoteException e) {}
        }
    }

}
