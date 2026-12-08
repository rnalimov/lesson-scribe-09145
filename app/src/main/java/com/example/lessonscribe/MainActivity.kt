package com.example.lessonscribe

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.webkit.WebView
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var recScroll: ScrollView
    private lateinit var recList: LinearLayout
    private lateinit var statusTv: TextView
    private lateinit var ctxSpinner: Spinner
    private lateinit var chatRow: LinearLayout
    private lateinit var editQ: EditText
    private lateinit var sendBtn: Button
    private lateinit var tabBtns: List<Button>
    private var tab = 0
    private var busy = false
    private var player: MediaPlayer? = null
    private var playingId: String? = null
    private var playingBtn: Button? = null

    private val recv = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            runOnUiThread {
                statusTv.text = RecordService.status
                if (tab == 2) { if (player == null) buildRecords() } else showTab(tab)
            }
        }
    }

    private fun bg(color: String, radius: Float): GradientDrawable =
        GradientDrawable().apply { setColor(Color.parseColor(color)); cornerRadius = radius }

    private val ICONS = mapOf(
        "▶" to R.drawable.ic_play, "⏹" to R.drawable.ic_stop, "🗓" to R.drawable.ic_calendar,
        "👥" to R.drawable.ic_people, "💬" to R.drawable.ic_chat, "🧹" to R.drawable.ic_delete,
        "🔑" to R.drawable.ic_key, "🔋" to R.drawable.ic_battery, "⏺40" to R.drawable.ic_record,
        "⏹F" to R.drawable.ic_stop, "➤" to R.drawable.ic_send, "🧪" to R.drawable.ic_record)

    private fun chip(t: String, f: () -> Unit): Button = Button(this).apply {
        val r = ICONS[t]
        if (r != null) { setCompoundDrawablesWithIntrinsicBounds(r, 0, 0, 0); text = "" } else { text = t }
        textSize = 13f; setTextColor(Color.parseColor("#e6edf3"))
        contentDescription = t
        background = bg("#1a2130", 26f); setPadding(26, 14, 26, 14)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setOnClickListener { f() }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        try { startForegroundService(Intent(this, MaxService::class.java)) } catch (e: Exception) {}
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 1)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0b0e14")) }
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 26, 28, 6) }
        header.addView(TextView(this).apply { text = "Сводки уроков"; textSize = 22f; setTextColor(Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD) })
        statusTv = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#8b949e")); setPadding(0, 6, 0, 0) }
        header.addView(statusTv)
        root.addView(header)

        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(20, 6, 20, 10) }
        fun addChip(t: String, f: () -> Unit) { val c = chip(t, f); actions.addView(c, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, 10, 0) }) }
        addChip("▶") { RecordService.start(this, "BOOT") }
        addChip("⏹") { RecordService.start(this, "STOP") }
        addChip("🗓") { startActivity(Intent(this, ScheduleActivity::class.java)) }
        addChip("💬") { startActivity(Intent(this, MaxActivity::class.java)) }
        addChip("🧹") { Store.clearChat(); if (tab == 3) { load(Store.htmlChat(busy)); scrollChat() } }
        addChip("🔑") { settingsDialog() }
        addChip("🔋") { battery() }
        if (Store.debug) {
            addChip("⏺40") { RecordService.start(this, "FORCE_START", 40) }
            addChip("⏹F") { RecordService.start(this, "FORCE_STOP") }
            addChip("🧪") { RecordService.start(this, "TEST_10") }
        }
        hs.addView(actions)
        root.addView(hs)

        val content = FrameLayout(this)
        web = WebView(this); web.setBackgroundColor(Color.parseColor("#0b0e14"))
        content.addView(web, FrameLayout.LayoutParams(-1, -1))
        recScroll = ScrollView(this)
        recList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 24) }
        recScroll.addView(recList, FrameLayout.LayoutParams(-1, -2))
        recScroll.visibility = View.GONE
        content.addView(recScroll, FrameLayout.LayoutParams(-1, -1))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        ctxSpinner = Spinner(this); ctxSpinner.visibility = View.GONE
        root.addView(ctxSpinner, LinearLayout.LayoutParams(-1, -2).apply { setMargins(24, 0, 24, 4) })
        chatRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(20, 6, 20, 10); visibility = View.GONE }
        editQ = EditText(this).apply { hint = "Спроси про уроки…"; setTextColor(Color.parseColor("#e6edf3")); setHintTextColor(Color.parseColor("#8b949e")); background = bg("#151a23", 24f); setPadding(28, 16, 28, 16) }
        sendBtn = chip("➤") { send() }
        chatRow.addView(editQ, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, 10, 0) })
        chatRow.addView(sendBtn)
        root.addView(chatRow)

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.parseColor("#10141c")); setPadding(8, 8, 8, 12) }
        tabBtns = listOf(
            mkTab("📅", "Сегодня", 0), mkTab("🗂", "Дни", 1), mkTab("🎧", "Записи", 2), mkTab("💬", "Чат", 3))
        for (t in tabBtns) bar.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)

        setContentView(root)
        val f = IntentFilter(RecordService.UPD)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(recv, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(recv, f)
        showTab(0)
    }

    private val TABICONS = mapOf(0 to R.drawable.ic_calendar, 1 to R.drawable.ic_list,
        2 to R.drawable.ic_mic, 3 to R.drawable.ic_chat)

    private fun mkTab(icon: String, label: String, i: Int): Button = Button(this).apply {
        setCompoundDrawablesWithIntrinsicBounds(0, TABICONS[i] ?: 0, 0, 0)
        text = label; textSize = 11f; setOnClickListener { showTab(i) }
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0; setPadding(4, 12, 4, 12)
    }

    override fun onResume() { super.onResume(); statusTv.text = RecordService.status; showTab(tab) }
    override fun onDestroy() { unregisterReceiver(recv); stopPlay(); super.onDestroy() }

    private fun showTab(i: Int) {
        tab = i
        for (j in tabBtns.indices) {
            tabBtns[j].background = bg(if (j == i) "#1f6feb" else "#00000000", 18f)
            tabBtns[j].setTextColor(Color.parseColor(if (j == i) "#ffffff" else "#8b949e"))
            tabBtns[j].compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Color.parseColor(if (j == i) "#ffffff" else "#8b949e"))
        }
        web.visibility = if (i == 2) View.GONE else View.VISIBLE
        recScroll.visibility = if (i == 2) View.VISIBLE else View.GONE
        ctxSpinner.visibility = if (i == 3) View.VISIBLE else View.GONE
        chatRow.visibility = if (i == 3) View.VISIBLE else View.GONE
        when (i) {
            0 -> load(Store.htmlToday())
            1 -> load(Store.htmlDays())
            2 -> buildRecords()
            3 -> {
                val opts = mutableListOf("Все дни", "MAX"); opts.addAll(Store.days())
                ctxSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opts)
                load(Store.htmlChat(busy)); scrollChat()
            }
        }
    }

    private fun load(html: String) { web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null) }
    private fun scrollChat() { web.postDelayed({ web.scrollTo(0, 999999) }, 600) }

    // ---------- вкладка Записи ----------
    private fun buildRecords() {
        recList.removeAllViews()
        val fr = Store.frags()
        val list = (0 until fr.length()).map { fr.getJSONObject(it) }.sortedByDescending { it.optLong("start") }
        if (list.isEmpty()) {
            recList.addView(TextView(this).apply { text = "Пока нет фрагментов. Они появятся во время записи урока."; setTextColor(Color.parseColor("#8b949e")); textSize = 14f })
            return
        }
        for (o in list) recList.addView(recCard(o), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 14) })
    }

    private fun recCard(o: JSONObject): LinearLayout {
        val id = o.optString("id"); val st = o.optString("status"); val pct = o.optInt("pct")
        val hue = (id.hashCode().toLong() and 0xffffffffL).mod(360L).toFloat()
        val cardColor = Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.20f))
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = GradientDrawable().apply { setColor(cardColor); cornerRadius = 20f }; setPadding(28, 24, 28, 24) }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tm = SimpleDateFormat("HH:mm", Locale.US).format(Date(o.optLong("start")))
        row1.addView(TextView(this).apply { text = tm; textSize = 20f; setTextColor(Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        val stColor: String; val stBg: String
        when (st) {
            "готово" -> { stColor = "#3fb950"; stBg = "#12261a" }
            "расшифровка" -> { stColor = "#388bfd"; stBg = "#10203a" }
            "шумоподавление" -> { stColor = "#e0a63a"; stBg = "#2a2110" }
            "ошибка" -> { stColor = "#f85149"; stBg = "#2a1210" }
            else -> { stColor = "#8b949e"; stBg = "#21262d" }
        }
        row1.addView(TextView(this).apply { text = st; textSize = 11f; setTextColor(Color.parseColor(stColor)); background = bg(stBg, 14f); setPadding(18, 8, 18, 8) })
        card.addView(row1)
        val fday = o.optString("day"); val fidx = o.optInt("idx")
        val kind = o.optString("kind").ifEmpty { Store.lessonKind(fday, fidx) }
        val kindTitle = when (kind) { "test" -> "тест 10с"; "force" -> "вне расписания"; else -> "урок" }
        val meta = StringBuilder().append(fday).append(" · ").append(kindTitle).append(" #").append(fidx)
        if (kind == "lesson") { val sj = Store.lessonTitle(fday, fidx); if (sj.isNotEmpty()) meta.append(" · ").append(sj) }
        val dur = o.optInt("dur"); if (dur > 0) meta.append(" · ").append(dur).append("с")
        if (pct > 0) meta.append(" · шумодав ").append(pct).append("%")
        card.addView(TextView(this).apply { text = meta.toString(); textSize = 12f; setTextColor(Color.parseColor("#8b949e")); setPadding(0, 8, 0, 0) })
        val txt = o.optString("text")
        val preview = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#c9d1d9")); maxLines = 2; setPadding(0, 12, 0, 0); visibility = View.GONE }
        if (txt.isNotEmpty()) { preview.text = txt; preview.visibility = View.VISIBLE }
        card.addView(preview)
        val full = TextView(this).apply { text = txt.ifEmpty { "(расшифровки ещё нет)" }; textSize = 13f; setTextColor(Color.parseColor("#c9d1d9")); background = bg("#0b0e14", 14f); setPadding(22, 18, 22, 18); visibility = View.GONE; setLineSpacing(0f, 1.25f) }
        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 16, 0, 0) }
        val playBtn = iconBtn(if (playingId == id) R.drawable.ic_pause else R.drawable.ic_play) {}
        if (playingId == id) playingBtn = playBtn
        playBtn.setOnClickListener { togglePlay(id, Store.fragFile(o), playBtn) }
        val txtBtn = iconBtn(R.drawable.ic_doc) {
            val show = full.visibility == View.GONE
            full.visibility = if (show) View.VISIBLE else View.GONE
            preview.visibility = if (show) View.GONE else if (txt.isNotEmpty()) View.VISIBLE else View.GONE
        }
        row3.addView(playBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, 12, 0) })
        row3.addView(txtBtn)
        val delBtn = iconBtn(R.drawable.ic_delete) {
            AlertDialog.Builder(this).setTitle("Удалить фрагмент?").setMessage(id)
                .setPositiveButton("Удалить") { _, _ ->
                    try { Store.fragFile(o).delete() } catch (e: Exception) {}
                    Store.deleteFrag(id); buildRecords()
                }.setNegativeButton("Отмена", null).show()
        }
        delBtn.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#f85149"))
        row3.addView(delBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(12, 0, 0, 0) })
        card.addView(row3)
        card.addView(full, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 14, 0, 0) })
        return card
    }

    private fun iconBtn(res: Int, f: () -> Unit): Button = Button(this).apply {
        setCompoundDrawablesWithIntrinsicBounds(res, 0, 0, 0)
        text = ""; setTextColor(Color.parseColor("#e6edf3"))
        background = bg("#1a2130", 18f); setPadding(24, 14, 24, 14)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setOnClickListener { f() }
    }

    private fun togglePlay(id: String, file: File, btn: Button) {
        if (playingId == id) { stopPlay(); return }
        stopPlay()
        // isFile, а не exists: пустое имя файла давало путь к самой папке frag/
        if (!file.isFile || file.length() <= 44) {
            Toast.makeText(this, "Аудио не найдено: " + file.name.ifEmpty { "$id.wav" }, Toast.LENGTH_LONG).show()
            return
        }
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(file.absolutePath)
            playingId = id; playingBtn = btn
            btn.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_pause, 0, 0, 0)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener { stopPlay() }
            mp.setOnErrorListener { _, what, extra ->
                Toast.makeText(this, "Ошибка воспроизведения ($what/$extra)", Toast.LENGTH_SHORT).show()
                stopPlay(); true
            }
            mp.prepareAsync()
            player = mp
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось открыть: " + (e.message ?: e.javaClass.simpleName).take(80), Toast.LENGTH_LONG).show()
            stopPlay()
        }
    }

    private fun stopPlay() {
        val b = playingBtn
        try { player?.setOnPreparedListener(null); player?.setOnCompletionListener(null); player?.setOnErrorListener(null) } catch (_: Exception) {}
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null; playingId = null; playingBtn = null
        try { b?.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_play, 0, 0, 0) } catch (_: Exception) {}
    }

    // ---------- чат ----------
    private fun send() {
        val msg = editQ.text.toString().trim()
        if (msg.isEmpty() || busy) return
        editQ.setText(""); busy = true; sendBtn.isEnabled = false
        Store.appendChat("user", msg)
        load(Store.htmlChat(busy)); scrollChat()
        val pos = ctxSpinner.selectedItemPosition
        val day = when (pos) { 0 -> "all"; 1 -> "max"; else -> ctxSpinner.selectedItem.toString() }
        Thread {
            var reply = ""
            try {
                val system = "Ты — ассистент школьника. Отвечай ТОЛЬКО на основе данных ниже. Не повторяй одно и то же, будь краток, по-русски. Если информации нет — честно скажи.\n\nДАННЫЕ:\n" + buildContext(day)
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

    private fun buildContext(day: String): String {
        if (day == "max") return Store.maxContext().take(26000)
        val sb = StringBuilder()
        sb.append(scheduleText(if (day == "all") Store.today() else day))
        if (day == "all") {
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

    private fun scheduleText(day: String): String {
        val p = Store.plan(day) ?: return "РАСПИСАНИЕ НА $day: нет данных.\n"
        val sb = StringBuilder("РАСПИСАНИЕ НА $day:\n")
        for (i in 0 until p.length()) {
            val o = p.getJSONObject(i)
            sb.append(o.optInt("n", i + 1)).append(". ").append(o.optString("subject"))
              .append(" ").append(o.optString("start")).append("–").append(o.optString("end"))
            if (o.optBoolean("cancelled")) sb.append(" [ОТМЕНЁН]")
            sb.append("\n")
        }
        return sb.toString()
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
        val ch = android.widget.CheckBox(this).apply { text = "Чатовый помощник (отвечать в Max)"; isChecked = Store.chatHelper }
        lay.addView(ek); lay.addView(ec); lay.addView(em); lay.addView(ep); lay.addView(eu); lay.addView(eq); lay.addView(es); lay.addView(cb); lay.addView(ch)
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
                Store.chatHelper = ch.isChecked
            }.setNegativeButton("Отмена", null).show()
    }

    private fun battery() {
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        catch (e: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
