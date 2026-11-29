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
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var modelStatusTv: TextView

    private val pickModelLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val dest = File(filesDir, "custom_best.onnx")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                refreshModelStatus()
                Toast.makeText(this, "Imported new ONNX model (${dest.length() / 1024} KB)!", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Failed to import ONNX: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val pickClassesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                val parsed = parseClassesFromYamlOrTxt(text)
                if (parsed.isNotEmpty()) {
                    File(filesDir, "custom_classes.txt").writeText(parsed.joinToString("\n"))
                    refreshModelStatus()
                    Toast.makeText(this, "Loaded ${parsed.size} classes: ${parsed.joinToString()}", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "No class names found in file.", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Failed to read classes: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val svc = Intent(this, FloatingOverlayService::class.java).apply {
                putExtra("RESULT_CODE", res.resultCode)
                putExtra("DATA", res.data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
            Toast.makeText(this, "Floating Dev HUD launched! Open Roblox now.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 56, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Visual Auto Farmer — Dev Studio"
            textSize = 21f
            setPadding(0, 0, 0, 16)
        }

        modelStatusTv = TextView(this).apply {
            textSize = 13f
            setPadding(0, 0, 0, 24)
        }
        refreshModelStatus()

        val btnUploadOnnx = Button(this).apply {
            text = "Upload Retrained best.onnx"
            setOnClickListener { pickModelLauncher.launch(arrayOf("*/*")) }
        }

        val btnUploadClasses = Button(this).apply {
            text = "Upload data.yaml or classes.txt (Optional)"
            setOnClickListener { pickClassesLauncher.launch(arrayOf("*/*")) }
        }

        val btnResetModel = Button(this).apply {
            text = "Reset to Built-in Model"
            setOnClickListener {
                File(filesDir, "custom_best.onnx").delete()
                File(filesDir, "custom_classes.txt").delete()
                refreshModelStatus()
                Toast.makeText(this@MainActivity, "Restored built-in model", Toast.LENGTH_SHORT).show()
            }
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
            text = "3. Launch Floating Dev HUD"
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
        layout.addView(modelStatusTv)
        layout.addView(btnUploadOnnx)
        layout.addView(btnUploadClasses)
        layout.addView(btnResetModel)
        layout.addView(btnOverlay)
        layout.addView(btnAccess)
        layout.addView(btnLaunch)
        setContentView(layout)
    }

    private fun refreshModelStatus() {
        val customModel = File(filesDir, "custom_best.onnx")
        val customClasses = File(filesDir, "custom_classes.txt")
        val mText = if (customModel.exists()) "Active Model: Custom (${customModel.length() / 1024} KB)" else "Active Model: Built-in best.onnx"
        val cText = if (customClasses.exists()) "Classes: ${customClasses.readLines().joinToString()}" else "Classes: Default 5-class Roboflow"
        modelStatusTv.text = "$mText\n$cText"
    }

    private fun parseClassesFromYamlOrTxt(raw: String): List<String> {
        // Supports Roboflow YOLOv8 data.yaml ("names: ['a', 'b']" or YAML list) or plain classes.txt
        val bracketMatch = Regex("""names\s*:\s*\[([^\]]+)\]""").find(raw)
        if (bracketMatch != null) {
            return bracketMatch.groupValues[1]
                .split(",")
                .map { it.trim().trim('\'', '"') }
                .filter { it.isNotEmpty() }
        }
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val namesIdx = lines.indexOfFirst { it.startsWith("names:") }
        if (namesIdx != -1) {
            return lines.drop(namesIdx + 1)
                .takeWhile { it.startsWith("-") || it.matches(Regex("""^\d+\s*:.*""")) }
                .map { it.removePrefix("-").replace(Regex("""^\d+\s*:"""), "").trim().trim('\'', '"') }
                .filter { it.isNotEmpty() }
        }
        return lines
    }
}
