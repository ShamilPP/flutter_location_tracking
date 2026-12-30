package com.flutterlocationtracking;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.google.android.gms.location.Geofence;
import com.google.android.gms.location.GeofencingClient;
import com.google.android.gms.location.GeofencingEvent;
import com.google.android.gms.location.GeofencingRequest;
import com.google.android.gms.location.LocationServices;

/**
 * Registers an OS-level circular EXIT geofence while STATIONARY so GPS wakes
 * even when driving away smoothly with low accelerometer motion.
 * Gracefully no-ops if Google Play Services is unavailable.
 */
public final class StationaryGeofenceHelper {
    public static final String ACTION_GEOFENCE_EXIT = "com.flutterlocationtracking.ACTION_GEOFENCE_EXIT";
    private static final String REQUEST_ID = "flt_stationary_exit";
    private static final int REQUEST_CODE = 7706;
    private static final float MIN_RELIABLE_RADIUS_M = 100f;

    private StationaryGeofenceHelper() {}

    @SuppressLint("MissingPermission")
    public static void register(Context context, double latitude, double longitude, double configuredRadiusM) {
        if (!PowerHelper.hasLocationPermission(context)) return;
        try {
            float radius = (float) Math.max(MIN_RELIABLE_RADIUS_M, configuredRadiusM);
            GeofencingClient client = LocationServices.getGeofencingClient(context.getApplicationContext());
            Geofence fence = new Geofence.Builder()
                    .setRequestId(REQUEST_ID)
                    .setCircularRegion(latitude, longitude, radius)
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
                    .build();
            GeofencingRequest req = new GeofencingRequest.Builder()
                    .setInitialTrigger(0)
                    .addGeofence(fence)
                    .build();
            PendingIntent pi = buildPendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT);
            client.addGeofences(req, pi)
                    .addOnSuccessListener(unused ->
                            PointDatabase.getInstance(context).appendLog("INFO", "GEOFENCE_REGISTERED", "radius=" + radius + "m"))
                    .addOnFailureListener(e ->
                            PointDatabase.getInstance(context).appendLog("WARN", "GEOFENCE_REGISTER_FAIL", String.valueOf(e.getMessage())));
        } catch (Throwable t) {
            PointDatabase.getInstance(context).appendLog("WARN", "GEOFENCE_UNAVAILABLE", String.valueOf(t.getMessage()));
        }
    }

    public static void unregister(Context context) {
        try {
            GeofencingClient client = LocationServices.getGeofencingClient(context.getApplicationContext());
            PendingIntent pi = buildPendingIntent(context, PendingIntent.FLAG_NO_CREATE);
            if (pi != null) {
                client.removeGeofences(pi);
                pi.cancel();
            }
        } catch (Throwable ignored) {}
    }

    public static boolean isExitEvent(Intent intent) {
        if (intent == null) return false;
        try {
            GeofencingEvent event = GeofencingEvent.fromIntent(intent);
            if (event == null || event.hasError()) return false;
            return event.getGeofenceTransition() == Geofence.GEOFENCE_TRANSITION_EXIT;
        } catch (Throwable t) {
            return false;
        }
    }

    private static PendingIntent buildPendingIntent(Context context, int baseFlags) {
        // Explicit intent targeting a non-exported receiver; FLAG_MUTABLE is required
        // on Android 12+ so Play Services can attach GeofencingEvent extras.
        Intent intent = new Intent(context.getApplicationContext(), TrackingInternalReceiver.class);
        intent.setAction(ACTION_GEOFENCE_EXIT);
        int flags = baseFlags;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(context.getApplicationContext(), REQUEST_CODE, intent, flags);
    }
}
