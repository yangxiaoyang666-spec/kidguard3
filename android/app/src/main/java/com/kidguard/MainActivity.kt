package com.kidguard

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat

class MainActivity : Activity() {

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(80), dp(24), dp(24))
        }
        root.addView(TextView(this).apply {
            text = "KidGuard"; textSize = 30f; gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "Locks the screen when your child is too close.\nThe camera image never leaves the device."
            gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(32))
        })
        root.addView(Button(this).apply {
            text = "Start protection"; setOnClickListener { startGuard() }
        })
        root.addView(Button(this).apply {
            text = "Parent settings"
            setOnClickListener {
                if (!Cfg.hasPw(this@MainActivity)) setPasswordDialog { showSettings() }
                else askPw("Parent password") { showSettings() }
            }
        })
        setContentView(root)
    }

    private fun startGuard() {
        if (!Cfg.hasPw(this)) { setPasswordDialog { startGuard() }; return }
        if (!Settings.canDrawOverlays(this)) {
            toast("Please allow \"Display over other apps\" for KidGuard")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")))
            return
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA,
                Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, GuardService::class.java))
        toast("Protection started")
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            startGuard()
    }

    private fun pwField(hint: String) = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun askPw(title: String, onOk: () -> Unit) {
        val et = pwField("Password")
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ ->
                if (Cfg.check(this, et.text.toString())) onOk() else toast("Wrong password")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun setPasswordDialog(done: () -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val a = pwField("New parent password (min 4 chars)")
        val b = pwField("Repeat password")
        box.addView(a); box.addView(b)
        AlertDialog.Builder(this).setTitle("Set parent password").setView(box)
            .setCancelable(false)
            .setPositiveButton("Save") { _, _ ->
                val p = a.text.toString()
                if (p.length >= 4 && p == b.text.toString()) { Cfg.setPw(this, p); done() }
                else { toast("Invalid or mismatched password"); setPasswordDialog(done) }
            }.show()
    }

    private fun showSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val thr = EditText(this).apply {
            hint = "Minimum safe distance (cm)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(Cfg.threshold(this@MainActivity).toString())
        }
        val calCm = EditText(this).apply {
            hint = "Calibrate: child sits at (cm)"
            inputType = InputType.TYPE_CLASS_NUMBER; setText("40")
        }
        val calBtn = Button(this).apply {
            text = "Calibrate now (protection must be running)"
            setOnClickListener {
                val sp = Cfg.sp(this@MainActivity)
                val fresh = System.currentTimeMillis() - sp.getLong("ratioTs", 0) < 2000
                val d = calCm.text.toString().toFloatOrNull()
                if (!fresh || d == null) toast("No face detected. Start protection and face the camera.")
                else { sp.edit().putFloat("k", sp.getFloat("ratio", 0f) * d).apply(); toast("Calibrated") }
            }
        }
        val newPw = pwField("New password (leave empty to keep)")
        box.addView(thr); box.addView(calCm); box.addView(calBtn); box.addView(newPw)
        AlertDialog.Builder(this).setTitle("Parent settings").setView(box)
            .setPositiveButton("Save") { _, _ ->
                thr.text.toString().toIntOrNull()?.let {
                    Cfg.sp(this).edit().putInt("threshold", it.coerceIn(15, 150)).apply()
                }
                if (newPw.text.length >= 4) Cfg.setPw(this, newPw.text.toString())
                toast("Saved")
            }
            .setNegativeButton("Stop protection") { _, _ ->
                stopService(Intent(this, GuardService::class.java)); toast("Protection stopped")
            }
            .setNeutralButton("Close", null).show()
    }
}
