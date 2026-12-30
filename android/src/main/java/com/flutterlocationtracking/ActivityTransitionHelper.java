package com.flutterlocationtracking;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.content.ContextCompat;

import com.google.android.gms.location.ActivityRecognition;
import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionEvent;
import com.google.android.gms.location.ActivityTransitionRequest;
import com.google.android.gms.location.ActivityTransitionResult;
import com.google.android.gms.location.DetectedActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * Optional Google Play Services Activity Transition detector.
 * Automatically activates when the host app declares & grants ACTIVITY_RECOGNITION
 * (Android 10+); gracefully skips otherwise so apps without that permission keep
 * using the zero-permission accelerometer + geofence wake stack.
 */
public final class ActivityTransitionHelper {
    public static final String ACTION_ACTIVITY_TRANSITION = "com.flutterlocationtracking.ACTION_ACTIVITY_TRANSITION";
    private static final int REQUEST_CODE = 7707;

    private ActivityTransitionHelper() {}

    public static boolean hasPermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true;
        return ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    public static void register(Context context) {
        if (!hasPermission(context)) return;
        try {
            int[] activities = new int[]{
                    DetectedActivity.STILL,
                    DetectedActivity.WALKING,
                    DetectedActivity.RUNNING,
                    DetectedActivity.ON_BICYCLE,
                    DetectedActivity.IN_VEHICLE
            };
            List<ActivityTransition> transitions = new ArrayList<>();
            for (int type : activities) {
                transitions.add(new ActivityTransition.Builder()
                        .setActivityType(type)
                        .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                        .build());
                transitions.add(new ActivityTransition.Builder()
                        .setActivityType(type)
                        .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT)
                        .build());
            }
            ActivityTransitionRequest request = new ActivityTransitionRequest(transitions);
            PendingIntent pi = buildPendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT);
            ActivityRecognition.getClient(context.getApplicationContext())
                    .requestActivityTransitionUpdates(request, pi)
                    .addOnSuccessListener(unused ->
                            PointDatabase.getInstance(context).appendLog("INFO", "ACTIVITY_REGISTERED", "Transition API active"))
                    .addOnFailureListener(e ->
                            PointDatabase.getInstance(context).appendLog("WARN", "ACTIVITY_REGISTER_FAIL", String.valueOf(e.getMessage())));
        } catch (Throwable t) {
            PointDatabase.getInstance(context).appendLog("WARN", "ACTIVITY_UNAVAILABLE", String.valueOf(t.getMessage()));
        }
    }

    @SuppressLint("MissingPermission")
    public static void unregister(Context context) {
        try {
            PendingIntent pi = buildPendingIntent(context, PendingIntent.FLAG_NO_CREATE);
            if (pi != null) {
                ActivityRecognition.getClient(context.getApplicationContext())
                        .removeActivityTransitionUpdates(pi);
                pi.cancel();
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Returns {@code true} if the intent indicates the user left STILL or entered
     * an active movement state (walking, running, cycling, vehicle).
     */
    public static boolean isMovingWakeEvent(Intent intent) {
        if (intent == null) return false;
        try {
            if (!ActivityTransitionResult.hasResult(intent)) return false;
            ActivityTransitionResult result = ActivityTransitionResult.extractResult(intent);
            if (result == null) return false;
            for (ActivityTransitionEvent event : result.getTransitionEvents()) {
                int type = event.getActivityType();
                int transition = event.getTransitionType();
                if (type == DetectedActivity.STILL && transition == ActivityTransition.ACTIVITY_TRANSITION_EXIT) {
                    return true;
                }
                if (type != DetectedActivity.STILL && transition == ActivityTransition.ACTIVITY_TRANSITION_ENTER) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static PendingIntent buildPendingIntent(Context context, int baseFlags) {
        // Explicit intent targeting a non-exported receiver; FLAG_MUTABLE is required
        // on Android 12+ so Play Services can attach ActivityTransitionResult extras.
        Intent intent = new Intent(context.getApplicationContext(), TrackingInternalReceiver.class);
        intent.setAction(ACTION_ACTIVITY_TRANSITION);
        int flags = baseFlags;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(context.getApplicationContext(), REQUEST_CODE, intent, flags);
    }
}
