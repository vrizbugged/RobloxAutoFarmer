package com.krisn.autofarmer

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val svc = Intent(this, FloatingOverlayService::class.java).apply {
                putExtra("RESULT_CODE", res.resultCode)
                putExtra("DATA", res.data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
            Toast.makeText(this, "Floating overlay launched! Open Roblox now.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Visual Auto Farmer Setup"
            textSize = 22f
            setPadding(0, 0, 0, 32)
        }

        val btnOverlay = Button(this).apply {
            text = "1. Grant Draw Over Apps"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }

        val btnAccess = Button(this).apply {
            text = "2. Enable Touch Accessibility"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnLaunch = Button(this).apply {
            text = "3. Launch Floating Overlay"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Complete Step 1 first!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (AutoTouchService.instance == null) {
                    Toast.makeText(this@MainActivity, "Enable 'Visual Touch Helper' in Step 2 first!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                captureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }

        layout.addView(title)
        layout.addView(btnOverlay)
        layout.addView(btnAccess)
        layout.addView(btnLaunch)
        setContentView(layout)
    }
}
