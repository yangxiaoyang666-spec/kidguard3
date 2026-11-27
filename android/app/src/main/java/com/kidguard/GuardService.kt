package com.kidguard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.Locale
import java.util.concurrent.Executors

class GuardService : LifecycleService() {
    private val executor = Executors.newSingleThreadExecutor()
    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).build()
    )
    private var provider: ProcessCameraProvider? = null
    private var tts: TextToSpeech? = null
    private lateinit var wm: WindowManager

    private var lastTs = 0L
    private var locked = false
    private var closeSince = 0L
    private var farSince = 0L
    private var lastSeen = 0L
    private var snoozeUntil = 0L

    private var overlay: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var distView: TextView? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("guard", "KidGuard", NotificationManager.IMPORTANCE_LOW)
        )
        val n = NotificationCompat.Builder(this, "guard")
            .setContentTitle("KidGuard is protecting eyes")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29)
            ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        else startForeground(1, n)

        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts?.language = Locale.US }
        startCamera()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { analyze(it) }
                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val media = proxy.image
        if (now - lastTs < 200 || media == null) { proxy.close(); return }
        lastTs = now
        val rot = proxy.imageInfo.rotationDegrees
        val uprightW = if (rot == 90 || rot == 270) proxy.height else proxy.width
        detector.process(InputImage.fromMediaImage(media, rot))
            .addOnSuccessListener { onFaces(it, uprightW) }
            .addOnCompleteListener { proxy.close() }
    }

    private fun onFaces(faces: List<Face>, uprightW: Int) {
        val now = SystemClock.elapsedRealtime()
        val face = faces.maxByOrNull { it.boundingBox.width() }
        if (face == null) {
            closeSince = 0
            if (locked && now - lastSeen > 3000) unlock()
            return
        }
        val ratio = face.boundingBox.width().toFloat() / uprightW
        Cfg.sp(this).edit().putFloat("ratio", ratio)
            .putLong("ratioTs", System.currentTimeMillis()).apply()
        val dist = Cfg.k(this) / ratio
        val thr = Cfg.threshold(this)
        lastSeen = now
        distView?.text = "Current distance: ${dist.toInt()} cm   |   Safe: ${thr + 5}+ cm"

        if (dist < thr) {
            farSince = 0
            if (closeSince == 0L) closeSince = now
            if (!locked && now - closeSince >= 800 && now > snoozeUntil) lock()
        } else if (dist >= thr + 5) {
            closeSince = 0
            if (farSince == 0L) farSince = now
            if (locked && now - farSince >= 1000) unlock()
        } else {
            closeSince = 0; farSince = 0
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(8))
        }

    private fun lock() {
        if (locked) return
        locked = true
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F2101820"))
            isClickable = true
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        col.addView(tv("⚠ TOO CLOSE!", 34f, Color.parseColor("#FF5555"), true))
        col.addView(tv("You are too close to the screen!\nPlease move back to protect your eyes.", 20f, Color.WHITE))
        distView = tv("", 14f, Color.LTGRAY)
        col.addView(distView)

        val parentBtn = Button(this).apply { text = "Parent unlock" }
        val pw = EditText(this).apply {
            hint = "Parent password"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            visibility = View.GONE
        }
        val ok = Button(this).apply { text = "OK"; visibility = View.GONE }
        val err = tv("Wrong password", 14f, Color.parseColor("#FF5555")).apply { visibility = View.GONE }
        col.addView(parentBtn); col.addView(pw); col.addView(ok); col.addView(err)
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        val params = WindowManager.LayoutParams(
            -1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply { softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN }

        parentBtn.setOnClickListener {
            parentBtn.visibility = View.GONE
            pw.visibility = View.VISIBLE; ok.visibility = View.VISIBLE
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            wm.updateViewLayout(root, params)
            pw.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(pw, InputMethodManager.SHOW_IMPLICIT)
        }
        ok.setOnClickListener {
            if (Cfg.check(this, pw.text.toString())) {
                snoozeUntil = SystemClock.elapsedRealtime() + 10 * 60_000L  // 10 min
                unlock()
            } else {
                err.visibility = View.VISIBLE; pw.setText("")
            }
        }
        try {
            wm.addView(root, params)
            overlay = root; overlayParams = params
        } catch (e: Exception) {
            locked = false   // overlay permission missing
            return
        }
        tts?.speak("You are too close to the screen. Please move back.",
            TextToSpeech.QUEUE_FLUSH, null, "warn")
    }

    private fun unlock() {
        locked = false
        overlay?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        overlay = null; distView = null
    }

    override fun onDestroy() {
        unlock()
        provider?.unbindAll()
        detector.close()
        tts?.shutdown()
        executor.shutdown()
        super.onDestroy()
    }
}
