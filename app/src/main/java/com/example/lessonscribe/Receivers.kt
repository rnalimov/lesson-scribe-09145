package com.example.lessonscribe
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED) {
            RecordService.start(c, "BOOT")
            try { c.startForegroundService(Intent(c, MaxService::class.java)) } catch (e: Exception) {}
        }
    }
}
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { RecordService.start(c, "START", i.getIntExtra("idx", 0)) }
}
