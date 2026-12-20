package com.azimuth.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.GeomagneticField
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import kotlin.math.*

val BG = 0xFF020A04.toInt()
val G = 0xFF39FF14.toInt()
val GD = 0xFF0E5A1C.toInt()
val GT = 0xFF9DFFB0.toInt()

object S {
    var heading = 0f
    var declination = 0f
    var useTrue = false
    var shake = 0f
    var accuracy = 0
    var field = 0f
    var loc: Location? = null
    var calibrated = false
    val covered = BooleanArray(12)
    fun prog(): Float = (covered.count { it } / 12f) * 0.6f + (accuracy / 3f) * 0.4f
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun paint(color: Int, size: Float = 0f, bold: Boolean = false, stroke: Float = 0f) =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        if (size > 0) { textSize = size; textAlign = Paint.Align.CENTER }
        if (bold) typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else typeface = Typeface.MONOSPACE
        if (stroke > 0) { style = Paint.Style.STROKE; strokeWidth = stroke }
    }

class CompassView(c: Context) : View(c) {
    private var ang = 0f
    private var vel = 0f
    private var last = 0L
    private val white = 0xFFFFFFFF.toInt()
    private val redC = 0xFFFF4D4D.toInt()
    private val tick = paint(G, stroke = 3f)
    private val tickDim = paint(GD, stroke = 2f)
    private val num = paint(white, 32f)
    private val card = paint(G, 68f, true)
    private val north = paint(redC, 80f, true)
    private val inter = paint(GT, 40f, true)
    private val big = paint(white, 120f, true)
    private val nameP = paint(G, 44f, true)
    private val small = paint(GT, 30f)
    private val fill = paint(G).apply { style = Paint.Style.FILL }
    private val redFill = paint(redC).apply { style = Paint.Style.FILL }
    private val full = arrayOf("NORTH", "NORTH-EAST", "EAST", "SOUTH-EAST", "SOUTH", "SOUTH-WEST", "WEST", "NORTH-WEST")
    private val short = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    init { setOnClickListener { S.useTrue = !S.useTrue } }

    override fun onDraw(cv: Canvas) {
        val now = System.nanoTime()
        val dt = if (last == 0L) 0.016f else min((now - last) / 1e9f, 0.05f)
        last = now
        val target = S.heading + if (S.useTrue) S.declination else 0f
        val d = ((target - ang + 540f) % 360f + 360f) % 360f - 180f
        vel += (95f * d - 11f * vel) * dt
        vel += (Math.random().toFloat() - 0.5f) * S.shake * 700f * dt
        ang = ((ang + vel * dt) % 360f + 360f) % 360f

        cv.drawColor(BG)
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h * 0.40f
        val r = min(w, h) * 0.42f
        for (i in 0..5) { tick.alpha = 14 * (6 - i); cv.drawCircle(cx, cy, r + i * 3f, tick) }
        tick.alpha = 255
        cv.drawCircle(cx, cy, r, tick)
        cv.drawCircle(cx, cy, r * 0.55f, tickDim)

        fun lab(deg: Int, rr: Float, t: String, p: Paint) {
            cv.save(); cv.rotate(deg.toFloat(), cx, cy)
            cv.drawText(t, cx, cy - rr + p.textSize * 0.35f, p)
            cv.restore()
        }

        cv.save()
        cv.rotate(-ang, cx, cy)
        for (i in 0 until 360 step 2) {
            cv.save(); cv.rotate(i.toFloat(), cx, cy)
            if (i == 0) {
                cv.drawPath(Path().apply { moveTo(cx, cy - r + 4f); lineTo(cx - 16f, cy - r + 44f); lineTo(cx + 16f, cy - r + 44f); close() }, redFill)
            } else {
                val len = when { i % 30 == 0 -> 34f; i % 10 == 0 -> 22f; else -> 10f }
                cv.drawLine(cx, cy - r, cx, cy - r + len, if (i % 10 == 0) tick else tickDim)
            }
            cv.restore()
            when {
                i % 90 == 0 -> lab(i, r - 105f, short[i / 45], if (i == 0) north else card)
                i % 45 == 0 -> lab(i, r - 110f, short[i / 45], inter)
                i % 30 == 0 -> lab(i, r - 66f, "$i°", num)
            }
        }
        cv.restore()

        cv.drawPath(Path().apply { moveTo(cx, cy - r + 8f); lineTo(cx - 18f, cy - r - 30f); lineTo(cx + 18f, cy - r - 30f); close() }, fill)
        cv.drawLine(cx - 22f, cy, cx + 22f, cy, tick)
        cv.drawLine(cx, cy - 22f, cx, cy + 22f, tick)

        val disp = ((target % 360f) + 360f) % 360f
        val idx = ((disp + 22.5f) / 45f).toInt() % 8
        cv.drawText("${disp.roundToInt() % 360}°", cx, cy + r + 135f, big)
        cv.drawText("${short[idx]}  ·  ${full[idx]}", cx, cy + r + 195f, nameP)
        cv.drawText("${if (S.useTrue) "TRUE NORTH" else "MAGNETIC NORTH"}  (tap to switch)", cx, cy + r + 240f, small)
        val l = S.loc
        val coords = if (l != null) "%.5f, %.5f".format(l.latitude, l.longitude) else "location off"
        cv.drawText(coords, cx, cy + r + 280f, small)
        postInvalidateOnAnimation()
    }
}

class CalView(c: Context) : View(c) {
    private val line = paint(GD, stroke = 6f)
    private val glow = paint(G, stroke = 3f)
    private val dot = paint(G).apply { style = Paint.Style.FILL }
    private val title = paint(G, 56f, true)
    private val txt = paint(GT, 32f)
    private val labels = arrayOf("UNRELIABLE", "LOW", "MEDIUM", "HIGH")

    override fun onDraw(cv: Canvas) {
        cv.drawColor(BG)
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h * 0.3f; val s = w * 0.36f
        fun pt(a: Double): PointF {
            val k = 1 + sin(a).pow(2)
            return PointF((cx + s * cos(a) / k).toFloat(), (cy + s * 0.9 * sin(a) * cos(a) / k).toFloat())
        }
        val path = Path()
        for (i in 0..120) { val p = pt(i / 120.0 * 2 * PI); if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
        cv.drawPath(path, line); cv.drawPath(path, glow)
        val d = pt(System.nanoTime() / 1e9 * 1.6)
        cv.drawCircle(d.x, d.y, 16f, dot)
        cv.drawText("CALIBRATE", cx, h * 0.52f, title)
        cv.drawText("Move your phone in a figure-8", cx, h * 0.57f, txt)
        cv.drawText("and rotate it all the way around", cx, h * 0.605f, txt)
        val pr = S.prog().coerceIn(0f, 1f)
        val bx = w * 0.15f; val bw = w * 0.7f; val by = h * 0.65f
        cv.drawRoundRect(bx, by, bx + bw, by + 22f, 11f, 11f, paint(GD, stroke = 3f))
        cv.drawRoundRect(bx, by, bx + bw * pr, by + 22f, 11f, 11f, dot)
        cv.drawText("${(pr * 100).roundToInt()}%", cx, by + 70f, title)
        cv.drawText("Sensor accuracy: ${labels[S.accuracy.coerceIn(0, 3)]}", cx, h * 0.77f, txt)
        cv.drawText("Directions covered: ${S.covered.count { it }}/12", cx, h * 0.805f, txt)
        val f = S.field
        val warn = f > 0 && (f < 20 || f > 70)
        cv.drawText("Magnetic field: ${f.roundToInt()} µT", cx, h * 0.84f, txt)
        if (warn) cv.drawText("Interference! Move away from metal/magnets", cx, h * 0.875f, paint(0xFFFFD60A.toInt(), 28f))
        else if (S.calibrated) cv.drawText("Calibrated ✓", cx, h * 0.875f, paint(G, 34f, true))
        postInvalidateOnAnimation()
    }
}

class MapView(c: Context) : View(c) {
    val pts = ArrayList<DoubleArray>()
    var dist = 0f
    var tracking = false
    private val grid = paint(0xFF08260F.toInt(), stroke = 1.5f)
    private val route = paint(G, stroke = 7f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val routeGlow = paint(0x4439FF14, stroke = 20f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = paint(G).apply { style = Paint.Style.FILL }
    private val txt = paint(GT, 30f)
    private val big = paint(G, 54f, true)

    fun add(l: Location) {
        if (pts.isNotEmpty()) {
            val q = pts.last(); val r = FloatArray(1)
            Location.distanceBetween(q[0], q[1], l.latitude, l.longitude, r)
            if (r[0] < 2f) return
            dist += r[0]
        }
        pts.add(doubleArrayOf(l.latitude, l.longitude)); invalidate()
    }
    fun clear() { pts.clear(); dist = 0f; invalidate() }

    override fun onDraw(cv: Canvas) {
        cv.drawColor(BG)
        val w = width.toFloat(); val h = height.toFloat()
        var x = 0f
        while (x < w) { cv.drawLine(x, 0f, x, h, grid); x += 60f }
        var y = 0f
        while (y < h) { cv.drawLine(0f, y, w, y, grid); y += 60f }
        cv.drawText("N ▲", w - 70f, 60f, txt)
        if (pts.isEmpty()) {
            cv.drawText("MAP", w / 2, h * 0.4f, big)
            cv.drawText(if (tracking) "Waiting for GPS fix…" else "Tap START to draw your route", w / 2, h * 0.46f, txt)
        } else {
            val lat0 = pts[0][0]; val lon0 = pts[0][1]; val k = cos(Math.toRadians(lat0))
            val xs = pts.map { (it[1] - lon0) * 111320.0 * k }
            val ys = pts.map { -(it[0] - lat0) * 110540.0 }
            val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
            val span = max(max(maxX - minX, maxY - minY), 40.0)
            val sc = (min(w, h) - 160f) / span
            val ox = w / 2 - ((minX + maxX) / 2 * sc); val oy = h * 0.45f - ((minY + maxY) / 2 * sc)
            val path = Path()
            for (i in pts.indices) {
                val px = (xs[i] * sc + ox).toFloat(); val py = (ys[i] * sc + oy).toFloat()
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            cv.drawPath(path, routeGlow); cv.drawPath(path, route)
            val sx = (xs[0] * sc + ox).toFloat(); val sy = (ys[0] * sc + oy).toFloat()
            cv.drawCircle(sx, sy, 12f, paint(GT, stroke = 4f))
            val ex = (xs.last() * sc + ox).toFloat(); val ey = (ys.last() * sc + oy).toFloat()
            val pulse = 18f + 8f * sin(System.nanoTime() / 3e8f)
            cv.drawCircle(ex, ey, pulse, paint(0x6639FF14, stroke = 4f))
            cv.drawCircle(ex, ey, 11f, fill)
        }
        val d = if (dist >= 1000) "%.2f km".format(dist / 1000) else "${dist.roundToInt()} m"
        cv.drawText("DISTANCE  $d   ·   POINTS ${pts.size}", w / 2, h - 30f, txt)
        if (tracking) postInvalidateOnAnimation()
    }
}

class MainActivity : Activity(), SensorEventListener, LocationListener {
    private lateinit var sm: SensorManager
    private lateinit var lm: LocationManager
    private lateinit var compass: CompassView
    private lateinit var cal: CalView
    private lateinit var map: MapView
    private lateinit var mapBar: LinearLayout
    private lateinit var content: FrameLayout
    private val tabs = ArrayList<TextView>()
    private var locOn = false
    private var sx = 0f; private var sy = 0f; private var first = true
    private val gv = FloatArray(3)
    private var gz = 9.8f
    private val rm = FloatArray(9); private val rm2 = FloatArray(9); private val ori = FloatArray(3)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = BG; window.navigationBarColor = BG
        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        compass = CompassView(this); cal = CalView(this); map = MapView(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(36), dp(16), dp(8)) }
        top.addView(ImageView(this).apply { setImageResource(R.drawable.logo) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        titleBox.addView(TextView(this).apply {
            text = "AZIMUTH"; setTextColor(G); textSize = 20f; letterSpacing = 0.3f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        })
        titleBox.addView(TextView(this).apply {
            text = "by Lakshan Chaturanga"; setTextColor(GT); textSize = 10f
            typeface = Typeface.MONOSPACE
        })
        top.addView(titleBox)
        root.addView(top)

        content = FrameLayout(this)
        content.addView(compass); content.addView(cal); content.addView(map)
        mapBar = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(60)) }
        var trackBtn: TextView? = null
        trackBtn = btn("START") {
            if (map.tracking) { map.tracking = false; trackBtn!!.text = "START" }
            else if (!hasPerm()) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1)
            else if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) askEnableLocation()
            else { startLoc(); map.tracking = true; trackBtn!!.text = "STOP"; S.loc?.let { map.add(it) }; map.invalidate() }
        }
        mapBar.addView(trackBtn)
        mapBar.addView(View(this), LinearLayout.LayoutParams(dp(16), 1))
        mapBar.addView(btn("CLEAR") { map.clear() })
        content.addView(mapBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        val nav = LinearLayout(this).apply { setPadding(0, dp(6), 0, dp(14)) }
        listOf("COMPASS", "MAP", "CALIBRATE").forEachIndexed { i, n ->
            val t = TextView(this).apply {
                text = n; gravity = Gravity.CENTER; textSize = 13f; setPadding(0, dp(12), 0, dp(12))
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); setOnClickListener { show(i) }
            }
            tabs.add(t); nav.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)
        show(2)
        if (hasPerm()) startLoc()
        else requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1)
    }

    private fun btn(t: String, f: () -> Unit) = TextView(this).apply {
        text = t; setTextColor(G); textSize = 14f; gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setPadding(dp(28), dp(12), dp(28), dp(12))
        background = GradientDrawable().apply { setStroke(dp(1), G); cornerRadius = dp(26).toFloat(); setColor(0x2239FF14) }
        setOnClickListener { f() }
    }

    private fun show(i: Int) {
        compass.visibility = if (i == 0) View.VISIBLE else View.GONE
        map.visibility = if (i == 1) View.VISIBLE else View.GONE
        mapBar.visibility = if (i == 1) View.VISIBLE else View.GONE
        cal.visibility = if (i == 2) View.VISIBLE else View.GONE
        tabs.forEachIndexed { k, t -> t.setTextColor(if (k == i) G else GD) }
    }

    private fun hasPerm() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun askEnableLocation() {
        AlertDialog.Builder(this).setTitle("Turn on location")
            .setMessage("Azimuth needs device location to draw your route and give true north.")
            .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            .setNegativeButton("Cancel", null).show()
    }

    @Suppress("MissingPermission")
    private fun startLoc() {
        if (locOn || !hasPerm()) return
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
            locOn = true
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { onLocationChanged(it) }
        } catch (e: Exception) { }
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        if (hasPerm()) { startLoc(); if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) askEnableLocation() }
    }

    override fun onResume() {
        super.onResume()
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        locOn = false; startLoc()
    }

    override fun onPause() {
        super.onPause(); sm.unregisterListener(this)
        if (!map.tracking) { try { lm.removeUpdates(this) } catch (e: Exception) { }; locOn = false }
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rm, e.values)
                val m = if (abs(gz) < 6f && SensorManager.remapCoordinateSystem(rm, SensorManager.AXIS_X, SensorManager.AXIS_Z, rm2)) rm2 else rm
                SensorManager.getOrientation(m, ori)
                val a = Math.toRadians(Math.toDegrees(ori[0].toDouble())).toFloat()
                if (first) { sx = cos(a); sy = sin(a); first = false }
                else { sx += (cos(a) - sx) * 0.35f; sy += (sin(a) - sy) * 0.35f }
                S.heading = ((Math.toDegrees(atan2(sy, sx).toDouble()).toFloat()) + 360f) % 360f
                S.covered[(S.heading / 30f).toInt().coerceIn(0, 11)] = true
                if (!S.calibrated && S.prog() >= 0.95f) { S.calibrated = true; runOnUiThread { show(0) } }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                gz = e.values[2]
                var n = 0f
                for (i in 0..2) { gv[i] = gv[i] * 0.9f + e.values[i] * 0.1f; n += (e.values[i] - gv[i]).pow(2) }
                S.shake = S.shake * 0.88f + min(sqrt(n) / 6f, 1f) * 0.12f
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                S.field = sqrt(e.values[0].pow(2) + e.values[1].pow(2) + e.values[2].pow(2))
                S.accuracy = e.accuracy
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor, acc: Int) { if (s.type == Sensor.TYPE_MAGNETIC_FIELD) S.accuracy = acc }

    override fun onLocationChanged(l: Location) {
        S.loc = l
        S.declination = GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), System.currentTimeMillis()).declination
        if (map.tracking) map.add(l)
    }
    override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}
}
