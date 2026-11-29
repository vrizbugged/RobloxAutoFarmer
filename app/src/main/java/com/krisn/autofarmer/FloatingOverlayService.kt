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
import android.widget.*
import kotlinx.coroutines.*
import java.util.Locale

class FloatingOverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var controlBar: LinearLayout
    private lateinit var tuningContainer: ScrollView
    private lateinit var debugView: DebugOverlayView
    private lateinit var statusText: TextView

    private val markers = mutableMapOf<String, View>()
    private val markerParams = mutableMapOf<String, WindowManager.LayoutParams>()
    private var targetsVisible = true
    private var hudEnabled = true
    private var tuningVisible = false
    private var isRunning = false
    private var livePreviewJob: Job? = null
    private var loopJob: Job? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenW = 0
    private var screenH = 0
    private var detector: OnnxDetector? = null

    // Timing & Movement Settings
    private var breakHoldMs = 1100L
    private var postBreakDelayMs = 350L
    private var scanAttempts = 3
    private var walkMs = 600L
    private var returnWalkAdjustMs = 0L
    private var stickDragPx = 220f
    private var tapDelayMs = 140L

    // AI Threshold & Filter Settings
    private var gemsConf = 0.20f
    private var seedConf = 0.12f
    private var blockConf = 0.22f
    private var playerConf = 0.25f
    private var dropBlockSizeRatio = 0.72f
    private var zoneHalfWidthPx = 450f
    private var collectGems = true
    private var collectSeeds = true
    private var collectDropBlocks = true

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

        loadSettings()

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
            try {
                detector = OnnxDetector(this)
            } catch (e: Exception) {
                Toast.makeText(this, "Model error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } else {
            detector?.reloadModelAndClasses()
        }

        if (!::controlBar.isInitialized) {
            createOverlayUI()
        }
        return START_NOT_STICKY
    }

    private fun currentDetectorConfig() = DetectorConfig(
        gemsConf = gemsConf,
        seedConf = seedConf,
        blockConf = blockConf,
        playerConf = playerConf,
        dropBlockSizeRatio = dropBlockSizeRatio,
        collectGems = collectGems,
        collectSeeds = collectSeeds,
        collectDropBlocks = collectDropBlocks,
        zoneHalfWidthPx = zoneHalfWidthPx
    )

    private fun loadSettings() {
        val p = getSharedPreferences("dev_cfg", Context.MODE_PRIVATE)
        breakHoldMs = p.getLong("breakHoldMs", 1100L)
        postBreakDelayMs = p.getLong("postBreakDelayMs", 350L)
        scanAttempts = p.getInt("scanAttempts", 3)
        walkMs = p.getLong("walkMs", 600L)
        returnWalkAdjustMs = p.getLong("returnWalkAdjustMs", 0L)
        stickDragPx = p.getFloat("stickDragPx", 220f)
        tapDelayMs = p.getLong("tapDelayMs", 140L)

        gemsConf = p.getFloat("gemsConf", 0.20f)
        seedConf = p.getFloat("seedConf", 0.12f)
        blockConf = p.getFloat("blockConf", 0.22f)
        playerConf = p.getFloat("playerConf", 0.25f)
        dropBlockSizeRatio = p.getFloat("dropBlockSizeRatio", 0.72f)
        zoneHalfWidthPx = p.getFloat("zoneHalfWidthPx", 450f)
        collectGems = p.getBoolean("collectGems", true)
        collectSeeds = p.getBoolean("collectSeeds", true)
        collectDropBlocks = p.getBoolean("collectDropBlocks", true)
    }

    private fun saveSettings() {
        getSharedPreferences("dev_cfg", Context.MODE_PRIVATE).edit()
            .putLong("breakHoldMs", breakHoldMs)
            .putLong("postBreakDelayMs", postBreakDelayMs)
            .putInt("scanAttempts", scanAttempts)
            .putLong("walkMs", walkMs)
            .putLong("returnWalkAdjustMs", returnWalkAdjustMs)
            .putFloat("stickDragPx", stickDragPx)
            .putLong("tapDelayMs", tapDelayMs)
            .putFloat("gemsConf", gemsConf)
            .putFloat("seedConf", seedConf)
            .putFloat("blockConf", blockConf)
            .putFloat("playerConf", playerConf)
            .putFloat("dropBlockSizeRatio", dropBlockSizeRatio)
            .putFloat("zoneHalfWidthPx", zoneHalfWidthPx)
            .putBoolean("collectGems", collectGems)
            .putBoolean("collectSeeds", collectSeeds)
            .putBoolean("collectDropBlocks", collectDropBlocks)
            .apply()
    }

    private fun startForegroundNotif() {
        val channelId = "visual_helper_channel"
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(channelId, "Visual Helper", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
        val notif = Notification.Builder(this, channelId)
            .setContentTitle("Visual Helper Dev Studio")
            .setContentText("Overlay active")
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
        val cropped = Bitmap.createBitmap(bmp, 0, 0, screenW, screenH)
        if (cropped != bmp) bmp.recycle()
        return cropped
    }

    private fun updateStatus(msg: String) {
        if (::statusText.isInitialized) {
            statusText.post { statusText.text = msg }
        }
    }

    private fun runSingleDiagnosticScan() {
        CoroutineScope(Dispatchers.Default).launch {
            val f = captureFrame()
            if (f != null && detector != null) {
                val defaultRef = (centerOf("SPOT_1").first + centerOf("SPOT_2").first) / 2f
                val res = detector!!.detect(f, currentDetectorConfig(), defaultRef)
                f.recycle()
                val refX = res.playerX ?: defaultRef
                debugView.updateDetections(res.allBoxes, refX, zoneHalfWidthPx)
                updateStatus("Drops:${res.drops.size} (${res.inferenceMs}ms)")
            } else {
                updateStatus("No frame/model")
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayUI() {
        val prefs = getSharedPreferences("spots", Context.MODE_PRIVATE)
        val overlayType = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        // 0. Full-screen AI Bounding Box & Zone HUD
        debugView = DebugOverlayView(this)
        val hudLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(debugView, hudLp)

        // 1. Draggable target spots
        spotKeys.forEachIndexed { idx, (key, label) ->
            val tv = TextView(this).apply {
                text = label
                textSize = 11f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setBackgroundColor(Color.argb(195, 220, 45, 45))
            }
            val sizePx = (44 * resources.displayMetrics.density).toInt()
            val lp = WindowManager.LayoutParams(
                sizePx, sizePx, overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = prefs.getInt("${key}_X", 220 + idx * 120)
                y = prefs.getInt("${key}_Y", 280)
            }

            var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f
            tv.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> { initX = lp.x; initY = lp.y; touchX = ev.rawX; touchY = ev.rawY; true }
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

        // 2. Scrollable Developer Tuning Drawer
        val tuningList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 14, 20, 14)
        }

        fun addSectionHeader(title: String) {
            tuningList.addView(TextView(this).apply {
                text = title
                setTextColor(Color.CYAN)
                textSize = 12f
                setPadding(0, 10, 0, 4)
            })
        }

        fun addStepperRow(title: String, initialText: () -> String, onStep: (Int) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 2, 0, 2)
            }
            val lbl = TextView(this).apply {
                text = "$title: ${initialText()}"
                setTextColor(Color.WHITE)
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnMinus = Button(this).apply {
                text = "-"
                textSize = 12f
                setPadding(12, 2, 12, 2)
                setOnClickListener {
                    onStep(-1)
                    saveSettings()
                    lbl.text = "$title: ${initialText()}"
                    if (!isRunning) runSingleDiagnosticScan()
                }
            }
            val btnPlus = Button(this).apply {
                text = "+"
                textSize = 12f
                setPadding(12, 2, 12, 2)
                setOnClickListener {
                    onStep(1)
                    saveSettings()
                    lbl.text = "$title: ${initialText()}"
                    if (!isRunning) runSingleDiagnosticScan()
                }
            }
            row.addView(lbl)
            row.addView(btnMinus)
            row.addView(btnPlus)
            tuningList.addView(row)
        }

        fun addToggleCheck(label: String, initial: Boolean, onChanged: (Boolean) -> Unit) {
            val cb = CheckBox(this).apply {
                text = label
                isChecked = initial
                setTextColor(Color.WHITE)
                textSize = 11f
                setOnCheckedChangeListener { _, checked ->
                    onChanged(checked)
                    saveSettings()
                    if (!isRunning) runSingleDiagnosticScan()
                }
            }
            tuningList.addView(cb)
        }

        // Model info header
        tuningList.addView(TextView(this).apply {
            text = "Model: ${detector?.modelSourceName ?: "None"}"
            setTextColor(Color.GREEN)
            textSize = 11f
        })

        addSectionHeader("— AI THRESHOLDS & FILTERS —")
        addStepperRow("Gems Conf", { String.format(Locale.US, "%.2f", gemsConf) }) { d ->
            gemsConf = (gemsConf + d * 0.03f).coerceIn(0.05f, 0.85f)
        }
        addStepperRow("Seed Conf", { String.format(Locale.US, "%.2f", seedConf) }) { d ->
            seedConf = (seedConf + d * 0.02f).coerceIn(0.04f, 0.85f)
        }
        addStepperRow("Block Conf", { String.format(Locale.US, "%.2f", blockConf) }) { d ->
            blockConf = (blockConf + d * 0.03f).coerceIn(0.05f, 0.85f)
        }
        addStepperRow("Drop-Blk Max Size", { "${(dropBlockSizeRatio * 100).toInt()}%" }) { d ->
            dropBlockSizeRatio = (dropBlockSizeRatio + d * 0.05f).coerceIn(0.35f, 1.00f)
        }
        addStepperRow("Zone Half-Width", { "${zoneHalfWidthPx.toInt()}px" }) { d ->
            zoneHalfWidthPx = (zoneHalfWidthPx + d * 40f).coerceIn(100f, 1200f)
        }

        addToggleCheck("Collect Gems", collectGems) { collectGems = it }
        addToggleCheck("Collect Seeds", collectSeeds) { collectSeeds = it }
        addToggleCheck("Collect Dropped Blocks", collectDropBlocks) { collectDropBlocks = it }

        addSectionHeader("— TIMING & JOYSTICK —")
        addStepperRow("Break Hold", { "${breakHoldMs}ms" }) { d ->
            breakHoldMs = (breakHoldMs + d * 100L).coerceIn(300L, 3000L)
        }
        addStepperRow("Wait After Break", { "${postBreakDelayMs}ms" }) { d ->
            postBreakDelayMs = (postBreakDelayMs + d * 50L).coerceIn(50L, 1200L)
        }
        addStepperRow("Scan Retries", { "${scanAttempts}x" }) { d ->
            scanAttempts = (scanAttempts + d).coerceIn(1, 6)
        }
        addStepperRow("Walk Time", { "${walkMs}ms" }) { d ->
            walkMs = (walkMs + d * 50L).coerceIn(150L, 1800L)
        }
        addStepperRow("Return Offset", { "${returnWalkAdjustMs}ms" }) { d ->
            returnWalkAdjustMs = (returnWalkAdjustMs + d * 25L).coerceIn(-300L, 300L)
        }
        addStepperRow("Stick Drag", { "${stickDragPx.toInt()}px" }) { d ->
            stickDragPx = (stickDragPx + d * 20f).coerceIn(60f, 380f)
        }
        addStepperRow("Tap Delay", { "${tapDelayMs}ms" }) { d ->
            tapDelayMs = (tapDelayMs + d * 20L).coerceIn(60L, 400L)
        }

        val btnScanNow = Button(this).apply {
            text = "Scan Screen Once"
            setOnClickListener { runSingleDiagnosticScan() }
        }
        val btnLivePreview = Button(this).apply {
            text = "Live AI Preview: OFF"
            setOnClickListener {
                if (livePreviewJob?.isActive == true) {
                    livePreviewJob?.cancel()
                    text = "Live AI Preview: OFF"
                    debugView.clear()
                } else if (!isRunning) {
                    text = "Live AI Preview: ON"
                    livePreviewJob = CoroutineScope(Dispatchers.Default).launch {
                        while (isActive && !isRunning) {
                            runSingleDiagnosticScan()
                            delay(250)
                        }
                    }
                }
            }
        }
        tuningList.addView(btnScanNow)
        tuningList.addView(btnLivePreview)

        tuningContainer = ScrollView(this).apply {
            setBackgroundColor(Color.argb(235, 16, 18, 26))
            visibility = View.GONE
            addView(tuningList)
        }

        val panelLp = WindowManager.LayoutParams(
            (330 * resources.displayMetrics.density).toInt(),
            (screenH * 0.72f).toInt(),
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 20
            y = 110
        }
        wm.addView(tuningContainer, panelLp)

        // 3. Top Floating Control Bar
        controlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(225, 20, 20, 26))
            setPadding(10, 4, 10, 4)
        }

        val btnStart = Button(this).apply { text = "Start" }
        val btnSpots = Button(this).apply { text = "Spots" }
        val btnHud = Button(this).apply { text = "HUD:ON" }
        val btnTune = Button(this).apply { text = "Tune" }
        val btnClose = Button(this).apply { text = "X" }

        statusText = TextView(this).apply {
            text = if (detector == null) "NO MODEL" else "Ready"
            setTextColor(Color.GREEN)
            textSize = 11f
            setPadding(10, 0, 6, 0)
        }

        btnStart.setOnClickListener {
            if (!isRunning) {
                if (AutoTouchService.instance == null) {
                    Toast.makeText(this, "Enable Visual Touch Helper in Accessibility!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                livePreviewJob?.cancel()
                btnLivePreview.text = "Live AI Preview: OFF"
                isRunning = true
                btnStart.text = "Stop"
                setTargetsVisibility(false)
                tuningVisible = false
                tuningContainer.visibility = View.GONE
                startFarmLoop()
            } else {
                isRunning = false
                btnStart.text = "Start"
                updateStatus("Stopped")
                debugView.clear()
                loopJob?.cancel()
            }
        }

        btnSpots.setOnClickListener { setTargetsVisibility(!targetsVisible) }

        btnHud.setOnClickListener {
            hudEnabled = !hudEnabled
            debugView.visibility = if (hudEnabled) View.VISIBLE else View.GONE
            btnHud.text = if (hudEnabled) "HUD:ON" else "HUD:OFF"
        }

        btnTune.setOnClickListener {
            tuningVisible = !tuningVisible
            tuningContainer.visibility = if (tuningVisible) View.VISIBLE else View.GONE
        }

        btnClose.setOnClickListener { stopSelf() }

        controlBar.addView(btnStart)
        controlBar.addView(btnSpots)
        controlBar.addView(btnHud)
        controlBar.addView(btnTune)
        controlBar.addView(btnClose)
        controlBar.addView(statusText)

        val barLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 20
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
                val defaultRef = (s1x + s2x) / 2f

                // 1. Place blocks
                updateStatus("Placing...")
                touch.tap(plx, ply); delay(tapDelayMs)
                touch.tap(s1x, s1y); delay(tapDelayMs)
                touch.tap(s2x, s2y); delay(tapDelayMs)

                // 2. Break blocks
                updateStatus("Breaking...")
                touch.tap(pux, puy); delay(tapDelayMs)
                touch.hold(s1x, s1y, breakHoldMs); delay(100)
                touch.hold(s2x, s2y, breakHoldMs); delay(postBreakDelayMs)

                // 3. Multi-frame AI scan
                var foundDrops = emptyList<DetectedBox>()
                var detectedPlayerX: Float? = null
                var lastInferMs = 0L

                if (detector != null) {
                    val cfg = currentDetectorConfig()
                    for (attempt in 1..scanAttempts) {
                        val frame = captureFrame()
                        if (frame != null) {
                            val res = detector!!.detect(frame, cfg, detectedPlayerX ?: defaultRef)
                            frame.recycle()
                            lastInferMs = res.inferenceMs
                            if (res.playerX != null) detectedPlayerX = res.playerX
                            val refX = detectedPlayerX ?: defaultRef
                            if (hudEnabled) {
                                debugView.updateDetections(res.allBoxes, refX, zoneHalfWidthPx)
                            }
                            if (res.drops.isNotEmpty()) {
                                foundDrops = res.drops
                                break
                            }
                        }
                        delay(150)
                    }
                }

                val refX = detectedPlayerX ?: defaultRef
                updateStatus("D:${foundDrops.size} (${lastInferMs}ms)")

                if (foundDrops.isNotEmpty()) {
                    val hasLeft = foundDrops.any { it.cx < refX - 10f }
                    val hasRight = foundDrops.any { it.cx > refX + 10f }
                    val returnMs = (walkMs + returnWalkAdjustMs).coerceAtLeast(100L)

                    if (hasLeft) {
                        updateStatus("Walk L/R")
                        touch.swipe(stx, sty, stx - stickDragPx, sty, walkMs); delay(80)
                        touch.swipe(stx, sty, stx + stickDragPx, sty, returnMs); delay(80)
                    }
                    if (hasRight) {
                        updateStatus("Walk R/L")
                        touch.swipe(stx, sty, stx + stickDragPx, sty, walkMs); delay(80)
                        touch.swipe(stx, sty, stx - stickDragPx, sty, returnMs); delay(80)
                    }
                }
                delay(100)
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        livePreviewJob?.cancel()
        loopJob?.cancel()
        if (::controlBar.isInitialized) wm.removeView(controlBar)
        if (::tuningContainer.isInitialized) wm.removeView(tuningContainer)
        if (::debugView.isInitialized) wm.removeView(debugView)
        markers.values.forEach { wm.removeView(it) }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        detector?.close()
        super.onDestroy()
    }
}
