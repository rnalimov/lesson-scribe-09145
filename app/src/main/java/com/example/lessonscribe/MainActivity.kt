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
    private lateinit var attachScroll: HorizontalScrollView
    private lateinit var attachRow: LinearLayout
    private lateinit var confirmBar: LinearLayout
    private lateinit var confirmTv: TextView
    private var pendingAsk: Agent.Ask? = null

    private val recv = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            runOnUiThread {
                statusTv.text = statusLine()
                if (tab == 2) { if (player == null) buildRecords() } else showTab(tab)
            }
        }
    }

    private val nav = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val s = i?.getStringExtra("screen") ?: return
            runOnUiThread { showTab(when (s) { "days" -> 1; "records" -> 2; "chat" -> 3; else -> 0 }) }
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
        addChip("🧹") { Store.clearChat(); Agent.clearAsk(); pendingAsk = null; confirmBar.visibility = View.GONE; if (tab == 3) { load(Store.htmlChat(busy)); scrollChat() } }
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
        chatRow.addView(chip("📎") { pick() }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, 10, 0) })
        chatRow.addView(editQ, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, 10, 0) })
        chatRow.addView(sendBtn)
        attachRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(20, 0, 20, 4) }
        attachScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; visibility = View.GONE; addView(attachRow) }
        root.addView(attachScroll)
        confirmBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 14, 24, 14); background = bg("#2a2110", 18f); visibility = View.GONE }
        confirmTv = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#e0a63a")) }
        confirmBar.addView(confirmTv)
        val cbtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 10, 0, 0) }
        cbtns.addView(chip("Разрешить") { approve(true) }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, 10, 0) })
        cbtns.addView(chip("Отклонить") { approve(false) })
        confirmBar.addView(cbtns)
        root.addView(confirmBar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(20, 0, 20, 6) })
        root.addView(chatRow)

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.parseColor("#10141c")); setPadding(8, 8, 8, 12) }
        tabBtns = listOf(
            mkTab("📅", "Сегодня", 0), mkTab("🗂", "Дни", 1), mkTab("🎧", "Записи", 2), mkTab("💬", "Чат", 3))
        for (t in tabBtns) bar.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)

        setContentView(root)
        val f = IntentFilter(RecordService.UPD)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(recv, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(recv, f)
        val nf = IntentFilter(Tools.NAV)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(nav, nf, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(nav, nf)
        Agent.loadAsk()?.let { pendingAsk = it; confirmTv.text = "Ассистент просит разрешение: " + it.title }
        showTab(0)
    }

    private val TABICONS = mapOf(0 to R.drawable.ic_calendar, 1 to R.drawable.ic_list,
        2 to R.drawable.ic_mic, 3 to R.drawable.ic_chat)

    private fun mkTab(icon: String, label: String, i: Int): Button = Button(this).apply {
        setCompoundDrawablesWithIntrinsicBounds(0, TABICONS[i] ?: 0, 0, 0)
        text = label; textSize = 11f; setOnClickListener { showTab(i) }
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0; setPadding(4, 12, 4, 12)
    }

    override fun onResume() { super.onResume(); statusTv.text = statusLine(); showTab(tab) }

    private fun statusLine(): String {
        val err = Store.maxSendError
        val ob = Store.outbox().length()
        val tail = if (ob > 0) " · в очередь MAX: $ob" + (if (err.isNotEmpty()) " ($err)" else "") else ""
        return RecordService.status + tail
    }
    override fun onDestroy() { unregisterReceiver(recv); try { unregisterReceiver(nav) } catch (_: Exception) {}; stopPlay(); super.onDestroy() }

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
        confirmBar.visibility = if (i == 3 && pendingAsk != null) View.VISIBLE else View.GONE
        attachScroll.visibility = if (i == 3 && Store.attachments().length() > 0) View.VISIBLE else View.GONE
        when (i) {
            0 -> load(Store.htmlToday())
            1 -> load(Store.htmlDays())
            2 -> buildRecords()
            3 -> {
                val opts = mutableListOf("Все дни", "MAX", "Учителя"); opts.addAll(Store.days())
                ctxSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opts)
                buildAttachRow()
                load(Store.htmlChat(busy)); scrollChat()
            }
        }
    }

    private fun load(html: String) { web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null) }
    private fun scrollChat() { web.postDelayed({ web.scrollTo(0, 999999) }, 600) }

    // ---------- вкладка Записи ----------
    private val collapsedGroups = HashSet<String>()
    private var groupsBuilt = false

    private fun groupKey(day: String, idx: Int): String = day + "_" + idx

    private fun buildRecords() {
        recList.removeAllViews()
        val fr = Store.frags()
        val all = (0 until fr.length()).mapNotNull { fr.optJSONObject(it) }
        if (all.isEmpty()) {
            recList.addView(TextView(this).apply { text = "Пока нет фрагментов. Они появятся во время записи урока."; setTextColor(Color.parseColor("#8b949e")); textSize = 14f })
            return
        }
        val order = ArrayList<String>()
        val map = LinkedHashMap<String, MutableList<JSONObject>>()
        for (o in all.sortedByDescending { it.optLong("start") }) {
            val k = groupKey(o.optString("day"), o.optInt("idx"))
            if (!map.containsKey(k)) { map[k] = ArrayList(); order.add(k) }
            map[k]!!.add(o)
        }
        if (!groupsBuilt && order.isNotEmpty()) { collapsedGroups.clear(); collapsedGroups.addAll(order.drop(1)); groupsBuilt = true }
        for (k in order) {
            val items = map[k]!!
            recList.addView(recordGroup(k, items), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 14) })
        }
    }

    private fun recordGroup(key: String, items: List<JSONObject>): LinearLayout {
        val day = items.first().optString("day")
        val idx = items.first().optInt("idx")
        val kind = items.first().optString("kind").ifEmpty { Store.lessonKind(day, idx) }
        val kindTitle = when (kind) { "test" -> "тест 10с"; "force" -> "вне расписания"; else -> "урок" }
        val subj = if (kind == "lesson") Store.lessonTitle(day, idx) else ""
        val starts = items.map { it.optLong("start") }.sorted()
        val firstTm = SimpleDateFormat("HH:mm", Locale.US).format(Date(starts.first()))
        val lastEndMs = items.map { it.optLong("start") + it.optInt("dur") * 1000L }.maxOrNull() ?: starts.last()
        val lastTm = SimpleDateFormat("HH:mm", Locale.US).format(Date(lastEndMs))
        val totalMin = items.sumOf { it.optInt("dur") } / 60
        val statuses = items.map { it.optString("status") }
        val hasErr = statuses.any { it == "ошибка" || it == "ожидает сети" }
        val allDone = statuses.all { it == "готово" }
        val working = statuses.any { it == "расшифровка" || it == "шумоподавление" }
        val badgeText = when { hasErr -> "⚠ есть ошибки"; allDone -> "готово"; working -> "в обработке"; else -> "ожидает" }
        val badgeColor = when { hasErr -> "#f85149"; allDone -> "#3fb950"; working -> "#388bfd"; else -> "#8b949e" }
        val badgeBg = when { hasErr -> "#2a1210"; allDone -> "#12261a"; working -> "#10203a"; else -> "#21262d" }

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = bg("#151a23", 20f) }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(24, 18, 16, 18); isClickable = true; setOnClickListener { toggleGroup(key) } }
        val collapsed = collapsedGroups.contains(key)
        header.addView(TextView(this).apply { text = if (collapsed) "▸" else "▾"; textSize = 18f; setTextColor(Color.parseColor("#8b949e")); setPadding(0, 0, 12, 0) })
        val title = StringBuilder(kindTitle).append(" #").append(if (kind == "lesson") idx + 1 else idx)
        if (subj.isNotEmpty()) title.append(" · ").append(subj)
        title.append(" · ").append(firstTm).append("–").append(lastTm)
        title.append(" · ").append(items.size).append(" фрагм.")
        if (totalMin > 0) title.append(" · ").append(totalMin).append(" мин")
        header.addView(TextView(this).apply { text = title.toString(); textSize = 14f; setTextColor(Color.parseColor("#e6edf3")); setTypeface(typeface, android.graphics.Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        val badge = TextView(this).apply { text = badgeText; textSize = 11f; setTextColor(Color.parseColor(badgeColor)); background = bg(badgeBg, 12f); setPadding(12, 4, 12, 4) }
        header.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, 10, 0) })
        header.addView(iconBtn(R.drawable.ic_delete) { deleteWholeGroup(day, idx) })
        wrap.addView(header)
        if (!collapsed) {
            val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 4, 16, 16) }
            for (o in items.sortedBy { it.optLong("start") }) body.addView(recCard(o), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, 10) })
            wrap.addView(body)
        }
        return wrap
    }

    private fun toggleGroup(key: String) {
        if (collapsedGroups.contains(key)) collapsedGroups.remove(key) else collapsedGroups.add(key)
        buildRecords()
    }

    private fun deleteWholeGroup(day: String, idx: Int) {
        val fr = Store.frags()
        var count = 0
        for (i in 0 until fr.length()) {
            val o = fr.optJSONObject(i) ?: continue
            if (o.optString("day") == day && o.optInt("idx") == idx) count++
        }
        val kind = Store.lessonKind(day, idx)
        val title = when (kind) { "test" -> "тест 10с"; "force" -> "вне расписания"; else -> "урок" }
        val subj = Store.lessonTitle(day, idx)
        val name = StringBuilder(title).append(" #").append(if (kind == "lesson") idx + 1 else idx)
        if (subj.isNotEmpty()) name.append(" · ").append(subj)
        android.app.AlertDialog.Builder(this)
            .setTitle("Удалить «" + name + "»?")
            .setMessage("Будут удалены все записи группы (" + count + " фрагм.), их аудио и расшифровки. Это необратимо.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить") { _, _ ->
                val n = Store.deleteLessonFrags(day, idx)
                Toast.makeText(this, "Удалено фрагментов: " + n, Toast.LENGTH_SHORT).show()
                buildRecords()
            }
            .show()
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
            "ожидает сети" -> { stColor = "#f85149"; stBg = "#2a1210" }
            else -> { stColor = "#8b949e"; stBg = "#21262d" }
        }
        row1.addView(TextView(this).apply { text = st; textSize = 11f; setTextColor(Color.parseColor(stColor)); background = bg(stBg, 14f); setPadding(18, 8, 18, 8) })
        card.addView(row1)
        val fday = o.optString("day"); val fidx = o.optInt("idx")
        val kind = o.optString("kind").ifEmpty { Store.lessonKind(fday, fidx) }
        val kindTitle = when (kind) { "test" -> "тест 10с"; "force" -> "вне расписания"; else -> "урок" }
        val meta = StringBuilder().append(fday).append(" · ").append(kindTitle).append(" #").append(if (kind == "lesson") fidx + 1 else fidx)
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
        val needsManual = st != "готово" && st != "расшифровка"
        if (needsManual) {
            val warn = TextView(this).apply {
                text = "⚠️"
                textSize = 18f
                setTextColor(Color.parseColor("#f85149"))
                setPadding(6, 0, 6, 0)
            }
            card.addView(warn, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 8, 0, 0) })

            val retry = Button(this).apply {
                text = "расшифровать"
                textSize = 12f
                setTextColor(Color.parseColor("#ffe3e3"))
                background = bg("#2a1210", 20f)
                setPadding(18, 10, 18, 10)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setOnClickListener { RecordService.start(this@MainActivity, "TRANSCRIBE", 0, id) }
            }
            card.addView(retry, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 8, 0, 0) })
        }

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
    private fun mode(): String {
        val pos = ctxSpinner.selectedItemPosition
        return when (pos) { 0 -> "all"; 1 -> "max"; 2 -> "teachers"; else -> ctxSpinner.selectedItem?.toString() ?: "all" }
    }

    private fun send() {
        val msg = editQ.text.toString().trim()
        if (msg.isEmpty() || busy) return
        if (Store.key.isEmpty()) { toast("Сначала укажи Groq-ключ в 🔑"); return }
        editQ.setText(""); busy = true; sendBtn.isEnabled = false
        Store.appendChat("user", msg)
        load(Store.htmlChat(busy)); scrollChat()
        val m = mode()
        Thread {
            val res = try { Agent.run(Agent.startMessages(msg, m)) { ev -> toolLog(ev) } }
                      catch (e: Exception) { Agent.Res("Ошибка: " + (e.message ?: "нет связи").take(200), null) }
            handleRes(res)
        }.start()
    }

    private fun toolLog(ev: String) {
        Store.appendChat("tool", ev)
        runOnUiThread { if (tab == 3) { load(Store.htmlChat(true)); scrollChat() } }
    }

    private fun handleRes(res: Agent.Res) = runOnUiThread {
        val a = res.ask
        if (a != null) {
            pendingAsk = a; Agent.saveAsk(a)
            confirmTv.text = "Ассистент просит разрешение: " + a.title
            confirmBar.visibility = if (tab == 3) View.VISIBLE else View.GONE
            busy = false; sendBtn.isEnabled = true
            load(Store.htmlChat(false)); scrollChat()
        } else {
            val clean = Store.sanitize(res.text)
            Store.appendChat("assistant", clean.ifEmpty { "Пустой ответ — попробуй ещё раз." })
            busy = false; sendBtn.isEnabled = true
            load(Store.htmlChat(false)); scrollChat()
        }
    }

    private fun approve(ok: Boolean) {
        val a = pendingAsk ?: return
        pendingAsk = null; Agent.clearAsk(); confirmBar.visibility = View.GONE
        busy = true; sendBtn.isEnabled = false; load(Store.htmlChat(true)); scrollChat()
        Thread {
            val res = try { Agent.resume(a, ok) { ev -> toolLog(ev) } }
                      catch (e: Exception) { Agent.Res("Ошибка: " + (e.message ?: "").take(200), null) }
            handleRes(res)
        }.start()
    }

    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        i.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "image/*", "text/plain"))
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivityForResult(i, 71) } catch (e: Exception) { toast("Не удалось открыть выбор файла") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 71 || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.data?.let { uris.add(it) }
        val cd = data.clipData
        if (cd != null) for (k in 0 until cd.itemCount) uris.add(cd.getItemAt(k).uri)
        if (uris.isEmpty()) return
        Thread {
            try {
                for (u in uris) {
                    runOnUiThread { statusTv.text = "читаю файл…" }
                    val r = try { Docs.extract(this, u) { s -> runOnUiThread { statusTv.text = s } } }
                            catch (e: Throwable) { Docs.Res("файл", "", e.toString().take(200)) }
                    if (r.text.isNotEmpty()) {
                        Store.addAttachment(r.name, r.note, r.text)
                        Store.appendChat("tool", "📎 " + r.name + " — " + r.text.length + " симв. (" + r.note + ")")
                    } else Store.appendChat("tool", "📎 " + r.name + " — не прочитан: " + r.note)
                    runOnUiThread {
                        statusTv.text = statusLine()
                        buildAttachRow()
                        if (tab == 3) { load(Store.htmlChat(busy)); scrollChat() }
                    }
                }
            } catch (e: Throwable) {
                Store.appendChat("tool", "⛔ сбой чтения файла: " + e.toString().take(300))
                runOnUiThread {
                    statusTv.text = statusLine()
                    if (tab == 3) { load(Store.htmlChat(false)); scrollChat() }
                }
            }
        }.start()
    }

    private fun buildAttachRow() {
        attachRow.removeAllViews()
        val at = Store.attachments()
        attachScroll.visibility = if (tab == 3 && at.length() > 0) View.VISIBLE else View.GONE
        for (i in 0 until at.length()) {
            val x = at.optJSONObject(i) ?: continue
            val file = x.optString("file")
            val b = chip("📄 " + x.optString("name").take(22) + " ✕") { Store.removeAttachment(file); buildAttachRow() }
            b.textSize = 11f
            attachRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, 8, 0) })
        }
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
        val ca = android.widget.CheckBox(this).apply { text = "ИИ может выполнять действия (с подтверждением)"; isChecked = Store.aiActions }
        lay.addView(ek); lay.addView(ec); lay.addView(em); lay.addView(ep); lay.addView(eu); lay.addView(eq); lay.addView(es); lay.addView(cb); lay.addView(ch); lay.addView(ca)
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
                Store.aiActions = ca.isChecked
            }.setNegativeButton("Отмена", null).show()
    }

    private fun battery() {
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        catch (e: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
