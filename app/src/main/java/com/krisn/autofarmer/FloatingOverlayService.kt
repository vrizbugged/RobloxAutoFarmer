package com.krisn.autofarmer

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.*

class FloatingOverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var controlBar: LinearLayout
    private val markers = mutableMapOf<String, View>()
    private val markerParams = mutableMapOf<String, WindowManager.LayoutParams>()
    private var targetsVisible = true
    private var isRunning = false
    private var loopJob: Job? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenW = 0
    private var screenH = 0
    private var detector: OnnxDetector? = null

    private val spotKeys = listOf(
        "SPOT_1" to "S1",
        "SPOT_2" to "S2",
        "STICK_CENTER" to "STICK",
        "PLACE_SLOT" to "BLK",
        "PUNCH_SLOT" to "HIT"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotif()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        val metrics = resources.displayMetrics
        screenW = maxOf(metrics.widthPixels, metrics.heightPixels)
        screenH = minOf(metrics.widthPixels, metrics.heightPixels)

        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA")
        }

        if (resultCode == Activity.RESULT_OK && data != null && mediaProjection == null) {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, data)
            setupVirtualDisplay(metrics.densityDpi)
        }

        if (detector == null) {
            detector = OnnxDetector(this)
        }

        if (!::controlBar.isInitialized) {
            createOverlayUI()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNotif() {
        val channelId = "visual_helper_channel"
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(channelId, "Visual Helper", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
        val notif = Notification.Builder(this, channelId)
            .setContentTitle("Visual Helper Active")
            .setContentText("Drag targets onto buttons and tap Start")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        startForeground(101, notif)
    }

    private fun setupVirtualDisplay(dpi: Int) {
        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "HelperCapture", screenW, screenH, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )
    }

    private fun captureFrame(): Bitmap? {
        val image = imageReader?.acquireLatestImage() ?: return null
        val planes = image.planes
        val buffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val rowPadding = rowStride - pixelStride * screenW
        val bmp = Bitmap.createBitmap(screenW + rowPadding / pixelStride, screenH, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buffer)
        image.close()
        return Bitmap.createBitmap(bmp, 0, 0, screenW, screenH)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayUI() {
        val prefs = getSharedPreferences("spots", Context.MODE_PRIVATE)
        val overlayType = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        // Create 5 draggable target circles
        spotKeys.forEachIndexed { idx, (key, label) ->
            val tv = TextView(this).apply {
                text = label
                textSize = 11f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setBackgroundColor(Color.argb(190, 220, 45, 45))
            }
            val sizePx = (44 * resources.displayMetrics.density).toInt()
            val lp = WindowManager.LayoutParams(
                sizePx, sizePx, overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = prefs.getInt("${key}_X", 250 + idx * 130)
                y = prefs.getInt("${key}_Y", 300)
            }

            var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f
            tv.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = lp.x; initY = lp.y; touchX = ev.rawX; touchY = ev.rawY; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.x = initX + (ev.rawX - touchX).toInt()
                        lp.y = initY + (ev.rawY - touchY).toInt()
                        wm.updateViewLayout(tv, lp)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        prefs.edit().putInt("${key}_X", lp.x).putInt("${key}_Y", lp.y).apply()
                        true
                    }
                    else -> false
                }
            }
            wm.addView(tv, lp)
            markers[key] = tv
            markerParams[key] = lp
        }

        // Floating Start/Stop Control Pill
        controlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.argb(215, 25, 25, 30))
            setPadding(12, 8, 12, 8)
        }

        val btnStart = Button(this).apply { text = "Start" }
        val btnToggle = Button(this).apply { text = "Hide Spots" }
        val btnClose = Button(this).apply { text = "X" }

        btnStart.setOnClickListener {
            if (!isRunning) {
                if (AutoTouchService.instance == null) {
                    Toast.makeText(this, "Enable Visual Touch Helper in Accessibility first!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                isRunning = true
                btnStart.text = "Stop"
                setTargetsVisibility(false)
                btnToggle.text = "Show Spots"
                startFarmLoop()
            } else {
                isRunning = false
                btnStart.text = "Start"
                loopJob?.cancel()
            }
        }

        btnToggle.setOnClickListener {
            targetsVisible = !targetsVisible
            setTargetsVisibility(targetsVisible)
            btnToggle.text = if (targetsVisible) "Hide Spots" else "Show Spots"
        }

        btnClose.setOnClickListener {
            stopSelf()
        }

        controlBar.addView(btnStart)
        controlBar.addView(btnToggle)
        controlBar.addView(btnClose)

        val barLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 40
        }

        var bInitX = 0; var bInitY = 0; var bTouchX = 0f; var bTouchY = 0f
        controlBar.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { bInitX = barLp.x; bInitY = barLp.y; bTouchX = ev.rawX; bTouchY = ev.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    barLp.x = bInitX + (ev.rawX - bTouchX).toInt()
                    barLp.y = bInitY + (ev.rawY - bTouchY).toInt()
                    wm.updateViewLayout(controlBar, barLp)
                    true
                }
                else -> false
            }
        }
        wm.addView(controlBar, barLp)
    }

    private fun setTargetsVisibility(visible: Boolean) {
        targetsVisible = visible
        markers.values.forEach { it.visibility = if (visible) View.VISIBLE else View.GONE }
    }

    private fun centerOf(key: String): Pair<Float, Float> {
        val lp = markerParams[key]!!
        val half = (22 * resources.displayMetrics.density)
        return (lp.x + half) to (lp.y + half)
    }

    private fun startFarmLoop() {
        loopJob = CoroutineScope(Dispatchers.Default).launch {
            while (isActive && isRunning) {
                val touch = AutoTouchService.instance ?: break
                val (s1x, s1y) = centerOf("SPOT_1")
                val (s2x, s2y) = centerOf("SPOT_2")
                val (stx, sty) = centerOf("STICK_CENTER")
                val (plx, ply) = centerOf("PLACE_SLOT")
                val (pux, puy) = centerOf("PUNCH_SLOT")

                // 1. Place blocks
                touch.tap(plx, ply); delay(120)
                touch.tap(s1x, s1y); delay(150)
                touch.tap(s2x, s2y); delay(150)

                // 2. Break blocks
                touch.tap(pux, puy); delay(120)
                touch.hold(s1x, s1y, 900L); delay(100)
                touch.hold(s2x, s2y, 900L); delay(250)

                // 3. Detect & collect drops
                val frame = captureFrame()
                if (frame != null && detector != null) {
                    val res = detector!!.detect(frame, s1x, s2x)
                    frame.recycle()
                    val refX = res.playerX ?: ((s1x + s2x) / 2f)
                    if (res.drops.isNotEmpty()) {
                        val hasLeft = res.drops.any { it.first < refX - 15f }
                        val hasRight = res.drops.any { it.first > refX + 15f }
                        if (hasLeft) {
                            touch.swipe(stx, sty, stx - 140f, sty, 450L); delay(80)
                            touch.swipe(stx, sty, stx + 140f, sty, 450L); delay(80)
                        }
                        if (hasRight) {
                            touch.swipe(stx, sty, stx + 140f, sty, 450L); delay(80)
                            touch.swipe(stx, sty, stx - 140f, sty, 450L); delay(80)
                        }
                    }
                }
                delay(120)
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        loopJob?.cancel()
        if (::controlBar.isInitialized) wm.removeView(controlBar)
        markers.values.forEach { wm.removeView(it) }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        detector?.close()
        super.onDestroy()
    }
}
