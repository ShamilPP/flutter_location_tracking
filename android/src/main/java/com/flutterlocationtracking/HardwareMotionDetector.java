package com.flutterlocationtracking;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * Low-power accelerometer motion wake detector used while STATIONARY so GPS
 * can sleep completely and re-engage instantly when physical motion resumes.
 * Requires zero extra Android runtime permissions and no Google Play Services.
 */
public final class HardwareMotionDetector implements SensorEventListener {
    public interface Listener {
        void onMotionDetected();
    }

    private static final float GRAVITY_EARTH = SensorManager.GRAVITY_EARTH;
    private static final float MOTION_DELTA_THRESHOLD = 1.45f; // m/s^2 deviation from 1g
    private static final int CONSECUTIVE_HITS_REQUIRED = 4;
    private static final long MIN_EVENT_GAP_MS = 250L;

    private final SensorManager sensorManager;
    private final Sensor accelerometer;
    private final Listener listener;

    private boolean registered = false;
    private int consecutiveHits = 0;
    private long lastSampleMs = 0L;

    public HardwareMotionDetector(Context context, Listener listener) {
        this.sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        this.accelerometer = sensorManager != null
                ? sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                : null;
        this.listener = listener;
    }

    public boolean isAvailable() {
        return accelerometer != null;
    }

    public void start() {
        if (registered || sensorManager == null || accelerometer == null) return;
        consecutiveHits = 0;
        lastSampleMs = 0L;
        try {
            registered = sensorManager.registerListener(
                    this,
                    accelerometer,
                    SensorManager.SENSOR_DELAY_NORMAL
            );
        } catch (Exception ignored) {
            registered = false;
        }
    }

    public void stop() {
        if (!registered || sensorManager == null) return;
        try {
            sensorManager.unregisterListener(this);
        } catch (Exception ignored) {}
        registered = false;
        consecutiveHits = 0;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.values == null || event.values.length < 3) return;
        long now = System.currentTimeMillis();
        if (now - lastSampleMs < MIN_EVENT_GAP_MS) return;
        lastSampleMs = now;

        float x = event.values[0];
        float y = event.values[1];
        float z = event.values[2];
        double magnitude = Math.sqrt((x * x) + (y * y) + (z * z));
        double delta = Math.abs(magnitude - GRAVITY_EARTH);

        if (delta >= MOTION_DELTA_THRESHOLD) {
            consecutiveHits++;
            if (consecutiveHits >= CONSECUTIVE_HITS_REQUIRED) {
                consecutiveHits = 0;
                stop();
                listener.onMotionDetected();
            }
        } else if (consecutiveHits > 0) {
            consecutiveHits--;
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
