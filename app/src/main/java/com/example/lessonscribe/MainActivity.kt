package com.example.lessonscribe

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.webkit.WebView
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var statusTv: TextView
    private lateinit var chatRow: LinearLayout
    private lateinit var ctxSpinner: Spinner
    private lateinit var editQ: EditText
    private lateinit var sendBtn: Button
    private lateinit var tabBtns: List<Button>
    private var tab = 0
    private var busy = false

    private val recv = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            runOnUiThread { statusTv.text = RecordService.status; if (tab != 2) showTab(tab) }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 1)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0d1117")) }
        statusTv = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#8b949e")); setPadding(20, 14, 20, 4) }
        root.addView(statusTv)

        fun ib(t: String, f: () -> Unit) = Button(this).apply {
            text = t; textSize = 13f; setOnClickListener { f() }
            setBackgroundColor(Color.parseColor("#21262d")); setTextColor(Color.parseColor("#e6edf3"))
        }
        fun mkRow(vararg items: Pair<String, () -> Unit>): LinearLayout {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(8, 0, 8, 2) }
            for ((t, f) in items) r.addView(ib(t, f), LinearLayout.LayoutParams(0, -2, 1f))
            return r
        }
        root.addView(mkRow(
            "▶" to { RecordService.start(this, "BOOT") },
            "⏹" to { RecordService.start(this, "STOP") },
            "🗓" to { startActivity(Intent(this, ScheduleActivity::class.java)) },
            "👥" to { startActivity(Intent(this, TeachersActivity::class.java)) }
        ))
        root.addView(mkRow(
            "💬" to { startActivity(Intent(this, MaxActivity::class.java)) },
            "🧹" to { Store.clearChat(); if (tab == 2) { load(Store.htmlChat(busy)); scrollChat() } },
            "🔑" to { settingsDialog() },
            "🔋" to { battery() }
        ))
        if (Store.debug) root.addView(mkRow(
            "⏺ 40м" to { RecordService.start(this, "FORCE_START", 40) },
            "⏹ force" to { RecordService.start(this, "FORCE_STOP") }
        ))

        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(12, 4, 12, 4) }
        tabBtns = listOf(
            Button(this).apply { text = "Сегодня"; setOnClickListener { showTab(0) } },
            Button(this).apply { text = "Дни"; setOnClickListener { showTab(1) } },
            Button(this).apply { text = "Чат"; setOnClickListener { showTab(2) } })
        for (b2 in tabBtns) { b2.textSize = 13f; tabs.addView(b2, LinearLayout.LayoutParams(0, -2, 1f)) }
        root.addView(tabs)

        ctxSpinner = Spinner(this)
        root.addView(ctxSpinner, LinearLayout.LayoutParams(-1, -2).apply { setMargins(16, 0, 16, 4) })

        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#0d1117"))
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))

        chatRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(12, 6, 12, 10) }
        editQ = EditText(this).apply { hint = "Спроси про уроки…"; setTextColor(Color.parseColor("#e6edf3")); setHintTextColor(Color.parseColor("#8b949e")) }
        sendBtn = Button(this).apply { text = "➤"; setOnClickListener { send() } }
        chatRow.addView(editQ, LinearLayout.LayoutParams(0, -2, 1f))
        chatRow.addView(sendBtn)
        root.addView(chatRow)

        setContentView(root)
        val f = IntentFilter(RecordService.UPD)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(recv, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(recv, f)
        showTab(0)
    }

    override fun onResume() { super.onResume(); statusTv.text = RecordService.status; showTab(tab) }
    override fun onDestroy() { unregisterReceiver(recv); super.onDestroy() }

    private fun showTab(i: Int) {
        tab = i
        for (j in tabBtns.indices) {
            tabBtns[j].setBackgroundColor(Color.parseColor(if (j == i) "#1f6feb" else "#21262d"))
            tabBtns[j].setTextColor(Color.parseColor(if (j == i) "#ffffff" else "#8b949e"))
        }
        val chat = i == 2
        ctxSpinner.visibility = if (chat) View.VISIBLE else View.GONE
        chatRow.visibility = if (chat) View.VISIBLE else View.GONE
        if (chat) {
            val opts = mutableListOf("Все дни", "Учителя", "MAX"); opts.addAll(Store.days())
            ctxSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opts)
            load(Store.htmlChat(busy)); scrollChat()
        } else load(if (i == 0) Store.htmlToday() else Store.htmlDays())
    }

    private fun load(html: String) { web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null) }
    private fun scrollChat() { web.postDelayed({ web.scrollTo(0, 999999) }, 600) }

    private fun send() {
        val msg = editQ.text.toString().trim()
        if (msg.isEmpty() || busy) return
        editQ.setText(""); busy = true; sendBtn.isEnabled = false
        Store.appendChat("user", msg)
        load(Store.htmlChat(busy)); scrollChat()
        val pos = ctxSpinner.selectedItemPosition
        val day = when (pos) { 0 -> "all"; 1 -> "teachers"; 2 -> "max"; else -> ctxSpinner.selectedItem.toString() }
        Thread {
            var reply = ""
            try {
                val system = "Ты — ассистент школьника 6и класса. Отвечай ТОЛЬКО на основе данных ниже. " +
                    "Не повторяй одно и то же, будь краток, по-русски. Если информации нет — честно скажи.\n\nДАННЫЕ:\n" + buildContext(day)
                reply = Groq.chatWithContext(system, Store.loadChat())
                val clean = Store.sanitize(reply)
                Store.appendChat("assistant", if (clean.isEmpty()) "Пустой ответ — попробуй ещё раз." else clean)
            } catch (e: Exception) {
                reply = "Ошибка: " + (e.message ?: "нет связи").take(160)
                try { Store.appendChat("assistant", reply) } catch (_: Exception) {}
            }
            runOnUiThread { busy = false; sendBtn.isEnabled = true; load(Store.htmlChat(busy)); scrollChat() }
        }.start()
    }

    private fun scheduleText(day: String): String {
        val p = Store.plan(day)
        if (p == null) return "РАСПИСАНИЕ НА " + day + ": нет данных.\n"
        val sb = StringBuilder("РАСПИСАНИЕ НА " + day + ":\n")
        for (i in 0 until p.length()) {
            val o = p.getJSONObject(i)
            sb.append(o.optInt("n", i + 1)).append(". ").append(o.optString("subject"))
              .append(" ").append(o.optString("start")).append("–").append(o.optString("end"))
            if (o.optBoolean("cancelled")) sb.append(" [ОТМЕНЁН]")
            sb.append("\n")
        }
        return sb.toString()
    }

    private fun buildContext(day: String): String {
        if (day == "teachers") return Store.teacherContext().take(26000)
        if (day == "max") return Store.maxContext().take(26000)
        val sb = StringBuilder()
        if (day == "all") {
            sb.append(scheduleText(Store.today()))
            sb.append("ДЗ на сегодня:\n").append(Store.hwToday().toString()).append("\n\n")
            sb.append("Ближайшие события:\n").append(Store.eventsUpcoming().toString()).append("\n\n")
            for (d in Store.days().take(7)) {
                val s = Store.sum(d) ?: continue
                sb.append("=== ").append(d).append(" ===\n").append(s.optString("digest")).append("\n")
                val ls = s.optJSONObject("lessons") ?: continue
                for (k in ls.keys()) { val o = ls.getJSONObject(k)
                    sb.append(k).append(". ").append(o.optString("subject")).append(": ").append(o.optString("summary")).append("\n") }
                sb.append("\n")
            }
        } else {
            val s = Store.sum(day)
            sb.append(scheduleText(day))
            sb.append("День ").append(day).append("\n").append(s?.optString("digest") ?: "").append("\n")
            val ls = s?.optJSONObject("lessons")
            if (ls != null) for (k in ls.keys()) {
                val o = ls.getJSONObject(k)
                sb.append("\nУрок ").append(k).append(" ").append(o.optString("subject")).append("\n")
                val tr = try { Store.txt(day, k.toInt()).readText() } catch (e: Exception) { "" }
                sb.append(tr.take(40000)).append("\n")
            }
        }
        return sb.toString().take(26000)
    }

    private fun settingsDialog() {
        val scroll = ScrollView(this)
        scroll.layoutParams = android.view.ViewGroup.LayoutParams(-1, -1)
        scroll.isFillViewport = true
        val lay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 20, 40, 0) }
        val ek = EditText(this).apply { hint = "Groq API key (gsk_…)"; setText(Store.key) }
        val ec = EditText(this).apply { hint = "Класс"; setText(Store.cls) }
        val em = EditText(this).apply { hint = "Модель (пусто = авто по контексту)"; setText(Store.chatModel) }
        val ep = EditText(this).apply { hint = "Агентов для 👥 (1-12)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText(Store.agentPool.toString()) }
        val eu = EditText(this).apply { hint = "MAX web URL"; setText(Store.maxUrl) }
        val eq = EditText(this).apply { hint = "Название чата MAX (пусто = по классу)"; setText(Store.maxQuery) }
        val es = EditText(this).apply { hint = "Ссылка расписания (nikasoft .html)"; setText(Store.URL) }
        val cb = android.widget.CheckBox(this).apply { text = "Debug-режим (force-кнопки)"; isChecked = Store.debug }
        lay.addView(ek); lay.addView(ec); lay.addView(em); lay.addView(ep); lay.addView(eu); lay.addView(eq); lay.addView(es); lay.addView(cb)
        scroll.addView(lay)
        AlertDialog.Builder(this).setTitle("Настройки").setView(scroll)
            .setPositiveButton("OK") { _, _ ->
                Store.key = ek.text.toString().trim()
                Store.cls = ec.text.toString().trim().ifEmpty { "6и" }
                Store.chatModel = em.text.toString().trim()
                Store.agentPool = ep.text.toString().trim().toIntOrNull() ?: 8
                Store.maxUrl = eu.text.toString().trim().ifEmpty { "https://web.max.ru" }
                Store.maxQuery = eq.text.toString().trim()
                Store.URL = es.text.toString().trim().ifEmpty { "https://raspisanie.nikasoft.ru/63506790.html" }
                Store.debug = cb.isChecked
            }.setNegativeButton("Отмена", null).show()
    }

    private fun battery() {
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        catch (e: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
