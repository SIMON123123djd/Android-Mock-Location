package com.github.warren_bank.mock_location.service.looper;

// based on:
//   https://github.com/mcastillof/FakeTraveler/blob/v1.6/app/src/main/java/cl/coders/faketraveler/MainActivity.java

import com.github.warren_bank.mock_location.service.microg_nlp_backend.UnifiedNlpManager;

import android.content.Context;
import android.location.LocationManager;
import android.os.Build;

public class AospMockLocationProviderManager {

    private static MockLocationProvider mockNetwork = null;
    private static MockLocationProvider mockGps     = null;
    private static MockLocationProvider mockFused   = null;
    private static UnifiedNlpManager    nlpManager  = null;

    /**
     * Initialize instances of 'MockLocationProvider'.
     */
    protected static void startMockingLocation(Context context) {
        startMockingLocationNetwork(context);
        startMockingLocationGps(context);

        if (Build.VERSION.SDK_INT >= 31) {
            startMockingLocationFused(context);
        }

        if (mockNetwork == null && mockGps == null && mockFused == null) {
            throw new SecurityException("No Android mock provider could start");
        }
        nlpManager = new UnifiedNlpManager(context);
    }

    private static void startMockingLocationNetwork(Context context) {
        stopMockingLocationNetwork();

        try {
            mockNetwork = new MockLocationProvider(LocationManager.NETWORK_PROVIDER, context);
        }
        catch (SecurityException e) {
            stopMockingLocationNetwork();
        }
    }

    private static void startMockingLocationGps(Context context) {
        stopMockingLocationGps();

        try {
            mockGps = new MockLocationProvider(LocationManager.GPS_PROVIDER, context);
        }
        catch (SecurityException e) {
            stopMockingLocationGps();
        }
    }

    private static void startMockingLocationFused(Context context) {
        stopMockingLocationFused();

        try {
            mockFused = new MockLocationProvider(LocationManager.FUSED_PROVIDER, context);
        }
        catch (SecurityException e) {
            stopMockingLocationFused();
        }
    }

    /**
     * Set a mocked location.
     *
     * @param lat latitude
     * @param lon longitude
     */
    protected static void exec(double lat, double lon) {
        boolean published = push(mockNetwork, lat, lon);
        published = push(mockGps, lat, lon) || published;
        published = push(mockFused, lat, lon) || published;
        if (!published) throw new IllegalStateException("No Android mock provider accepted the location");

        if (nlpManager != null) nlpManager.update(lat, lon);
    }

    private static boolean push(MockLocationProvider provider, double latitude, double longitude) {
        if (provider == null) return false;
        try {
            provider.pushLocation(latitude, longitude);
            return true;
        } catch (RuntimeException error) {
            return false;
        }
    }

    /**
     * Destroy instances of 'MockLocationProvider'.
     */
    protected static void stopMockingLocation() {
        stopMockingLocationNetwork();
        stopMockingLocationGps();
        stopMockingLocationFused();

        if (nlpManager != null) {
            nlpManager.close();
            nlpManager = null;
        }
    }

    private static void stopMockingLocationNetwork() {
        if (mockNetwork != null) {
            try {
                mockNetwork.shutdown();
            }
            catch(Exception e) {}
            mockNetwork = null;
        }
    }

    private static void stopMockingLocationGps() {
        if (mockGps != null) {
            try {
                mockGps.shutdown();
            }
            catch(Exception e) {}
            mockGps = null;
        }
    }

    private static void stopMockingLocationFused() {
        if (mockFused != null) {
            try {
                mockFused.shutdown();
            }
            catch(Exception e) {}
            mockFused = null;
        }
    }
}
