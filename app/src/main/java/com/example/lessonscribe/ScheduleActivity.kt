package com.example.lessonscribe

import android.app.Activity
import android.os.Bundle
import android.webkit.WebView
import android.widget.Toast

class ScheduleActivity : Activity() {
    private var fetcher: Fetcher? = null
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val wv = WebView(this)
        setContentView(wv)
        fetcher = Fetcher(wv) { lessons, info ->
            if (lessons != null && lessons.length() > 0) {
                Store.savePlan(Store.today(), lessons)
                Toast.makeText(this, "Уроков: ${lessons.length()}\n$lessons", Toast.LENGTH_LONG).show()
                RecordService.start(this, "PLAN")
            } else Toast.makeText(this, "Не удалось: $info", Toast.LENGTH_LONG).show()
        }
        fetcher?.start()
    }
    override fun onDestroy() { fetcher?.destroy(); super.onDestroy() }
}
