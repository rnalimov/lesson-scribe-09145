package com.example.lessonscribe

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

object Online {
    fun isAvailable(): Boolean {
        val ctx = Store.app
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val n = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(n) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } else {
                @Suppress("DEPRECATION")
                val inf = cm.activeNetworkInfo
                @Suppress("DEPRECATION")
                inf != null && inf.isConnectedOrConnecting
            }
        } catch (e: Throwable) {
            false
        }
    }
}
