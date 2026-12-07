package dev.tablauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.AlarmClock
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.util.UUID
import android.provider.CalendarContract
import android.app.SearchManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.net.NetworkCapabilities
import android.provider.MediaStore
import android.speech.tts.Voice
import android.speech.RecognizerIntent
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Palette */
object C {
    val FG = Color.parseColor("#D7DAE0")
    val BRIGHT = Color.parseColor("#F2F3F5")
    val DIM = Color.parseColor("#8B929C")
    val FAINT = Color.parseColor("#5E646D")
    val ERR = Color.parseColor("#FF8A8A")
    val ACCENT = Color.parseColor(Config.ACCENT)
}

/** Append coloured text */
fun SpannableStringBuilder.c(text: String, color: Int): SpannableStringBuilder {
    val start = length
    append(text)
    setSpan(ForegroundColorSpan(color), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return this
}

class MainActivity : Activity() {

    data class App(val label: String, val pkg: String, val cls: String)

    private val io = Executors.newFixedThreadPool(3)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    // views
    private lateinit var top: LinearLayout
    private lateinit var leftCol: LinearLayout
    private lateinit var rightCol: LinearLayout
    private lateinit var face: WebView
    private lateinit var assistTitle: TextView
    private lateinit var assistSub: TextView
    private lateinit var terminal: View
    private lateinit var results: ListView
    private lateinit var termScroll: ScrollView
    private lateinit var termText: TextView
    private lateinit var tabTermux: TextView
    private lateinit var tabClaude: TextView
    private lateinit var cwdText: TextView
    private lateinit var input: EditText
    private lateinit var favRow: LinearLayout
    private lateinit var dateText: TextView
    private lateinit var ghText: TextView
    private lateinit var sysText: TextView
    private lateinit var envText: TextView

    // state
    private var apps: List<App> = emptyList()
    private val adapter = ResultAdapter()
    private val termLog = SpannableStringBuilder()
    private val claudeLog = SpannableStringBuilder()
    private var showingClaude = false
    private var cwd = Termux.HOME
    private var cmdId = 1000
    private val pendingCmds = HashMap<Int, Pair<String, Boolean>>() // id -> (command, isCd)
    private var waitingForPermission: String? = null
    private val history = ArrayList<Claude.Msg>()
    private var claudeBusy = false
    private var lastFeedsAt = 0L
    private var weatherLine = "…"
    private var lastWeather: Feeds.Weather? = null
    private var lastRate: Double? = null
    private var torchOn = false
    private var quiet = false
    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recording = false
    private var recStart = 0L
    private var lastLoud = 0L
    private var heard = false
    private var player: MediaPlayer? = null
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var micForServer = false

    // news panel
    private lateinit var newsChips: LinearLayout
    private lateinit var newsRow: LinearLayout
    private lateinit var newsStatus: TextView
    private lateinit var newsScroll: android.widget.HorizontalScrollView
    private var newsItems: List<News.Item> = emptyList()
    private var newsFilter: String? = null
    private var newsAt = 0L
    private var newsLoading = false
    private var newsFailed = 0
    private val newsAgeViews = ArrayList<Pair<TextView, News.Item>>()
    private var rateLine = "…"
    private var tts: TextToSpeech? = null
    private var ttsLangOk = false

    private val ticker = object : Runnable {
        override fun run() {
            refreshLocal()
            updateNewsAges()
            if (System.currentTimeMillis() - newsAt > 20 * 60 * 1000L) refreshNews(force = false)
            ui.postDelayed(this, 30_000L)
        }
    }

    private val termuxReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            onTermuxResult(intent)
        }
    }

    // ------------------------------------------------------------------ lifecycle

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("launcher", Context.MODE_PRIVATE)
        cwd = prefs.getString("cwd", Termux.HOME) ?: Termux.HOME

        top = findViewById(R.id.top)
        leftCol = findViewById(R.id.leftCol)
        rightCol = findViewById(R.id.rightCol)
        face = findViewById(R.id.face)
        assistTitle = findViewById(R.id.assistTitle)
        assistSub = findViewById(R.id.assistSub)
        terminal = findViewById(R.id.terminal)
        results = findViewById(R.id.results)
        termScroll = findViewById(R.id.termScroll)
        termText = findViewById(R.id.termText)
        tabTermux = findViewById(R.id.tabTermux)
        tabClaude = findViewById(R.id.tabClaude)
        cwdText = findViewById(R.id.cwdText)
        input = findViewById(R.id.input)
        favRow = findViewById(R.id.favRow)
        dateText = findViewById(R.id.dateText)
        ghText = findViewById(R.id.ghText)
        sysText = findViewById(R.id.sysText)
        envText = findViewById(R.id.envText)

        findViewById<TextView>(R.id.promptGlyph).setTextColor(C.ACCENT)

        // animated face
        face.setBackgroundColor(Color.TRANSPARENT)
        face.settings.javaScriptEnabled = true
        face.isVerticalScrollBarEnabled = false
        face.isHorizontalScrollBarEnabled = false
        face.setOnTouchListener { _, _ -> true }
        face.loadUrl("file:///android_asset/face.html")
        if (prefs.getBoolean("lowPower", false)) {
            face.postDelayed({ face.evaluateJavascript("setLow(true)", null) }, 800)
        }

        // tabs
        tabTermux.setOnClickListener { showTab(claude = false) }
        tabClaude.setOnClickListener { showTab(claude = true) }
        // assistant
        findViewById<ImageView>(R.id.micBtn).setOnClickListener { onMic() }
        findViewById<View>(R.id.assistBar).setOnLongClickListener {
            openSettings()
            true
        }

        // input
        results.adapter = adapter
        results.setOnItemClickListener { _, _, pos, _ -> launch(adapter.items[pos]) }
        results.setOnItemLongClickListener { _, _, pos, _ ->
            toggleFavorite(adapter.items[pos].pkg)
            true
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                onInputChanged(s?.toString().orEmpty())
            }
        })
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enter) {
                submit(input.text.toString())
                true
            } else {
                false
            }
        }

        // cards
        findViewById<View>(R.id.cardGh).setOnClickListener {
            val user = prefs.getString("ghUser", "").orEmpty()
            if (user.isBlank()) openSettings() else refreshFeeds(force = true)
        }
        findViewById<View>(R.id.cardSys).setOnClickListener {
            safeStart(Intent(android.provider.Settings.ACTION_SETTINGS))
        }
        findViewById<View>(R.id.cardEnv).setOnClickListener { refreshFeeds(force = true) }

        // termux results
        val filter = IntentFilter(Termux.ACTION_RESULT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(termuxReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(termuxReceiver, filter)
        }

        // text to speech: English female voice by default (chosen in :config)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ui.post {
                    applyVoice()
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) { ui.post { setFace("talk") } }
                        override fun onDone(utteranceId: String?) { ui.post { setFace("idle") } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { ui.post { setFace("idle") } }
                    })
                }
            }
        }

        newsChips = findViewById(R.id.newsChips)
        newsRow = findViewById(R.id.newsRow)
        newsStatus = findViewById(R.id.newsStatus)
        newsScroll = findViewById(R.id.newsScroll)
        newsStatus.setOnClickListener { refreshNews(force = true) }
        findViewById<View>(R.id.newsPanel).setOnLongClickListener {
            refreshNews(force = true)
            true
        }
        loadNewsCache()
        renderNewsChips()
        renderNews()

        applyOrientation()
        welcome()
        showTab(claude = false)

        if (checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("askedCalendar", false)
        ) {
            prefs.edit().putBoolean("askedCalendar", true).apply()
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CALENDAR)
        }
    }

    override fun onResume() {
        super.onResume()
        face.onResume()
        clearInput()
        loadApps()
        ui.removeCallbacks(ticker)
        ui.post(ticker)
        refreshNews(force = false)
    }

    override fun onPause() {
        super.onPause()
        if (recording) stopRecording(send = false)
        if (listening) {
            recognizer?.cancel()
            listening = false
            setFace("idle")
        }
        face.onPause()
        ui.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(termuxReceiver)
        } catch (e: Exception) {
            // already unregistered
        }
        tts?.shutdown()
        recognizer?.destroy()
        face.destroy()
        io.shutdownNow()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (input.text.isNotEmpty()) clearInput()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_CALENDAR -> refreshLocal()
            REQ_MIC -> if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (micForServer) startRecording() else startVoice()
            } else {
                toast("მიკროფონის ნებართვა საჭიროა")
            }
            REQ_TERMUX -> {
                val cmd = waitingForPermission
                waitingForPermission = null
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    if (cmd != null) runShell(cmd)
                } else {
                    logTerm(SpannableStringBuilder().c(
                        "Termux-ის ნებართვა არ არის. Settings → Apps → Dev Launcher → Permissions → " +
                            "„Run commands in Termux environment\"\n", C.ERR))
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (resultCode == RESULT_OK && !text.isNullOrBlank()) {
                assistant(text)
            } else {
                setAssistant("ready", "")
                setFace("idle")
            }
        }
    }

    // ------------------------------------------------------------------ layout

    private fun applyOrientation() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        top.orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        leftCol.layoutParams = if (land) LinearLayout.LayoutParams(0, match, 0.36f)
        else LinearLayout.LayoutParams(match, 0, 0.42f)
        val rp = if (land) LinearLayout.LayoutParams(0, match, 0.64f)
        else LinearLayout.LayoutParams(match, 0, 0.58f)
        if (land) rp.marginStart = dp(24) else rp.topMargin = dp(16)
        rightCol.layoutParams = rp
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    // ------------------------------------------------------------------ input routing

    private fun onInputChanged(text: String) {
        val t = text.trim()
        if (t.isEmpty() || t.startsWith("$") || t.startsWith("?") || t.startsWith(":")) {
            results.visibility = View.GONE
            terminal.visibility = View.VISIBLE
            adapter.update(emptyList())
            return
        }
        val q = t.lowercase(Locale.ROOT)
        val nq = norm(translit(t))
        adapter.update(apps.filter {
            it.label.lowercase(Locale.ROOT).contains(q) || it.pkg.contains(q) ||
                (nq.length >= 2 && norm(it.label).contains(nq))
        })
        terminal.visibility = View.GONE
        results.visibility = View.VISIBLE
    }

    private fun submit(raw: String) {
        val t = raw.trim()
        if (t.isEmpty()) return
        when {
            t.startsWith("$") -> {
                clearInput()
                runShell(t.removePrefix("$").trim())
            }
            t.startsWith("?") -> {
                clearInput()
                if (Config.SIMPLE_ASSISTANT) sayHello() else assistant(t.removePrefix("?").trim())
            }
            t.startsWith(":") -> {
                clearInput()
                command(t.removePrefix(":").trim().lowercase(Locale.ROOT))
            }
            else -> (adapter.items.firstOrNull() ?: findApp(t))?.let { launch(it) }
        }
    }

    private fun command(c: String) {
        when (c) {
            "config", "settings" -> openSettings()
            "clear" -> {
                termLog.clear(); claudeLog.clear(); history.clear(); renderLog()
            }
            "apps" -> showAllApps()
            "help" -> welcome()
            "voice" -> openVoicePicker()
            else -> logTerm(SpannableStringBuilder().c("უცნობი ბრძანება :$c  (:help)\n", C.ERR))
        }
    }

    private fun clearInput() {
        if (input.text.isNotEmpty()) input.setText("")
        input.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun showAllApps() {
        adapter.update(apps)
        terminal.visibility = View.GONE
        results.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ terminal / logs

    private fun welcome() {
        termLog.c("Dev Studio ${Config.VERSION}\n\n", C.BRIGHT)
            .c("ყველაფერი ქვედა ველში იწერება:\n", C.DIM)
            .c("  termux        ", C.ACCENT).c("აპის სახელი → Enter ან შეეხეთ შედეგს\n", C.FG)
            .c("  \$ ls         ", C.ACCENT).c("ბრძანება Termux-ში\n", C.FG)
            .c("  მიკროფონი     ", C.ACCENT).c("ასისტენტი მოგესალმებათ და დროს გეტყვით\n", C.FG)
            .c("  :config       ", C.ACCENT).c("პარამეტრები · :voice ხმა · :apps ყველა აპი · :clear\n\n", C.FG)
            .c("სიახლეები ქვემოთაა: შეეხეთ სტატიას გასახსნელად,\n", C.DIM)
            .c("წყაროს ღილაკით გაფილტრეთ, დროზე შეხებით განაახლეთ.\n\n", C.DIM)
        renderLog()
    }

    private fun showTab(claude: Boolean) {
        showingClaude = claude
        tabClaude.setBackgroundResource(if (claude) R.drawable.tab_active else 0)
        tabTermux.setBackgroundResource(if (claude) 0 else R.drawable.tab_active)
        tabClaude.setTextColor(if (claude) C.BRIGHT else C.DIM)
        tabTermux.setTextColor(if (claude) C.DIM else C.BRIGHT)
        cwdText.text = if (claude) {
            if (Config.SIMPLE_ASSISTANT) "offline" else prefs.getString("model", Config.CLAUDE_MODEL)
        } else {
            Termux.prettyPath(cwd)
        }
        renderLog()
    }

    private fun renderLog() {
        trim(termLog)
        trim(claudeLog)
        termText.text = SpannableStringBuilder(if (showingClaude) claudeLog else termLog)
        termScroll.post { termScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun trim(sb: SpannableStringBuilder) {
        val max = 20_000
        if (sb.length > max) sb.delete(0, sb.length - max)
    }

    private fun logTerm(s: CharSequence) {
        termLog.append(s)
        if (showingClaude) showTab(claude = false) else renderLog()
    }

    private fun logClaude(s: CharSequence) {
        claudeLog.append(s)
        if (!showingClaude) showTab(claude = true) else renderLog()
    }

    // ------------------------------------------------------------------ termux

    private fun runShell(cmd: String) {
        if (cmd.isEmpty()) return
        val prompt = SpannableStringBuilder().c("${Termux.prettyPath(cwd)} $ ", C.DIM).c("$cmd\n", C.BRIGHT)
        if (!Termux.isInstalled(this)) {
            logTerm(prompt.c("Termux დაყენებული არ არის (F-Droid ან GitHub).\n", C.ERR))
            return
        }
        if (checkSelfPermission(Termux.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            waitingForPermission = cmd
            requestPermissions(arrayOf(Termux.PERMISSION), REQ_TERMUX)
            return
        }
        logTerm(prompt)

        val isCd = cmd == "cd" || cmd.startsWith("cd ")
        val script = if (isCd) {
            val target = cmd.removePrefix("cd").trim().ifEmpty { "~" }
            "cd ${Termux.quote(cwd)} && cd $target && pwd"
        } else {
            "cd ${Termux.quote(cwd)} 2>/dev/null || cd ~; $cmd"
        }
        val id = cmdId++
        pendingCmds[id] = cmd to isCd
        try {
            Termux.run(this, script, id)
        } catch (e: Exception) {
            pendingCmds.remove(id)
            logTerm(SpannableStringBuilder().c("ვერ გაეშვა: ${e.message}\n", C.ERR))
        }
    }

    private fun onTermuxResult(intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        val (_, isCd) = pendingCmds.remove(id) ?: ("" to false)
        val b = intent.getBundleExtra(Termux.RESULT_BUNDLE)
        if (b == null) {
            logTerm(SpannableStringBuilder().c("Termux-მა პასუხი არ დააბრუნა\n", C.ERR))
            return
        }
        val out = b.getString(Termux.STDOUT).orEmpty()
        val err = b.getString(Termux.STDERR).orEmpty()
        val code = b.getInt(Termux.EXIT_CODE, 0)
        val errMsg = b.getString(Termux.ERRMSG)
        val sb = SpannableStringBuilder()

        if (!errMsg.isNullOrBlank()) {
            sb.c(errMsg.trim() + "\n", C.ERR)
            if (errMsg.contains("allow-external-apps")) {
                sb.c("Termux-ში გაუშვით:\n", C.DIM)
                    .c("echo \"allow-external-apps=true\" >> ~/.termux/termux.properties\n", C.FG)
            }
        }
        if (isCd && code == 0 && out.isNotBlank()) {
            cwd = out.trim().lines().last()
            prefs.edit().putString("cwd", cwd).apply()
            cwdText.text = Termux.prettyPath(cwd)
        } else if (out.isNotEmpty()) {
            sb.c(out.take(8000).trimEnd() + "\n", C.FG)
        }
        if (err.isNotEmpty()) sb.c(err.take(4000).trimEnd() + "\n", C.ERR)
        if (code != 0) sb.c("[exit $code]\n", C.FAINT)
        logTerm(sb)
    }

    // ------------------------------------------------------------------ claude

    private fun askClaude(question: String) {
        if (question.isEmpty() || claudeBusy) return
        val key = prefs.getString("apiKey", "").orEmpty()
        if (key.isBlank()) {
            reply("I can't answer that offline. Add a Claude API key in :config for questions.")
            return
        }
        if (!isOnline()) {
            reply("I need an internet connection for that question.")
            return
        }
        claudeBusy = true
        setFace("think")
        setAssistant("thinking", "„$question\"")
        history.add(Claude.Msg("user", question))
        while (history.size > 12) history.removeAt(0)
        val snapshot = ArrayList(history)
        val model = prefs.getString("model", Config.CLAUDE_MODEL).orEmpty().ifBlank { Config.CLAUDE_MODEL }

        io.execute {
            val result = try {
                Result.success(Claude.ask(key, model, snapshot))
            } catch (e: Exception) {
                Result.failure(e)
            }
            ui.post {
                claudeBusy = false
                result.onSuccess { answer ->
                    history.add(Claude.Msg("assistant", answer))
                    reply(answer, who = "claude")
                }.onFailure { e ->
                    if (history.isNotEmpty()) history.removeAt(history.size - 1)
                    logClaude(SpannableStringBuilder().c("შეცდომა: ${e.message}\n\n", C.ERR))
                    setAssistant("error", e.message.orEmpty())
                    setFace("idle")
                }
            }
        }
    }

    private fun speak(text: String) {
        val t = tts
        val georgian = text.any { it in '\u10A0'..'\u10FF' }
        if (t != null && !georgian && prefs.getBoolean("speak", true)) {
            t.speak(text.take(500), TextToSpeech.QUEUE_FLUSH, null, "ans")
        } else {
            setFace("talk")
            ui.postDelayed({ setFace("idle") }, 2500)
        }
    }

    /** Built-in speech recognition (no Google pop-up). Falls back to online if offline is unavailable. */
    private fun startVoice(preferOffline: Boolean = !prefs.getBoolean("listenGeorgian", false)) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micForServer = false
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            startVoiceIntent()
            return
        }
        stopPlayback()
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        val lang = if (prefs.getBoolean("listenGeorgian", false)) "ka-GE" else Config.SPEECH_LANG
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                setFace("listen")
                setAssistant("listening", "ილაპარაკეთ…")
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                setFace("think")
            }
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.let { if (it.isNotBlank()) assistSub.text = it }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onResults(results: Bundle?) {
                listening = false
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) {
                    setFace("idle")
                    setAssistant("ready", "ვერ გავიგე")
                } else {
                    assistant(text)
                }
            }
            override fun onError(error: Int) {
                listening = false
                // offline package missing → try again online
                val offlineProblem = error == SpeechRecognizer.ERROR_NETWORK ||
                    error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_SERVER ||
                    error == 12 || error == 13 // LANGUAGE_NOT_SUPPORTED / LANGUAGE_UNAVAILABLE
                if (preferOffline && offlineProblem && isOnline()) {
                    ui.post { startVoice(preferOffline = false) }
                    return
                }
                setFace("idle")
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ვერ გავიგე, სცადეთ ისევ"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ინტერნეტი საჭიროა (ან ჩამოტვირთეთ ოფლაინ პაკეტი)"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "მიკროფონის ნებართვა საჭიროა"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ამომცნობი დაკავებულია, სცადეთ ისევ"
                    12, 13 -> "ამ ენის პაკეტი არ არის ჩამოტვირთული"
                    else -> "ხმის ამოცნობის შეცდომა ($error)"
                }
                setAssistant("ready", msg)
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        recognizer = r
        listening = true
        setFace("listen")
        setAssistant("listening", "…")
        r.startListening(i)
    }

    private fun stopVoice() {
        recognizer?.stopListening()
    }

    /** Old way: the system voice dialog (used only if no recognition service is found). */
    private fun startVoiceIntent() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE,
                if (prefs.getBoolean("listenGeorgian", false)) "ka-GE" else Config.SPEECH_LANG)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_VOICE)
        } catch (e: Exception) {
            setFace("idle")
            setAssistant("ready", "ხმის ამომცნობი ვერ მოიძებნა")
            toast("დააყენეთ ან განაახლეთ Google app / Speech Recognition & Synthesis")
        }
    }

    private fun setAssistant(state: String, sub: String) {
        assistTitle.text = "assistant · $state"
        assistSub.text = sub
    }

    private fun setFace(state: String) {
        face.evaluateJavascript("setState('$state')", null)
    }


    // ------------------------------------------------------------------ "open X" by voice or text

    /** Finds an app by name; understands Georgian spelling of Latin names (ტერმუქსი → termux). */
    private fun findApp(query: String): App? {
        val q = norm(translit(query))
        if (q.isEmpty()) return null
        val candidates = listOf(q, q.removeSuffix("i"), q.removeSuffix("s"), q.removeSuffix("is"))
            .filter { it.length >= 2 }.distinct()
        var best: App? = null
        var bestScore = 0
        for (app in apps) {
            val names = listOf(norm(app.label), norm(Config.SHORT_NAMES[app.pkg] ?: ""),
                norm(app.pkg.substringAfterLast('.')), norm(translit(app.label)))
            for (n in names) {
                if (n.isEmpty()) continue
                for (c in candidates) {
                    val score = when {
                        n == c -> 100
                        n.startsWith(c) -> 80
                        n.contains(c) -> 60
                        c.contains(n) && n.length >= 3 -> 50
                        else -> 0
                    } + c.length
                    if (score > bestScore && score > c.length) {
                        bestScore = score
                        best = app
                    }
                }
            }
        }
        return best
    }

    private fun norm(s: String): String = s.lowercase(Locale.ROOT)
        .replace("x", "ks").replace("ph", "p").replace("f", "p")
        .replace("c", "k").replace("q", "k").replace("w", "v").replace("y", "i")
        .filter { it in 'a'..'z' || it in '0'..'9' }

    private fun translit(s: String): String {
        val map = mapOf(
            'ა' to "a", 'ბ' to "b", 'გ' to "g", 'დ' to "d", 'ე' to "e", 'ვ' to "v", 'ზ' to "z",
            'თ' to "t", 'ი' to "i", 'კ' to "k", 'ლ' to "l", 'მ' to "m", 'ნ' to "n", 'ო' to "o",
            'პ' to "p", 'ჟ' to "zh", 'რ' to "r", 'ს' to "s", 'ტ' to "t", 'უ' to "u", 'ფ' to "p",
            'ქ' to "k", 'ღ' to "gh", 'ყ' to "k", 'შ' to "sh", 'ჩ' to "ch", 'ც' to "ts", 'ძ' to "dz",
            'წ' to "ts", 'ჭ' to "ch", 'ხ' to "kh", 'ჯ' to "j", 'ჰ' to "h",
        )
        val sb = StringBuilder()
        for (ch in s) sb.append(map[ch] ?: ch.toString())
        return sb.toString()
    }


    // ------------------------------------------------------------------ assistant

    /** Voice or "?" input: offline commands first, Claude only for real questions. */
    private fun assistant(text: String) {
        if (text.isBlank()) return
        logClaude(SpannableStringBuilder().c("you › ", C.DIM).c("$text\n", C.BRIGHT))
        val action = Commands.parse(text)
        if (action is Action.Ask && serverReady()) {
            sendText(text)
        } else {
            perform(action)
        }
    }

    /** Executes one action on the tablet. */
    private fun perform(a: Action) {
        when (a) {
            is Action.Open -> openByName(a.name)
            Action.Battery -> {
                val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
                val st = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
                reply("Battery is at $pct percent" + if (charging) ", charging." else ".")
            }
            Action.Time -> reply("It's " + SimpleDateFormat("h:mm a", Locale.US).format(Date()) + ".")
            Action.Date -> reply("Today is " + SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date()) + ".")
            Action.Weather -> {
                val w = lastWeather
                val city = prefs.getString("city", Config.CITY).orEmpty()
                if (w == null) {
                    refreshFeeds(force = true)
                    reply("I don't have the weather yet. Try again in a moment.")
                } else {
                    val place = if (city == Config.CITY) "Tbilisi" else city
                    reply("It's ${w.temp} degrees and ${Feeds.skyEn(w.code)} in $place.")
                }
            }
            Action.Rate -> {
                val r = lastRate
                if (r == null) {
                    refreshFeeds(force = true)
                    reply("I don't have the exchange rate yet. Try again in a moment.")
                } else {
                    reply("One dollar is " + String.format(Locale.US, "%.2f", r) + " lari, official National Bank rate.")
                }
            }
            Action.Schedule -> tellSchedule()
            Action.Help -> reply(Commands.helpText())
            is Action.Alarm -> {
                val i = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, a.hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, a.minute)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, a.hour); set(Calendar.MINUTE, a.minute) }
                val label = SimpleDateFormat("h:mm a", Locale.US).format(cal.time)
                if (safeStart(i)) reply("Alarm set for $label.") else reply("I couldn't set the alarm.")
            }
            is Action.Timer -> {
                val i = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, a.seconds)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                if (safeStart(i)) reply("Timer set for ${durationText(a.seconds)}.") else reply("I couldn't start the timer.")
            }
            is Action.Torch -> setTorch(a.on ?: !torchOn)
            is Action.Volume -> {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val dir = when (a.dir) {
                    1 -> AudioManager.ADJUST_RAISE
                    -1 -> AudioManager.ADJUST_LOWER
                    else -> AudioManager.ADJUST_TOGGLE_MUTE
                }
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
                val msg = when (a.dir) {
                    1 -> "Volume up."
                    -1 -> "Volume down."
                    else -> "Muted."
                }
                reply(msg, speakIt = a.dir != 0)
            }
            is Action.Media -> {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, a.key))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, a.key))
                reply("Done.", speakIt = false)
            }
            is Action.SettingsPage -> {
                val i = when (a.kind) {
                    "wifi" -> if (Build.VERSION.SDK_INT >= 29) Intent(android.provider.Settings.Panel.ACTION_WIFI)
                    else Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
                    "bluetooth" -> Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)
                    "display" -> Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS)
                    "sound" -> Intent(android.provider.Settings.ACTION_SOUND_SETTINGS)
                    "battery" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
                    else -> Intent(android.provider.Settings.ACTION_SETTINGS)
                }
                if (safeStart(i)) reply("Opening ${a.kind} settings.") else reply("I couldn't open that.")
            }
            is Action.Shell -> {
                reply("Running it in Termux.", speakIt = false)
                runShell(a.cmd)
            }
            is Action.WebSearch -> {
                val i = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, a.query)
                if (safeStart(i)) reply("Searching for ${a.query}.") else reply("I couldn't open a browser.")
            }
            is Action.Ask -> askClaude(a.text)
        }
    }

    /** Shows the answer in the claude tab, on the assistant bar and says it out loud. */
    private fun reply(text: String, who: String = "assistant", speakIt: Boolean = true) {
        if (quiet) {
            logClaude(SpannableStringBuilder().c("  · $text\n", C.FAINT))
            return
        }
        logClaude(SpannableStringBuilder().c("$who › ", C.ACCENT).c("$text\n\n", C.FG))
        setAssistant("ready", text)
        if (speakIt) speak(text) else setFace("idle")
    }

    private fun durationText(sec: Int): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        val parts = mutableListOf<String>()
        if (h > 0) parts += "$h hour" + if (h > 1) "s" else ""
        if (m > 0) parts += "$m minute" + if (m > 1) "s" else ""
        if (s > 0) parts += "$s second" + if (s > 1) "s" else ""
        return parts.joinToString(" ")
    }

    /** Opens an app by a generic word ("camera") or by its name ("termux"). */
    private fun openByName(name: String) {
        val kind = Commands.generic[name]
        if (kind != null) {
            val ok = when (kind) {
                "camera" -> safeStart(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
                "calculator" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)) ||
                    openApp(findApp("calculator"))
                "gallery" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)) ||
                    openApp(findApp("gallery"))
                "browser" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER))
                "music" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC)) ||
                    openApp(findApp("music"))
                "calendar" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR))
                "contacts" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS))
                "messages" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING))
                "maps" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MAPS))
                "email" -> safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL))
                "files" -> (Build.VERSION.SDK_INT >= 29 &&
                    safeStart(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_FILES))) ||
                    openApp(findApp("my files")) || openApp(findApp("files"))
                "clock" -> safeStart(Intent(AlarmClock.ACTION_SHOW_ALARMS))
                "settings" -> safeStart(Intent(android.provider.Settings.ACTION_SETTINGS))
                "store" -> openApp(apps.firstOrNull { it.pkg == "com.android.vending" }) || openApp(findApp("galaxy store"))
                else -> false
            }
            if (ok) {
                reply("Opening $name.", speakIt = false)
                return
            }
        }
        val app = findApp(name)
        if (app != null && openApp(app)) {
            reply("Opening ${app.label}.", speakIt = false)
        } else {
            reply("I couldn't find an app called $name.")
        }
    }

    private fun openApp(app: App?): Boolean {
        if (app == null) return false
        val i = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(app.pkg, app.cls)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (safeStart(i)) return true
        val fallback = packageManager.getLaunchIntentForPackage(app.pkg) ?: return false
        return safeStart(fallback)
    }

    private fun setTorch(on: Boolean) {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            if (id == null) {
                reply("This tablet has no flashlight.")
                return
            }
            cm.setTorchMode(id, on)
            torchOn = on
            reply(if (on) "Flashlight on." else "Flashlight off.", speakIt = false)
        } catch (e: Exception) {
            reply("I couldn't switch the flashlight.")
        }
    }

    private fun tellSchedule() {
        if (checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CALENDAR)
            reply("Please allow calendar access first.")
            return
        }
        io.execute {
            val now = System.currentTimeMillis()
            val end = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
            }.timeInMillis
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, now)
            ContentUris.appendId(builder, end)
            val items = mutableListOf<String>()
            try {
                contentResolver.query(
                    builder.build(),
                    arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN),
                    "${CalendarContract.Instances.ALL_DAY} = 0", null,
                    "${CalendarContract.Instances.BEGIN} ASC",
                )?.use { c ->
                    val f = SimpleDateFormat("h:mm a", Locale.US)
                    while (c.moveToNext() && items.size < 4) {
                        items += "${c.getString(0) ?: "an event"} at ${f.format(Date(c.getLong(1)))}"
                    }
                }
            } catch (e: Exception) {
                // ignore
            }
            ui.post {
                reply(if (items.isEmpty()) "Nothing else on your calendar today."
                else "Coming up: " + items.joinToString("; ") + ".")
            }
        }
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }



    // ------------------------------------------------------------------ simple assistant

    /** For now the assistant only greets and tells the time. */
    private fun sayHello() {
        val now = Date()
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when (h) {
            in 5..11 -> "Good morning."
            in 12..17 -> "Good afternoon."
            in 18..22 -> "Good evening."
            else -> "It's late."
        }
        val time = SimpleDateFormat("h:mm a", Locale.US).format(now)
        val text = "Hello! $part It's $time."
        logClaude(SpannableStringBuilder().c("assistant › ", C.ACCENT).c("$text\n\n", C.FG))
        setAssistant("ready", text)
        speak(text)
    }

    // ------------------------------------------------------------------ news

    private fun loadNewsCache() {
        try {
            val f = File(filesDir, "news.json")
            if (f.exists()) {
                newsItems = News.fromJson(f.readText())
                newsAt = prefs.getLong("newsAt", 0L)
            }
        } catch (e: Exception) {
            // ignore broken cache
        }
    }

    private fun refreshNews(force: Boolean) {
        if (newsLoading) return
        if (!force && System.currentTimeMillis() - newsAt < 20 * 60 * 1000L && newsItems.isNotEmpty()) return
        if (!isOnline()) {
            newsStatus.text = "offline"
            return
        }
        newsLoading = true
        newsStatus.text = "იტვირთება…"
        io.execute {
            val (items, failed) = News.fetchAll()
            ui.post {
                newsLoading = false
                newsFailed = failed
                if (items.isNotEmpty()) {
                    newsItems = items
                    newsAt = System.currentTimeMillis()
                    prefs.edit().putLong("newsAt", newsAt).apply()
                    try {
                        File(filesDir, "news.json").writeText(News.toJson(items))
                    } catch (e: Exception) {
                        // ignore
                    }
                    renderNews()
                    newsScroll.scrollTo(0, 0)
                } else {
                    newsStatus.text = "ვერ ჩაიტვირთა"
                }
            }
        }
    }

    private fun renderNewsChips() {
        newsChips.removeAllViews()
        val all = listOf<Pair<String?, String>>(null to "ყველა") + News.SOURCES.map { it.id to it.name }
        for ((id, name) in all) {
            val active = newsFilter == id
            val chip = TextView(this).apply {
                val sb = SpannableStringBuilder()
                if (id != null) sb.c("● ", Color.parseColor(News.byId[id]?.color ?: "#FFFFFF"))
                sb.c(name, if (active) C.BRIGHT else C.DIM)
                text = sb
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), 0)
                setBackgroundResource(if (active) R.drawable.chip_active else R.drawable.chip)
                setOnClickListener {
                    newsFilter = id
                    renderNewsChips()
                    renderNews()
                    newsScroll.scrollTo(0, 0)
                }
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28))
            lp.marginEnd = dp(6)
            newsChips.addView(chip, lp)
        }
    }

    private fun renderNews() {
        newsRow.removeAllViews()
        newsAgeViews.clear()
        val list = newsItems.filter { newsFilter == null || it.source == newsFilter }.take(30)
        if (list.isEmpty()) {
            newsRow.addView(TextView(this).apply {
                text = if (newsLoading) "იტვირთება…" else "სიახლეები ჯერ არ არის. შეეხეთ ზემოთ დროს განახლებისთვის."
                setTextColor(C.FAINT)
                textSize = 13f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), 0, 0, 0)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        }
        for (item in list) newsRow.addView(newsCard(item))
        updateNewsAges()
    }

    private fun newsCard(item: News.Item): View {
        val src = News.byId[item.source]
        val color = Color.parseColor(src?.color ?: "#FFFFFF")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.news_card)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            contentDescription = item.title
            setOnClickListener { safeStart(Intent(Intent.ACTION_VIEW, Uri.parse(item.link))) }
        }
        val meta = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        newsAgeViews += meta to item
        val accent = View(this).apply { setBackgroundColor(color) }
        val title = TextView(this).apply {
            text = item.title
            textSize = 15f
            setTextColor(C.BRIGHT)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.15f)
        }
        val read = TextView(this).apply {
            text = "read  →"
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(C.FAINT)
            gravity = Gravity.END
        }
        card.addView(meta)
        card.addView(accent, LinearLayout.LayoutParams(dp(22), dp(2)).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })
        card.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        card.addView(read, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.layoutParams = LinearLayout.LayoutParams(dp(280), LinearLayout.LayoutParams.MATCH_PARENT).apply {
            marginEnd = dp(10)
        }
        return card
    }

    /** "The Verge · 12 წთ" — refreshed every 30 s by the ticker. */
    private fun updateNewsAges() {
        for ((tv, item) in newsAgeViews) {
            val src = News.byId[item.source]
            tv.text = SpannableStringBuilder()
                .c("● ", Color.parseColor(src?.color ?: "#FFFFFF"))
                .c(src?.name ?: item.source, C.DIM)
                .c("  ·  " + ago(item.time), C.FAINT)
        }
        if (!newsLoading) {
            newsStatus.text = when {
                newsAt == 0L -> "განახლება ↻"
                newsFailed > 0 -> "${ago(newsAt)} · ${News.SOURCES.size - newsFailed}/${News.SOURCES.size} ↻"
                else -> "${ago(newsAt)} ↻"
            }
        }
    }

    private fun ago(t: Long): String {
        if (t <= 0L) return "—"
        val m = (System.currentTimeMillis() - t) / 60_000
        return when {
            m < 1 -> "ახლა"
            m < 60 -> "$m წთ"
            m < 24 * 60 -> "${m / 60} სთ"
            else -> "${m / (24 * 60)} დღ"
        }
    }

    // ------------------------------------------------------------------ own voice server

    private fun serverReady(): Boolean =
        prefs.getString("serverUrl", "").orEmpty().isNotBlank() &&
            prefs.getString("serverToken", "").orEmpty().isNotBlank() && isOnline()

    private fun deviceId(): String {
        prefs.getString("deviceId", null)?.let { return it }
        val id = UUID.randomUUID().toString()
        prefs.edit().putString("deviceId", id).apply()
        return id
    }

    /** Small context the server passes to Claude. */
    private fun deviceContext(): JSONObject {
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return JSONObject()
            .put("local_time", SimpleDateFormat("EEEE yyyy-MM-dd HH:mm", Locale.US).format(Date()))
            .put("timezone", java.util.TimeZone.getDefault().id)
            .put("battery_percent", if (level >= 0 && scale > 0) level * 100 / scale else null)
            .put("next_event", nextEventLine.ifEmpty { null })
            .put("city", prefs.getString("city", Config.CITY))
    }

    private fun onMic() {
        if (Config.SIMPLE_ASSISTANT) {
            sayHello()
            return
        }
        when {
            recording -> stopRecording(send = true)
            listening -> stopVoice()
            serverReady() -> {
                micForServer = true
                startRecording()
            }
            else -> startVoice()
        }
    }

    private fun startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        stopPlayback()
        val f = File(cacheDir, "speech.m4a")
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16000)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(48000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            r.release()
            toast("მიკროფონი ვერ ჩაირთო")
            return
        }
        recorder = r
        recordFile = f
        recording = true
        heard = false
        recStart = SystemClock.elapsedRealtime()
        lastLoud = recStart
        setFace("listen")
        setAssistant("listening", "ილაპარაკეთ… (შეხებით დასრულება)")
        ui.postDelayed(levelWatcher, 150)
    }

    /** Stops by itself after ~1.3 s of silence. */
    private val levelWatcher = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            val amp = try { r.maxAmplitude } catch (e: Exception) { 0 }
            val now = SystemClock.elapsedRealtime()
            if (amp > 1800) {
                heard = true
                lastLoud = now
            }
            val elapsed = now - recStart
            when {
                heard && now - lastLoud > 1300 -> stopRecording(send = true)
                !heard && elapsed > 6000 -> stopRecording(send = false)
                elapsed > 15000 -> stopRecording(send = true)
                else -> ui.postDelayed(this, 100)
            }
        }
    }

    private fun stopRecording(send: Boolean) {
        ui.removeCallbacks(levelWatcher)
        val r = recorder ?: return
        recorder = null
        recording = false
        val ok = try {
            r.stop()
            true
        } catch (e: Exception) {
            false // too short
        }
        r.release()
        val f = recordFile
        if (!send || !ok || f == null || !f.exists()) {
            setFace("idle")
            setAssistant("ready", if (send) "ვერაფერი გავიგე" else "")
            return
        }
        val bytes = f.readBytes()
        setFace("think")
        setAssistant("thinking", "")
        val url = prefs.getString("serverUrl", "").orEmpty()
        val token = prefs.getString("serverToken", "").orEmpty()
        val ctx = deviceContext()
        val id = deviceId()
        io.execute {
            val res = runCatching { VoiceServer.assistAudio(url, token, id, bytes, ctx) }
            ui.post { handleServerReply(res, logTranscript = true) }
        }
    }

    private fun sendText(text: String) {
        setFace("think")
        setAssistant("thinking", "„$text\"")
        val url = prefs.getString("serverUrl", "").orEmpty()
        val token = prefs.getString("serverToken", "").orEmpty()
        val ctx = deviceContext()
        val id = deviceId()
        io.execute {
            val res = runCatching { VoiceServer.assistText(url, token, id, text, ctx) }
            ui.post { handleServerReply(res, logTranscript = false) }
        }
    }

    private fun handleServerReply(res: Result<VoiceServer.Reply>, logTranscript: Boolean) {
        res.onSuccess { r ->
            if (r.transcript.isBlank()) {
                setFace("idle")
                setAssistant("ready", "ვერაფერი გავიგე")
                return@onSuccess
            }
            if (logTranscript) logClaude(SpannableStringBuilder().c("you › ", C.DIM).c("${r.transcript}\n", C.BRIGHT))
            quiet = true
            try {
                for (i in 0 until r.actions.length()) {
                    VoiceServer.toAction(r.actions.getJSONObject(i))?.let { perform(it) }
                }
            } finally {
                quiet = false
            }
            logClaude(SpannableStringBuilder().c("assistant › ", C.ACCENT).c("${r.reply}\n\n", C.FG))
            setAssistant("ready", r.reply)
            val audio = r.audio
            if (audio != null && prefs.getBoolean("speak", true)) playAudio(audio) else speak(r.reply)
        }.onFailure { e ->
            logClaude(SpannableStringBuilder().c("სერვერი: ${e.message}\n\n", C.ERR))
            setAssistant("error", e.message.orEmpty())
            setFace("idle")
        }
    }

    private fun playAudio(bytes: ByteArray) {
        stopPlayback()
        val f = File(cacheDir, "reply.mp3")
        f.writeBytes(bytes)
        val p = MediaPlayer()
        try {
            p.setDataSource(f.absolutePath)
            p.setOnPreparedListener {
                setFace("talk")
                it.start()
            }
            p.setOnCompletionListener {
                setFace("idle")
                it.release()
                if (player === it) player = null
            }
            p.setOnErrorListener { mp, _, _ ->
                setFace("idle")
                mp.release()
                if (player === mp) player = null
                true
            }
            p.prepareAsync()
            player = p
        } catch (e: Exception) {
            p.release()
            setFace("idle")
        }
    }

    private fun stopPlayback() {
        player?.let {
            try {
                it.stop()
            } catch (e: Exception) {
                // not started yet
            }
            it.release()
        }
        player = null
        tts?.stop()
    }

    // ------------------------------------------------------------------ voice (TTS)

    private fun englishVoices(): List<Voice> =
        (tts?.voices ?: emptySet())
            .filter { it.locale.language == "en" && !it.isNetworkConnectionRequired }
            .sortedWith(compareBy<Voice>({ !isFemaleGuess(it.name) }, { it.locale.country != "US" }, { it.name }))

    /** Samsung names female voices "...SMTf..", Google uses ids like -sfg/-tpf/-iob/-tpc. */
    private fun isFemaleGuess(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        return listOf("smtf", "female", "-sfg", "-tpf", "-iob", "-tpc", "-cxx").any { n.contains(it) }
    }

    private fun applyVoice() {
        val t = tts ?: return
        t.setLanguage(Locale.US)
        val saved = prefs.getString("voice", null)
        val voices = englishVoices()
        val v = voices.firstOrNull { it.name == saved } ?: voices.firstOrNull()
        if (v != null) t.setVoice(v)
        t.setPitch(1.05f)
    }

    private fun openVoicePicker() {
        val t = tts
        val voices = englishVoices()
        if (t == null || voices.isEmpty()) {
            toast("ინგლისური ხმა ვერ ვიპოვე. Settings → General management → Text-to-speech-ში ჩამოტვირთეთ")
            return
        }
        val labels = voices.map { (if (isFemaleGuess(it.name)) "♀  " else "     ") + it.name }.toTypedArray()
        var chosen = voices.indexOfFirst { it.name == prefs.getString("voice", null) }
        AlertDialog.Builder(this, R.style.Theme_DevLauncher_Dialog)
            .setTitle("ხმის არჩევა (შეეხეთ მოსასმენად)")
            .setSingleChoiceItems(labels, chosen) { _, which ->
                chosen = which
                t.setVoice(voices[which])
                t.speak("Hi, I'm your assistant. How can I help?", TextToSpeech.QUEUE_FLUSH, null, "test")
            }
            .setPositiveButton("შენახვა") { _, _ ->
                if (chosen >= 0) prefs.edit().putString("voice", voices[chosen].name).apply()
                applyVoice()
            }
            .setNegativeButton("გაუქმება") { _, _ -> applyVoice() }
            .show()
    }

    // ------------------------------------------------------------------ settings

    private fun openSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        fun field(label: String, key: String, def: String, secret: Boolean = false, show: Boolean = true): EditText {
            box.addView(TextView(this).apply {
                visibility = if (show) View.VISIBLE else View.GONE
                text = label
                textSize = 12f
                setTextColor(C.DIM)
                setPadding(0, dp(12), 0, 0)
            })
            val e = EditText(this).apply {
                setText(prefs.getString(key, def))
                setSingleLine(true)
                typeface = Typeface.MONOSPACE
                textSize = 14f
                inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                visibility = if (show) View.VISIBLE else View.GONE
            }
            box.addView(e)
            return e
        }
        val serverUrl = field("ჩემი სერვერი (https://assistant.example.com)", "serverUrl", "", show = !Config.SIMPLE_ASSISTANT)
        val serverToken = field("სერვერის token (APP_TOKEN)", "serverToken", "", secret = true, show = !Config.SIMPLE_ASSISTANT)
        val apiKey = field("Claude API გასაღები (სერვერის გარეშე)", "apiKey", "", secret = true, show = !Config.SIMPLE_ASSISTANT)
        val model = field("Claude მოდელი", "model", Config.CLAUDE_MODEL, show = !Config.SIMPLE_ASSISTANT)
        val ghUser = field("GitHub მომხმარებელი", "ghUser", "", show = !Config.SIMPLE_ASSISTANT)
        val ghToken = field("GitHub token (არასავალდებულო)", "ghToken", "", secret = true, show = !Config.SIMPLE_ASSISTANT)
        val city = field("ქალაქი", "city", Config.CITY)
        val lat = field("განედი (lat)", "lat", Config.LAT.toString())
        val lon = field("გრძედი (lon)", "lon", Config.LON.toString())
        val speakBox = android.widget.CheckBox(this).apply {
            text = "პასუხების ხმამაღლა წაკითხვა"
            isChecked = prefs.getBoolean("speak", true)
        }
        val lowBox = android.widget.CheckBox(this).apply {
            text = "ენერგიის დაზოგვა (სახის მსუბუქი ანიმაცია)"
            isChecked = prefs.getBoolean("lowPower", false)
        }
        val kaBox = android.widget.CheckBox(this).apply {
            text = "მოსმენა ქართულად (ნაგულისხმევად ინგლისური, ოფლაინ)"
            isChecked = prefs.getBoolean("listenGeorgian", false)
        }
        val voiceBtn = TextView(this).apply {
            text = "♀  ხმის არჩევა…"
            textSize = 15f
            setTextColor(C.ACCENT)
            setPadding(0, dp(14), 0, dp(6))
            setOnClickListener { openVoicePicker() }
        }
        box.addView(voiceBtn)
        box.addView(speakBox)
        if (!Config.SIMPLE_ASSISTANT) box.addView(kaBox)
        box.addView(lowBox)

        AlertDialog.Builder(this, R.style.Theme_DevLauncher_Dialog)
            .setTitle("Dev Studio · პარამეტრები")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("შენახვა") { _, _ ->
                prefs.edit()
                    .putString("serverUrl", serverUrl.text.toString().trim().trimEnd('/'))
                    .putString("serverToken", serverToken.text.toString().trim())
                    .putString("apiKey", apiKey.text.toString().trim())
                    .putString("model", model.text.toString().trim().ifBlank { Config.CLAUDE_MODEL })
                    .putString("ghUser", ghUser.text.toString().trim())
                    .putString("ghToken", ghToken.text.toString().trim())
                    .putString("city", city.text.toString().trim().ifBlank { Config.CITY })
                    .putString("lat", lat.text.toString().trim())
                    .putString("lon", lon.text.toString().trim())
                    .putBoolean("speak", speakBox.isChecked)
                    .putBoolean("lowPower", lowBox.isChecked)
                    .putBoolean("listenGeorgian", kaBox.isChecked)
                    .apply()
                if (lowBox.isChecked) face.evaluateJavascript("setLow(true)", null) else face.reload()
                refreshFeeds(force = true)
                if (showingClaude) showTab(claude = true)
                toast("შენახულია")
            }
            .setNegativeButton("გაუქმება", null)
            .show()
    }

    // ------------------------------------------------------------------ apps & favourites

    private fun loadApps() {
        io.execute {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val list = pm.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
                .sortedBy { it.label.lowercase(Locale.ROOT) }
            ui.post {
                apps = list
                renderFavorites()
            }
        }
    }

    private fun launch(app: App) {
        val i = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(app.pkg, app.cls)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (safeStart(i)) return
        val fallback = packageManager.getLaunchIntentForPackage(app.pkg)
        if (fallback != null && safeStart(fallback)) return
        toast("ვერ გაიხსნა: ${app.label}")
    }

    private fun safeStart(intent: Intent): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        false
    }

    private fun favorites(): MutableList<String> {
        val saved = prefs.getString("favs2", null)
        if (saved != null) return saved.split(",").filter { it.isNotBlank() }.toMutableList()
        val installed = apps.map { it.pkg }.toSet()
        return Config.DEFAULT_FAVORITES.filter { it in installed }
            .distinctBy { Config.SHORT_NAMES[it] ?: it }
            .take(MAX_FAVS).toMutableList()
    }

    private fun toggleFavorite(pkg: String) {
        val f = favorites()
        when {
            pkg in f -> { f.remove(pkg); toast("ამოღებულია") }
            f.size >= MAX_FAVS -> { toast("მაქსიმუმ $MAX_FAVS. ჯერ ერთი ამოიღეთ"); return }
            else -> { f.add(pkg); toast("დამაგრებულია") }
        }
        prefs.edit().putString("favs2", f.joinToString(",")).apply()
        renderFavorites()
    }

    private fun renderFavorites() {
        favRow.removeAllViews()
        val byPkg = apps.associateBy { it.pkg }
        favorites().mapNotNull { byPkg[it] }.forEach { app ->
            val short = Config.SHORT_NAMES[app.pkg] ?: app.label.lowercase(Locale.ROOT)
            favRow.addView(favButton(
                short,
                app.label,
                { launch(app) },
                { toggleFavorite(app.pkg) },
            ))
        }
        favRow.addView(favButton("apps", "ყველა აპი", { showAllApps() }, null))
    }

    private fun iconFor(name: String): Int = when (name) {
        "term" -> R.drawable.ic_app_term
        "git" -> R.drawable.ic_app_git
        "web" -> R.drawable.ic_app_web
        "files" -> R.drawable.ic_app_files
        "apps" -> R.drawable.ic_app_apps
        else -> R.drawable.ic_app_generic
    }

    private fun favButton(text: String, desc: String, click: () -> Unit, longClick: (() -> Unit)?): TextView {
        return TextView(this).apply {
            this.text = text
            setCompoundDrawablesRelativeWithIntrinsicBounds(iconFor(text), 0, 0, 0)
            compoundDrawablePadding = dp(8)
            contentDescription = desc
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setTextColor(C.FG)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setBackgroundResource(R.drawable.btn_outline)
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { click() }
            if (longClick != null) setOnLongClickListener { longClick(); true }
            layoutParams = LinearLayout.LayoutParams(dp(100), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(10)
            }
        }
    }

    // ------------------------------------------------------------------ cards

    /** Things that need no network: date, sys, next event. */
    private fun refreshLocal() {
        val ka = Locale.forLanguageTag("ka")
        dateText.text = SimpleDateFormat("EEE, d MMMM", ka).format(Date())

        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val bat = if (level >= 0 && scale > 0) level * 100 / scale else 0

        val mi = ActivityManager.MemoryInfo()
        (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        val ram = if (mi.totalMem > 0) ((mi.totalMem - mi.availMem) * 100 / mi.totalMem).toInt() else 0

        val st = StatFs(Environment.getDataDirectory().path)
        val disk = if (st.totalBytes > 0) ((st.totalBytes - st.availableBytes) * 100 / st.totalBytes).toInt() else 0

        sysText.text = SpannableStringBuilder()
            .append(bar("bat ", bat)).append("\n")
            .append(bar("ram ", ram)).append("\n")
            .append(bar("disk", disk))

        refreshNextEvent()
    }

    private fun bar(label: String, pct: Int): CharSequence {
        val n = (pct.coerceIn(0, 100) + 5) / 10
        return SpannableStringBuilder()
            .c("$label ", C.DIM)
            .c("█".repeat(n), C.FG)
            .c("░".repeat(10 - n), C.FAINT)
            .c(" ${pct}%", C.BRIGHT)
    }

    private var nextEventLine = ""

    private fun refreshNextEvent() {
        if (checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            nextEventLine = ""
            renderEnv()
            return
        }
        io.execute {
            val now = System.currentTimeMillis()
            val end = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
            }.timeInMillis
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, now)
            ContentUris.appendId(builder, end)
            var line = "—"
            try {
                contentResolver.query(
                    builder.build(),
                    arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                        CalendarContract.Instances.ALL_DAY),
                    "${CalendarContract.Instances.ALL_DAY} = 0", null,
                    "${CalendarContract.Instances.BEGIN} ASC",
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val t = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(c.getLong(1)))
                        line = "$t ${c.getString(0) ?: ""}"
                    }
                }
            } catch (e: Exception) {
                // ignore
            }
            ui.post {
                nextEventLine = line
                renderEnv()
            }
        }
    }

    private fun renderEnv() {
        envText.text = SpannableStringBuilder()
            .c(prefs.getString("city", Config.CITY).orEmpty() + " ", C.DIM).c(weatherLine + "\n", C.BRIGHT)
            .c("usd/gel ", C.DIM).c(rateLine + "\n", C.BRIGHT)
            .c("next ", C.DIM).c(nextEventLine.ifEmpty { "—" }, C.FG)
    }

    /** Weather, exchange rate and GitHub (every 30 min, or on tap). */
    private fun refreshFeeds(force: Boolean) {
        if (!force && System.currentTimeMillis() - lastFeedsAt < 30 * 60 * 1000L) return
        lastFeedsAt = System.currentTimeMillis()
        val lat = prefs.getString("lat", null)?.toDoubleOrNull() ?: Config.LAT
        val lon = prefs.getString("lon", null)?.toDoubleOrNull() ?: Config.LON
        val user = prefs.getString("ghUser", "").orEmpty()
        val token = prefs.getString("ghToken", "")

        io.execute {
            val wObj = try { Feeds.weather(lat, lon) } catch (e: Exception) { null }
            val rVal = try { Feeds.usdGel() } catch (e: Exception) { null }
            ui.post {
                if (wObj != null) lastWeather = wObj
                if (rVal != null) lastRate = rVal
                weatherLine = wObj?.let { "${it.temp}° ${it.sky}" } ?: "offline"
                rateLine = rVal?.let { String.format(Locale.ROOT, "%.4f", it) } ?: "n/a"
                renderEnv()
            }
        }

        if (user.isBlank()) {
            ghText.text = SpannableStringBuilder()
                .c("GitHub არ არის\n", C.DIM).c(":config ", C.ACCENT).c("დასაკავშირებლად", C.DIM)
            return
        }
        io.execute {
            val sb = SpannableStringBuilder()
            try {
                val g = Feeds.github(user, token)
                sb.c("${g.openPrs} ", C.BRIGHT).c("open PRs\n", C.DIM)
                    .c("${g.commitsToday} ", C.BRIGHT).c("commits today\n", C.DIM)
                    .c(g.lastRepo?.substringAfter('/') ?: user, C.FG)
            } catch (e: Exception) {
                sb.c("GitHub: ${e.message}", C.ERR)
            }
            ui.post { ghText.text = sb }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ search results

    inner class ResultAdapter : BaseAdapter() {
        var items: List<App> = emptyList()
            private set

        fun update(list: List<App>) {
            items = list
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView ?: layoutInflater.inflate(R.layout.item_app, parent, false)) as TextView
            val a = items[position]
            tv.text = SpannableStringBuilder()
                .c("> ", C.ACCENT)
                .c(a.label, C.FG)
                .c("   ${a.pkg}", C.FAINT)
            return tv
        }
    }

    companion object {
        private const val REQ_CALENDAR = 1
        private const val REQ_TERMUX = 2
        private const val REQ_VOICE = 3
        private const val REQ_MIC = 4
        private const val MAX_FAVS = 5
    }
}
