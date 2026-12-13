package uk.co.daim.busybeaver

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.view.View
import android.view.WindowManager
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val executor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private var engine: Engine? = null
    private val model by lazy { File(filesDir, "Qwen3-1.7B-q4.litertlm") }
    private val modelUrl = "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/87603f0ff3fe74b9b77ed0477edb773b4b596f32/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm"
    private val sha = "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        fullscreen()
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                return if (request.url.toString() == "https://busybeaver.local/index.html") {
                    WebResourceResponse("text/html", "UTF-8", assets.open("index.html"))
                } else WebResourceResponse("text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0)))
            }
        }
        web.addJavascriptInterface(Bridge(), "BeaverNative")
        setContentView(web)
        web.loadUrl("https://busybeaver.local/index.html")
    }

    private fun fullscreen() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) fullscreen() }
    private fun js(code: String) = runOnUiThread { if (!isDestroyed) web.evaluateJavascript(code, null) }
    private fun progress(id: Int, value: String) = js("window.beaverProgress($id," + JSONObject.quote(value) + ")")
    private fun result(id: Int, value: JSONObject) = js("window.beaverResult($id,$value)")
    private fun error(id: Int, value: String) = result(id, JSONObject().put("error", value))

    inner class Bridge {
        @JavascriptInterface fun breakdown(task: String, id: Int) {
            if (task.isBlank() || task.length > 150) { error(id, "Enter one short task."); return }
            if (!busy.compareAndSet(false, true)) { error(id, "Busy. Try again shortly."); return }
            runOnUiThread {
                if (model.exists()) runTask(task, id, false)
                else AlertDialog.Builder(this@MainActivity)
                    .setTitle("Set up offline AI")
                    .setMessage("Download the improved AI model once (977 MB). After that, Busy Beaver works without the internet. Use Wi-Fi if possible.")
                    .setPositiveButton("Download") { _, _ -> runTask(task, id, true) }
                    .setNegativeButton("Not now") { _, _ -> busy.set(false); error(id, "AI setup needed.") }
                    .setOnCancelListener { busy.set(false); error(id, "AI setup needed.") }
                    .show()
            }
        }
    }

    private fun download(id: Int) {
        if (filesDir.usableSpace < 1_300_000_000L) throw IllegalStateException("Not enough space for AI.")
        val temp = File(filesDir, "model.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = URL(modelUrl).openConnection() as HttpsURLConnection
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        try {
            connection.connect()
            check(connection.responseCode == 200) { "AI download failed." }
            val size = connection.contentLengthLong
            var count = 0L
            var last = -1
            connection.inputStream.use { input -> temp.outputStream().use { output ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n); digest.update(buffer, 0, n); count += n
                    val percent = if (size > 0) (count * 100 / size).toInt() else (count / 9_770_000).toInt().coerceAtMost(99)
                    if (percent != last) { last = percent; progress(id, "Downloading AI… $percent%") }
                }
            } }
            check(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == sha) { "AI download incomplete." }
            check(temp.renameTo(model)) { "Could not save AI." }
            File(filesDir, "Qwen3-0.6B.litertlm").delete()
        } finally { connection.disconnect(); if (temp.exists()) temp.delete() }
    }

    private fun runTask(task: String, id: Int, fetch: Boolean) {
        executor.execute {
            try {
                if (fetch) download(id)
                progress(id, "Thinking…")
                if (engine == null) {
                    val local = Engine(EngineConfig(modelPath = model.path, backend = Backend.CPU(), cacheDir = cacheDir.path, maxNumTokens = 2048))
                    try { local.initialize(); engine = local } catch (e: Throwable) { runCatching { local.close() }; throw e }
                }
                val ai = engine ?: error("AI not loaded")
                var answer: JSONObject? = null
                for (attempt in 0..1) {
                    val prompt = """Break down this task: """ + JSONObject.quote(task) + """
Make an ordered checklist for this exact task, not a different task.
One small concrete action per step, in practical order. Include the objects to get, where to put things, and any necessary preparation. Split broad actions into manageable parts. Use short British English commands. Use as many steps as needed, 1 to 20. Do not invent irrelevant steps or repeat actions. No combined actions, praise or explanations.
If the task is unclear, use status clarify. If unsafe for a child alone (including medicine, weapons, drugs, sexual content, illegal acts, chemicals or hot appliances), use status adult. For immediate danger use status urgent.
Return a JSON object with two keys: status and steps. Status must be ok, clarify, adult or urgent. Steps must be an array of strings; leave it empty unless status is ok.
Task to break down: """ + JSONObject.quote(task) + (if (attempt == 1) "\nOnly write steps that directly help complete this task. Do not copy a previous checklist." else "") + "\n/no_think"
                    val config = ConversationConfig(samplerConfig = SamplerConfig(topK = 20, topP = 0.8, temperature = 0.2))
                    val raw = ai.createConversation(config).use { it.sendMessage(prompt).toString() }
                    answer = runCatching { validate(raw, task) }.getOrNull()
                    if (answer != null) break
                }
                result(id, answer ?: JSONObject().put("error", "Could not get clear steps. Try again."))
            } catch (e: Throwable) { error(id, if (fetch && !model.exists()) "AI download failed. Try again." else "AI unavailable. Try again.") }
            finally { busy.set(false) }
        }
    }

    private fun validate(raw: String, task: String): JSONObject {
        val text = raw.substringAfterLast("</think>").trim()
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        require(start >= 0 && end > start)
        val obj = JSONObject(text.substring(start, end + 1))
        return when (obj.getString("status")) {
            "clarify" -> JSONObject().put("error", "Try a smaller task.")
            "adult" -> JSONObject().put("steps", JSONArray().put("Ask a trusted adult for help"))
            "urgent" -> JSONObject().put("steps", JSONArray().put("Get help from a trusted adult now"))
            "ok" -> {
                val a = obj.getJSONArray("steps"); require(a.length() in 1..20)
                val seen = mutableSetOf<String>(); val steps = JSONArray()
                val bad = Regex("\\b(and|then)\\b|[;/\\n\\r!?]|^\\d+[.)]", RegexOption.IGNORE_CASE)
                for (i in 0 until a.length()) {
                    val step = (a.get(i) as String).trim().trimEnd('.', '!')
                    require(step.isNotEmpty() && step.length <= 100 && step.split(Regex("\\s+")).size <= 14 && !bad.containsMatchIn(step) && seen.add(step.lowercase()))
                    steps.put(step)
                }
                // Reject the specific example-copying failure seen in the first build.
                val oralTask = Regex("\\b(teeth|tooth|toothbrush|toothpaste|dental|dentist|oral|mouth|brushing)\\b", RegexOption.IGNORE_CASE).containsMatchIn(task)
                val copiedExample = (0 until steps.length()).count { i ->
                    Regex("\\b(toothbrush|toothpaste|teeth)\\b", RegexOption.IGNORE_CASE).containsMatchIn(steps.getString(i))
                }
                require(oralTask || copiedExample < 3)
                JSONObject().put("steps",steps)
            }
            else -> throw IllegalArgumentException("Invalid status")
        }
    }
    override fun onDestroy() {
        executor.execute { runCatching { engine?.close() }; engine = null }
        executor.shutdown()
        web.removeJavascriptInterface("BeaverNative"); web.destroy(); super.onDestroy()
    }
}
