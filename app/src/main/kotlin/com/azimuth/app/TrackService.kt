package com.azimuth.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import kotlin.math.sqrt

// Keeps GPS + gyro tracking alive while the screen is off
class TrackService : Service(), SensorEventListener, LocationListener {
    private lateinit var sm: SensorManager
    private lateinit var lm: LocationManager
    private var wl: PowerManager.WakeLock? = null
    private val g = FloatArray(3)
    private var lastGyroT = 0L
    private var lastAddT = 0L

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val ch = "azimuth_tracking"
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(ch, "Route tracking", NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, ch) else Notification.Builder(this)
        val n = nb.setContentTitle("Azimuth is mapping your route")
            .setContentText("Tracking continues with the screen off")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(pi).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(1, n)

        Track.running = true
        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (wl == null) {
            wl = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "azimuth:tracking")
            wl?.acquire(12 * 60 * 60 * 1000L)
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this) } catch (e: SecurityException) { }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        try { sm.unregisterListener(this) } catch (e: Exception) { }
        try { lm.removeUpdates(this) } catch (e: Exception) { }
        wl?.let { if (it.isHeld) it.release() }
        wl = null
        Track.running = false
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> for (i in 0..2) g[i] = g[i] * 0.9f + e.values[i] * 0.1f
            Sensor.TYPE_GYROSCOPE -> {
                val t = e.timestamp
                val gn = sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2])
                if (lastGyroT != 0L && gn > 1f) {
                    val dt = (t - lastGyroT) / 1e9f
                    val yaw = (e.values[0] * g[0] + e.values[1] * g[1] + e.values[2] * g[2]) / gn
                    Tracker.turn(-Math.toDegrees((yaw * dt).toDouble()).toFloat())
                }
                lastGyroT = t
                val now = System.currentTimeMillis()
                Tracker.predict(now)
                if (now - lastAddT > 700) {
                    lastAddT = now
                    if (Tracker.has && Tracker.moving(now)) Track.add(Tracker.lat, Tracker.lon, Tracker.acc, Tracker.speed)
                }
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, acc: Int) {}
    override fun onLocationChanged(l: Location) { Track.onFix(l) }
    override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}
}
