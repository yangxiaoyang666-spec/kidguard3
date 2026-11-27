package com.kidguard

import android.content.Context
import java.security.MessageDigest

object Cfg {
    fun sp(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    private fun hash(pw: String) = MessageDigest.getInstance("SHA-256")
        .digest(("kidguard:$pw").toByteArray()).joinToString("") { "%02x".format(it) }

    fun hasPw(c: Context) = sp(c).contains("pw")
    fun setPw(c: Context, pw: String) = sp(c).edit().putString("pw", hash(pw)).apply()
    fun check(c: Context, pw: String) = sp(c).getString("pw", null) == hash(pw)
    fun threshold(c: Context) = sp(c).getInt("threshold", 30)
    fun k(c: Context) = sp(c).getFloat("k", 10f)   // distance(cm) = k / (face width / image width)
}
