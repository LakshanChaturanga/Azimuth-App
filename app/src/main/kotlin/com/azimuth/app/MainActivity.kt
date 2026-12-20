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
    var mx = 0f
    var my = 0f
    var mz = 0f
    var hum = Float.NaN
    var temp = Float.NaN
    var press = Float.NaN
    var light = Float.NaN
    var gyro = Float.NaN
    var loc: Location? = null
    var calibrated = false
    val covered = BooleanArray(12)
    fun prog(): Float = (covered.count { it } / 12f) * 0.6f + (accuracy / 3f) * 0.4f
}

object Tracker {
    var lat = 0.0
    var lon = 0.0
    var has = false
    var varM = 0.0
    var speed = 0f
    var acc = 0f
    private var lastT = 0L
    private var bearingRef = Float.NaN
    private var headRef = 0f
    private fun angDiff(a: Float, b: Float) = ((a - b + 540f) % 360f + 360f) % 360f - 180f

    // Between GPS fixes: dead-reckon with the last GPS speed, turning with the gyro-fused heading
    fun predict(nowMs: Long, heading: Float) {
        if (!has) return
        val dt = ((nowMs - lastT) / 1000f).coerceIn(0f, 2f)
        if (dt <= 0f) return
        lastT = nowMs
        if (speed > 0.8f && !bearingRef.isNaN()) {
            val b = Math.toRadians((bearingRef + angDiff(heading, headRef)).toDouble())
            val d = (speed * dt).toDouble()
            lat += cos(b) * d / 110540.0
            lon += sin(b) * d / (111320.0 * cos(Math.toRadians(lat)))
            varM += (d * 0.35).pow(2)
        }
        varM += 0.6 * dt
    }

    // Kalman-style blend of the GPS fix with the predicted position, weighted by GPS accuracy
    fun update(l: Location, heading: Float) {
        val a = max(l.accuracy, 3f).toDouble()
        if (!has) { lat = l.latitude; lon = l.longitude; varM = a * a; has = true }
        else {
            val k = varM / (varM + a * a)
            lat += k * (l.latitude - lat); lon += k * (l.longitude - lon)
            varM = (1 - k) * varM
        }
        acc = l.accuracy
        lastT = System.currentTimeMillis()
        speed = if (l.hasSpeed()) l.speed else 0f
        if (l.hasBearing() && speed > 1.0f) { bearingRef = l.bearing; headRef = heading }
        else if (speed <= 0.8f) bearingRef = Float.NaN
    }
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
    var follow = false
    private var sc = 6f
    private val grid = paint(0xFF0A2E12.toInt(), stroke = 1.5f)
    private val ring = paint(0xFF1B7A2E.toInt(), stroke = 2f)
    private val route = paint(G, stroke = 9f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val glow = paint(0x3339FF14, stroke = 28f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = paint(G).apply { style = Paint.Style.FILL }
    private val white = paint(0xFFFFFFFF.toInt()).apply { style = Paint.Style.FILL }
    private val txt = paint(GT, 26f)
    private val lab = paint(GT, 24f).apply { textAlign = Paint.Align.LEFT }
    private val valP = paint(0xFFFFFFFF.toInt(), 26f, true).apply { textAlign = Paint.Align.RIGHT }
    private val head = paint(G, 26f, true).apply { textAlign = Paint.Align.LEFT }
    private val panel = paint(0xDD031008.toInt()).apply { style = Paint.Style.FILL }
    private val panelB = paint(GD, stroke = 2f)
    private val steps = doubleArrayOf(1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0, 20000.0, 50000.0)

    fun add(lat: Double, lon: Double, acc: Float, speed: Float) {
        if (pts.isNotEmpty()) {
            val q = pts.last(); val r = FloatArray(1)
            Location.distanceBetween(q[0], q[1], lat, lon, r)
            val minStep = if (speed < 0.5f) max(acc, 6f) else max(2.5f, min(acc * 0.5f, 10f))
            if (r[0] < minStep) return
            dist += r[0]
        }
        pts.add(doubleArrayOf(lat, lon)); invalidate()
    }
    fun clear() { pts.clear(); dist = 0f; invalidate() }

    private fun drawPanel(cv: Canvas) {
        val rows = ArrayList<Pair<String, String>>()
        val l = S.loc
        rows.add("SPEED" to if (Tracker.has) "%.1f km/h".format(Tracker.speed * 3.6f) else "--")
        rows.add("GPS" to if (l != null) "±${l.accuracy.roundToInt()} m" else "--")
        if (l != null && l.hasAltitude()) rows.add("ALTITUDE" to "${l.altitude.roundToInt()} m")
        rows.add("HEADING" to "${(((S.heading + S.declination) % 360f + 360f) % 360f).roundToInt() % 360}°")
        rows.add("MAGNETIC" to "${S.field.roundToInt()} µT")
        rows.add("MAG XYZ" to "${S.mx.roundToInt()} ${S.my.roundToInt()} ${S.mz.roundToInt()}")
        if (!S.temp.isNaN()) rows.add("TEMP" to "%.1f °C".format(S.temp))
        if (!S.hum.isNaN()) rows.add("HUMIDITY" to "${S.hum.roundToInt()} %")
        if (!S.press.isNaN()) rows.add("PRESSURE" to "${S.press.roundToInt()} hPa")
        if (!S.light.isNaN()) rows.add("LIGHT" to "${S.light.roundToInt()} lx")
        if (!S.gyro.isNaN()) rows.add("GYRO" to "${S.gyro.roundToInt()} °/s")
        rows.add("DISTANCE" to if (dist >= 1000) "%.2f km".format(dist / 1000) else "${dist.roundToInt()} m")
        val x = 14f; val y = 14f; val pw = 340f; val rh = 40f
        val ph = 54f + rows.size * rh
        cv.drawRoundRect(x, y, x + pw, y + ph, 18f, 18f, panel)
        cv.drawRoundRect(x, y, x + pw, y + ph, 18f, 18f, panelB)
        cv.drawText("LIVE DATA", x + 18f, y + 38f, head)
        rows.forEachIndexed { i, r ->
            val by = y + 54f + i * rh + 28f
            cv.drawText(r.first, x + 18f, by, lab)
            cv.drawText(r.second, x + pw - 18f, by, valP)
        }
    }

    private fun arrow(cv: Canvas, x: Float, y: Float, deg: Float) {
        cv.save(); cv.translate(x, y); cv.rotate(deg)
        cv.drawPath(Path().apply { moveTo(0f, -40f); lineTo(-18f, 16f); lineTo(0f, 7f); lineTo(18f, 16f); close() }, white)
        cv.restore()
    }

    override fun onDraw(cv: Canvas) {
        cv.drawColor(BG)
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w * 0.56f; val cy = h * 0.43f
        val half = min(w * 0.40f, h * 0.36f)
        val cur = if (Tracker.has) doubleArrayOf(Tracker.lat, Tracker.lon) else null
        val origin = if (follow && cur != null) cur else if (pts.isNotEmpty()) pts[0] else cur
        if (origin == null) {
            cv.drawText(if (tracking) "Waiting for GPS fix…" else "Tap START to begin mapping", cx, h * 0.8f, txt)
            drawPanel(cv); postInvalidateOnAnimation(); return
        }
        val k = cos(Math.toRadians(origin[0]))
        fun px(p: DoubleArray) = ((p[1] - origin[1]) * 111320.0 * k).toFloat()
        fun py(p: DoubleArray) = (-(p[0] - origin[0]) * 110540.0).toFloat()

        var maxR = 30f
        for (p in pts) maxR = max(maxR, hypot(px(p), py(p)))
        if (cur != null) maxR = max(maxR, hypot(px(cur), py(cur)))
        val target = (half / (maxR * 1.2f)).coerceIn(0.002f, 60f)
        sc += (target - sc) * 0.08f

        var step = steps.last()
        for (st in steps) if (st * sc >= 80) { step = st; break }
        val stepPx = (step * sc).toFloat()
        var gx = cx % stepPx
        while (gx < w) { cv.drawLine(gx, 0f, gx, h, grid); gx += stepPx }
        var gy = cy % stepPx
        while (gy < h) { cv.drawLine(0f, gy, w, gy, grid); gy += stepPx }
        var i = 1
        while (i <= 6 && i * stepPx <= half * 1.25f) {
            cv.drawCircle(cx, cy, i * stepPx, ring)
            val m = step * i
            cv.drawText(if (m >= 1000) "%.1f km".format(m / 1000) else "${m.roundToInt()} m", cx, cy - i * stepPx - 8f, txt)
            i++
        }
        cv.drawText("N ▲", w - 70f, 60f, txt)

        fun sx(p: DoubleArray) = cx + px(p) * sc
        fun sy(p: DoubleArray) = cy + py(p) * sc
        if (pts.isNotEmpty()) {
            val path = Path()
            for (j in pts.indices) { if (j == 0) path.moveTo(sx(pts[j]), sy(pts[j])) else path.lineTo(sx(pts[j]), sy(pts[j])) }
            if (tracking && cur != null) path.lineTo(sx(cur), sy(cur))
            cv.drawPath(path, glow); cv.drawPath(path, route)
            val st = pts[0]
            cv.drawCircle(sx(st), sy(st), 14f, paint(GT, stroke = 5f))
            cv.drawText("START", sx(st), sy(st) - 26f, txt)
        }
        if (cur != null) {
            val ex = sx(cur); val ey = sy(cur)
            cv.drawCircle(ex, ey, 24f + 8f * sin(System.nanoTime() / 3e8f), paint(0x6639FF14, stroke = 4f))
            cv.drawCircle(ex, ey, 12f, fill)
            arrow(cv, ex, ey - 52f, (S.heading + S.declination))
        }
        drawPanel(cv)
        postInvalidateOnAnimation()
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
            else { startLoc(); map.tracking = true; trackBtn!!.text = "STOP"; if (Tracker.has) map.add(Tracker.lat, Tracker.lon, Tracker.acc, 0f); map.invalidate() }
        }
        mapBar.addView(trackBtn)
        mapBar.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        mapBar.addView(btn("CLEAR") { map.clear() })
        var viewBtn: TextView? = null
        viewBtn = btn("VIEW: START") {
            map.follow = !map.follow
            viewBtn!!.text = if (map.follow) "VIEW: ME" else "VIEW: START"
            map.invalidate()
        }
        mapBar.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        mapBar.addView(viewBtn)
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
        setPadding(dp(16), dp(12), dp(16), dp(12))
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
        for (t in intArrayOf(Sensor.TYPE_RELATIVE_HUMIDITY, Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_PRESSURE, Sensor.TYPE_LIGHT, Sensor.TYPE_GYROSCOPE))
            sm.getDefaultSensor(t)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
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
                Tracker.predict(System.currentTimeMillis(), S.heading)
                S.covered[(S.heading / 30f).toInt().coerceIn(0, 11)] = true
                if (!S.calibrated && S.prog() >= 0.95f) { S.calibrated = true; runOnUiThread { show(0) } }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                gz = e.values[2]
                var n = 0f
                for (i in 0..2) { gv[i] = gv[i] * 0.9f + e.values[i] * 0.1f; n += (e.values[i] - gv[i]).pow(2) }
                S.shake = S.shake * 0.88f + min(sqrt(n) / 6f, 1f) * 0.12f
            }
            Sensor.TYPE_RELATIVE_HUMIDITY -> S.hum = e.values[0]
            Sensor.TYPE_AMBIENT_TEMPERATURE -> S.temp = e.values[0]
            Sensor.TYPE_PRESSURE -> S.press = e.values[0]
            Sensor.TYPE_LIGHT -> S.light = e.values[0]
            Sensor.TYPE_GYROSCOPE -> S.gyro = sqrt(e.values[0].pow(2) + e.values[1].pow(2) + e.values[2].pow(2)) * 57.2958f
            Sensor.TYPE_MAGNETIC_FIELD -> {
                S.mx = e.values[0]; S.my = e.values[1]; S.mz = e.values[2]
                S.field = sqrt(e.values[0].pow(2) + e.values[1].pow(2) + e.values[2].pow(2))
                S.accuracy = e.accuracy
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor, acc: Int) { if (s.type == Sensor.TYPE_MAGNETIC_FIELD) S.accuracy = acc }

    override fun onLocationChanged(l: Location) {
        S.loc = l
        S.declination = GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), System.currentTimeMillis()).declination
        if (l.accuracy <= 50f) {
            Tracker.update(l, S.heading)
            if (map.tracking && l.accuracy <= 30f) map.add(Tracker.lat, Tracker.lon, l.accuracy, l.speed)
        }
    }
    override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}
}
