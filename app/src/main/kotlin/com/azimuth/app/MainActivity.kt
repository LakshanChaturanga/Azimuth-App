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
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ScaleGestureDetector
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
    var bearing = Float.NaN
    private var lastT = 0L
    private var fixT = 0L

    // Gyro: change of travel direction, measured around the gravity axis (works in a pocket or a hand)
    fun turn(d: Float) { if (!bearing.isNaN()) bearing = ((bearing + d) % 360f + 360f) % 360f }

    fun moving(nowMs: Long) = speed > 0.8f && !bearing.isNaN() && nowMs - fixT < 4000

    // Between GPS fixes: keep moving along the gyro-corrected bearing at the last GPS speed
    fun predict(nowMs: Long) {
        if (!has) return
        val dt = ((nowMs - lastT) / 1000f).coerceIn(0f, 1f)
        if (dt <= 0f) return
        lastT = nowMs
        if (moving(nowMs)) {
            val br = Math.toRadians(bearing.toDouble())
            val d = (speed * dt).toDouble()
            lat += cos(br) * d / 110540.0
            lon += sin(br) * d / (111320.0 * cos(Math.toRadians(lat)))
            varM += (d * 0.35).pow(2)
        }
        varM += 0.6 * dt
    }

    // Kalman-style blend of each GPS fix with the predicted position, weighted by GPS accuracy
    fun update(l: Location) {
        val a = max(l.accuracy, 3f).toDouble()
        if (!has) { lat = l.latitude; lon = l.longitude; varM = a * a; has = true }
        else {
            val k = varM / (varM + a * a)
            lat += k * (l.latitude - lat); lon += k * (l.longitude - lon)
            varM = (1 - k) * varM
        }
        acc = l.accuracy
        fixT = System.currentTimeMillis(); lastT = fixT
        speed = if (l.hasSpeed()) l.speed else 0f
        if (l.hasBearing() && speed > 1.0f) {
            if (bearing.isNaN()) bearing = l.bearing
            else {
                val d = ((l.bearing - bearing + 540f) % 360f + 360f) % 360f - 180f
                bearing = ((bearing + 0.5f * d) % 360f + 360f) % 360f
            }
        } else if (speed <= 0.8f) bearing = Float.NaN
    }
}

object Track {
    val pts = ArrayList<DoubleArray>()
    var dist = 0f
    var running = false

    fun add(lat: Double, lon: Double, acc: Float, speed: Float) {
        if (pts.isNotEmpty()) {
            val q = pts.last(); val r = FloatArray(1)
            Location.distanceBetween(q[0], q[1], lat, lon, r)
            val minStep = if (speed < 0.5f) max(acc, 6f) else max(2.5f, min(acc * 0.5f, 10f))
            if (r[0] < minStep) return
            dist += r[0]
        }
        pts.add(doubleArrayOf(lat, lon))
    }
    fun clear() { pts.clear(); dist = 0f }

    fun onFix(l: Location) {
        S.loc = l
        S.declination = GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), System.currentTimeMillis()).declination
        if (l.accuracy <= 50f) {
            Tracker.update(l)
            if (running && l.accuracy <= 30f) add(Tracker.lat, Tracker.lon, l.accuracy, l.speed)
        }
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
        for (j in intArrayOf(45, 135, 225, 315)) lab(j, r - 110f, short[j / 45], inter)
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
    var follow = false
    var manual = false
    var onZoom: ((Boolean) -> Unit)? = null
    private var sc = 6f
    private var tgt = 6f
    private var pinch = 1f
    private val scaler = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { pinch = 1f; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean { pinch *= d.scaleFactor; zoom(d.scaleFactor, false); return true }
        override fun onScaleEnd(d: ScaleGestureDetector) { if (abs(pinch - 1f) > 0.05f) onZoom?.invoke(pinch > 1f) }
    })
    private val grid = paint(0xFF0A2E12.toInt(), stroke = 1.5f)
    private val ring = paint(0xFF1B7A2E.toInt(), stroke = 2f)
    private val glow = paint(0x3339FF14, stroke = 30f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val outline = paint(0xFF010603.toInt(), stroke = 20f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val route = paint(G, stroke = 11f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val core = paint(0xFFE8FFE0.toInt(), stroke = 3f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = paint(G).apply { style = Paint.Style.FILL }
    private val white = paint(0xFFFFFFFF.toInt()).apply { style = Paint.Style.FILL }
    private val whiteS = paint(0xFFFFFFFF.toInt(), stroke = 6f)
    private val accF = paint(0x2239FF14).apply { style = Paint.Style.FILL }
    private val accS = paint(0x8839FF14.toInt(), stroke = 2f)
    private val txt = paint(GT, 26f)
    private val txtB = paint(0xFFFFFFFF.toInt(), 28f, true)
    private val lab = paint(GT, 24f).apply { textAlign = Paint.Align.LEFT }
    private val valP = paint(0xFFFFFFFF.toInt(), 26f, true).apply { textAlign = Paint.Align.RIGHT }
    private val head = paint(G, 26f, true).apply { textAlign = Paint.Align.LEFT }
    private val panel = paint(0xDD031008.toInt()).apply { style = Paint.Style.FILL }
    private val panelB = paint(GD, stroke = 2f)
    private val steps = doubleArrayOf(1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0, 20000.0, 50000.0)

    override fun onTouchEvent(ev: MotionEvent): Boolean { scaler.onTouchEvent(ev); return true }

    fun zoom(f: Float, sound: Boolean = true) {
        if (!manual) { manual = true; tgt = sc }
        tgt = (tgt * f).coerceIn(0.002f, 200f)
        if (sound) onZoom?.invoke(f > 1f)
        invalidate()
    }
    fun fit() { manual = false; invalidate() }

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
        val dist = Track.dist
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
        cv.drawPath(Path().apply { moveTo(0f, -44f); lineTo(-20f, 18f); lineTo(0f, 8f); lineTo(20f, 18f); close() }, white)
        cv.restore()
    }

    override fun onDraw(cv: Canvas) {
        cv.drawColor(BG)
        val pts = Track.pts
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w * 0.56f; val cy = h * 0.43f
        val half = min(w * 0.40f, h * 0.36f)
        val cur = if (Tracker.has) doubleArrayOf(Tracker.lat, Tracker.lon) else null
        val origin = if (follow && cur != null) cur else if (pts.isNotEmpty()) pts[0] else cur
        if (origin == null) {
            cv.drawText(if (Track.running) "Waiting for GPS fix…" else "Tap START to begin mapping", cx, h * 0.8f, txt)
            drawPanel(cv); postInvalidateOnAnimation(); return
        }
        val k = cos(Math.toRadians(origin[0]))
        fun px(p: DoubleArray) = ((p[1] - origin[1]) * 111320.0 * k).toFloat()
        fun py(p: DoubleArray) = (-(p[0] - origin[0]) * 110540.0).toFloat()

        var maxR = 30f
        for (p in pts) maxR = max(maxR, hypot(px(p), py(p)))
        if (cur != null) maxR = max(maxR, hypot(px(cur), py(cur)))
        val auto = (half / (maxR * 1.2f)).coerceIn(0.002f, 60f)
        val goal = if (manual) tgt else auto
        sc += (goal - sc) * 0.15f
        if (!manual) tgt = sc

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
        cv.drawText(if (manual) "ZOOM: MANUAL" else "ZOOM: AUTO", w - 130f, 100f, txt)

        fun sx(p: DoubleArray) = cx + px(p) * sc
        fun sy(p: DoubleArray) = cy + py(p) * sc
        if (pts.isNotEmpty()) {
            val path = Path()
            for (j in pts.indices) { if (j == 0) path.moveTo(sx(pts[j]), sy(pts[j])) else path.lineTo(sx(pts[j]), sy(pts[j])) }
            if (Track.running && cur != null) path.lineTo(sx(cur), sy(cur))
            cv.drawPath(path, glow); cv.drawPath(path, outline); cv.drawPath(path, route); cv.drawPath(path, core)
            val st = pts[0]
            cv.drawCircle(sx(st), sy(st), 16f, whiteS)
            cv.drawCircle(sx(st), sy(st), 7f, fill)
            cv.drawText("START", sx(st), sy(st) - 30f, txtB)
        }
        if (cur != null) {
            val ex = sx(cur); val ey = sy(cur)
            val ar = (Tracker.acc * sc).coerceIn(0f, w)
            if (ar > 20f) { cv.drawCircle(ex, ey, ar, accF); cv.drawCircle(ex, ey, ar, accS) }
            cv.drawCircle(ex, ey, 30f + 8f * sin(System.nanoTime() / 3e8f), paint(0x6639FF14, stroke = 4f))
            cv.drawCircle(ex, ey, 20f, white)
            cv.drawCircle(ex, ey, 13f, fill)
            val dir = if (Tracker.speed > 1f && !Tracker.bearing.isNaN()) Tracker.bearing else S.heading + S.declination
            arrow(cv, ex, ey - 62f, dir)
            cv.drawText("YOU", ex, ey + 62f, txtB)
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
    private lateinit var zoomBar: LinearLayout
    private lateinit var content: FrameLayout
    private var trackBtn: TextView? = null
    private val tabs = ArrayList<TextView>()
    private var locOn = false
    private var sx = 0f; private var sy = 0f; private var first = true
    private val gv = FloatArray(3)
    private var gz = 9.8f
    private val rm = FloatArray(9); private val rm2 = FloatArray(9); private val ori = FloatArray(3)
    private val hd = Handler(Looper.getMainLooper())
    private var radarId = 0
    private var radarStream = 0
    private var sp: SoundPool? = null
    private var zinId = 0
    private var zoutId = 0
    private var soundOn = true
    private var curTab = 2
    private val radarLoop = object : Runnable {
        override fun run() {
            if (soundOn && curTab == 1) {
                sp?.let { p -> p.stop(radarStream); radarStream = p.play(radarId, 0.8f, 0.8f, 2, 0, 1f) }
            }
            hd.postDelayed(this, 4000)
        }
    }

    private fun radarSync() {
        hd.removeCallbacks(radarLoop)
        if (soundOn && curTab == 1) hd.post(radarLoop)
        else sp?.stop(radarStream)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = BG; window.navigationBarColor = BG
        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        compass = CompassView(this); cal = CalView(this); map = MapView(this)

        sp = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        ).build()
        sp!!.setOnLoadCompleteListener { _, id, status -> if (status == 0 && id == radarId) runOnUiThread { radarSync() } }
        zinId = sp!!.load(this, R.raw.zoom_in, 1)
        zoutId = sp!!.load(this, R.raw.zoom_out, 1)
        radarId = sp!!.load(this, R.raw.radar, 1)
        map.onZoom = { zin -> if (soundOn) sp?.play(if (zin) zinId else zoutId, 1f, 1f, 1, 0, 1f) }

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
        trackBtn = btn("START") {
            if (Track.running) stopTracking()
            else if (!hasPerm()) askPerms()
            else if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) askEnableLocation()
            else startTracking()
        }
        mapBar.addView(trackBtn)
        mapBar.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        mapBar.addView(btn("CLEAR") { Track.clear(); map.invalidate() })
        var viewBtn: TextView? = null
        viewBtn = btn("VIEW: START") {
            map.follow = !map.follow
            viewBtn!!.text = if (map.follow) "VIEW: ME" else "VIEW: START"
            map.invalidate()
        }
        mapBar.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        mapBar.addView(viewBtn)
        content.addView(mapBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        zoomBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sz = dp(52)
        fun addMini(v: TextView) = zoomBar.addView(v, LinearLayout.LayoutParams(sz, sz).apply { bottomMargin = dp(10) })
        addMini(mini("+", 24f) { map.zoom(1.6f) })
        addMini(mini("−", 24f) { map.zoom(1f / 1.6f) })
        addMini(mini("FIT", 12f) { map.fit() })
        var sndBtn: TextView? = null
        sndBtn = mini("🔊", 20f) {
            soundOn = !soundOn
            sndBtn!!.text = if (soundOn) "🔊" else "🔇"
            radarSync()
        }
        addMini(sndBtn)
        content.addView(zoomBar, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(10) })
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
        if (hasPerm()) startLoc() else askPerms()
    }

    private fun btn(t: String, f: () -> Unit) = TextView(this).apply {
        text = t; setTextColor(G); textSize = 14f; gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply { setStroke(dp(1), G); cornerRadius = dp(26).toFloat(); setColor(0x2239FF14) }
        setOnClickListener { f() }
    }

    private fun mini(t: String, size: Float, f: () -> Unit) = TextView(this).apply {
        text = t; setTextColor(G); textSize = size; gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(1), G); setColor(0xCC031008.toInt()) }
        setOnClickListener { f() }
    }

    private fun show(i: Int) {
        curTab = i
        compass.visibility = if (i == 0) View.VISIBLE else View.GONE
        map.visibility = if (i == 1) View.VISIBLE else View.GONE
        mapBar.visibility = if (i == 1) View.VISIBLE else View.GONE
        zoomBar.visibility = if (i == 1) View.VISIBLE else View.GONE
        cal.visibility = if (i == 2) View.VISIBLE else View.GONE
        tabs.forEachIndexed { k, t -> t.setTextColor(if (k == i) G else GD) }
        radarSync()
    }

    private fun hasPerm() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun askPerms() {
        val p = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        requestPermissions(p, 1)
    }

    private fun askEnableLocation() {
        AlertDialog.Builder(this).setTitle("Turn on location")
            .setMessage("Azimuth needs device location to draw your route and give true north.")
            .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            .setNegativeButton("Cancel", null).show()
    }

    // Tracking runs in a foreground service, so it keeps going with the screen off
    private fun startTracking() {
        try { lm.removeUpdates(this) } catch (e: Exception) { }
        locOn = false
        val i = Intent(this, TrackService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        Track.running = true
        if (Tracker.has) Track.add(Tracker.lat, Tracker.lon, Tracker.acc, 0f)
        trackBtn?.text = "STOP"
    }

    private fun stopTracking() {
        stopService(Intent(this, TrackService::class.java))
        Track.running = false
        trackBtn?.text = "START"
        startLoc()
    }

    @Suppress("MissingPermission")
    private fun startLoc() {
        if (locOn || Track.running || !hasPerm()) return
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
        trackBtn?.text = if (Track.running) "STOP" else "START"
        radarSync()
    }

    override fun onPause() {
        super.onPause(); sm.unregisterListener(this)
        if (!Track.running) { try { lm.removeUpdates(this) } catch (e: Exception) { }; locOn = false }
        hd.removeCallbacks(radarLoop)
        sp?.stop(radarStream)
    }

    override fun onDestroy() {
        super.onDestroy()
        hd.removeCallbacks(radarLoop)
        sp?.release(); sp = null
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

    override fun onLocationChanged(l: Location) { Track.onFix(l) }
    override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}
}
