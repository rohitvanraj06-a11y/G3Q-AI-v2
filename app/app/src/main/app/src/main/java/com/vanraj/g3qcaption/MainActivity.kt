package com.vanraj.g3qcaption

import android.app.*
import android.content.*
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.util.DisplayMetrics
import android.view.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var geminiKeyInput: EditText
    private lateinit var tavilyKeyInput: EditText
    private val REQ_CAPTURE = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val prefs = getSharedPreferences("g3q_prefs", MODE_PRIVATE)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }
        val title = TextView(this).apply {
            text = "G3Q Live AI (Strict Position Mode)"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 24)
        }
        geminiKeyInput = EditText(this).apply {
            hint = "1. Gemini Key (AQ. ...) ahiya paste karo"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(prefs.getString("gemini_api_key", ""))
        }
        tavilyKeyInput = EditText(this).apply {
            hint = "2. Tavily Key (tvly-...) ahiya paste karo"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(prefs.getString("tavily_api_key", ""))
        }
        val overlayBtn = Button(this).apply {
            text = "1. Overlay Permission Aapo"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } else {
                    Toast.makeText(this@MainActivity, "Overlay already ON chhe!", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val startBtn = Button(this).apply {
            text = "2. Start Smart AI"
            setOnClickListener {
                val gKey = geminiKeyInput.text.toString().trim()
                val tKey = tavilyKeyInput.text.toString().trim()
                if (gKey.isEmpty() || tKey.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Gemini ane Tavily banne Key paste karo!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Pela Overlay Permission aapo!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                prefs.edit()
                    .putString("gemini_api_key", gKey)
                    .putString("tavily_api_key", tKey)
                    .apply()
                startActivityForResult(projectionManager.createScreenCaptureIntent(), REQ_CAPTURE)
            }
        }
        layout.addView(title)
        layout.addView(geminiKeyInput)
        layout.addView(tavilyKeyInput)
        layout.addView(overlayBtn)
        layout.addView(startBtn)
        setContentView(layout)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CAPTURE && resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(this, CaptureService::class.java).apply {
                putExtra("code", resultCode)
                putExtra("data", data)
                putExtra("gemini_key", geminiKeyInput.text.toString().trim())
                putExtra("tavily_key", tavilyKeyInput.text.toString().trim())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
            else startService(serviceIntent)
            moveTaskToBack(true)
        }
    }
}

class CaptureService : Service() {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: LinearLayout
    private lateinit var captionText: TextView
    private var geminiKey: String = ""
    private var tavilyKey: String = ""
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(24, TimeUnit.SECONDS)
        .build()
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        val code = intent?.getIntExtra("code", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        val data = intent.getParcelableExtra<Intent>("data") ?: return START_NOT_STICKY
        geminiKey = intent.getStringExtra("gemini_key") ?: ""
        tavilyKey = intent.getStringExtra("tavily_key") ?: ""
        val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = pm.getMediaProjection(code, data)
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)
        setupVirtualDisplay()
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "g3q_capture_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "G3Q Caption", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("G3Q Smart AI Active")
            .setContentText("Tap floating button to scan & solve")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
        startForeground(1, notification)
    }

    private fun setupVirtualDisplay() {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        imageReader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "G3QCapture", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader!!.surface, null, handler
        )
    }

    private fun createOverlay() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = 100 }

        floatingView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE000000"))
            setPadding(24, 16, 24, 16)
        }
        captionText = TextView(this).apply {
            text = "TAP TO SCAN"
            setTextColor(Color.GREEN)
            textSize = 13f
            maxLines = 6
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { captureAndSolve() }
        }
        floatingView.addView(captionText)
        windowManager.addView(floatingView, params)
    }

    private fun captureAndSolve() {
        floatingView.visibility = View.INVISIBLE
        handler.postDelayed({
            val image = imageReader?.acquireLatestImage()
            floatingView.visibility = View.VISIBLE
            if (image == null) {
                captionText.text = "Retry tap"
                return@postDelayed
            }
            captionText.text = "Scanning..."
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bitmap = Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(buffer)
            image.close()

            val targetWidth = 1000
            val targetHeight = (bitmap.height.toFloat() * targetWidth / bitmap.width).toInt()
            val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)

            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            val base64Img = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            smartRouteAndSolve(base64Img)
        }, 120)
    }

    private fun smartRouteAndSolve(base64Img: String) {
        val prompt = "You are an expert Indian/Gujarat GK quiz solver.\n" +
            "MANDATORY SEARCH RULE: You MUST respond with 'SEARCH: <short English query>' if the question contains ANY of these:\n" +
            "- Exact date or year (e.g., 2024, 2025, 2026, May 1)\n" +
            "- Any Act/Law/Bill name, Government report/document/guide name\n" +
            "- Any number, budget (crore/lakh), km length, percentage (%), or ranking\n" +
            "- Fill-in-the-blank asking for a specific fact/number/length/year\n" +
            "If YES, output ONLY:\n" +
            "SEARCH: <short English web search query, max 10 words, include India/Gujarat + exact name + year>\n\n" +
            "ONLY if the question is purely logical Order/Sequence, Match Pairs, or timeless static GK (with NO specific date/law/report/exact km/budget fact needed), solve it directly:\n" +
            "  * For Match Pairs: read the LEFT column strictly TOP-to-BOTTOM (1 to 4). Match EACH left item against ALL right items and assign 1-to-1 unique pairs (never reuse an option).\n" +
            "  * For Order/Sequence: FIRST read the EXACT NUMBER printed inside the circle/badge on the right side of each card (e.g., [3] text, [4] text). NEVER assume top-to-bottom position is 1, 2, 3, 4. Then arrange those EXACT badge numbers strictly by chronology/logic (Cause/Goal -> Announcement/Budget -> Execution/Launch -> Achievement/Result).\n" +
            "  * For Fill Blanks: Read the sentence strictly in reading order (LEFT-to-RIGHT, TOP-to-BOTTOM). Put the word for the FIRST blank in '1:' and the SECOND blank in '2:'. NEVER swap them.\n" +
            "  * First write a very short verification line (mapping badge numbers or left-to-right blanks), THEN on a new line write 'ANS:' followed ONLY by the short final answer:\n" +
            "    - True/False: TRUE or FALSE\n" +
            "    - MCQ: exact option text\n" +
            "    - Order: ONLY the correct badge number sequence, e.g. 3 -> 1 -> 2 -> 4\n" +
            "    - Match: all 4 short A -> B pairs\n" +
            "    - Fill blanks: strictly in reading order: 1:first_blank | 2:second_blank"

        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", base64Img)))
        val genCfg = JSONObject()
            .put("temperature", 0.0)
            .put("thinkingConfig", JSONObject().put("thinkingBudget", 1024))
        val json = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", genCfg)

        callGemini(json) { raw ->
            val trimmed = raw.trim()
            if (trimmed.startsWith("SEARCH:", ignoreCase = true)) {
                val query = trimmed.substringAfter(":").replace("\n", " ").trim().take(120)
                handler.post { captionText.text = "Searching web..." }
                searchTavily(query, base64Img)
            } else {
                val finalAns = if (trimmed.contains("ANS:")) trimmed.substringAfter("ANS:").trim() else trimmed
                handler.post {
                    captionText.text = if (finalAns.isNotEmpty()) finalAns else "Empty response"
                }
            }
        }
    }

    private fun searchTavily(query: String, base64Img: String) {
        val cleanTavilyKey = tavilyKey.replaceFirst(Regex("^Tvly-"), "tvly-").trim()
        val json = JSONObject()
            .put("api_key", cleanTavilyKey)
            .put("query", query)
            .put("search_depth", "basic")
            .put("include_answer", true)
            .put("max_results", 4)

        val req = Request.Builder()
            .url("https://api.tavily.com/search")
            .addHeader("Content-Type", "application/json")
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                handler.post { captionText.text = "Solving..." }
                solveWithContext(base64Img, "No web results available.")
            }
            override fun onResponse(call: Call, response: Response) {
                val resStr = response.body?.string() ?: ""
                val context = try {
                    val obj = JSONObject(resStr)
                    val sb = StringBuilder()
                    val ans = obj.optString("answer", "")
                    if (ans.isNotEmpty()) sb.append("Summary: $ans\n")
                    val results = obj.optJSONArray("results")
                    if (results != null) {
                        for (i in 0 until results.length()) {
                            val r = results.getJSONObject(i)
                            sb.append("- ${r.optString("title")}: ${r.optString("content").take(260)}\n")
                        }
                    }
                    sb.toString()
                } catch (e: Exception) {
                    "No web context."
                }
                handler.post { captionText.text = "Checking facts..." }
                solveWithContext(base64Img, context)
            }
        })
    }

    private fun solveWithContext(base64Img: String, webContext: String) {
        val prompt = "Solve this Indian/Gujarat GK quiz screenshot accurately using these LIVE 2025-2026 web search results:\n" +
            "$webContext\n\n" +
            "Strict Rules:\n" +
            "1. Verify EXACT dates, Act/Law names, government report/document titles, km lengths, percentages, and budget figures from the web results above.\n" +
            "2. For True/False: check carefully for wrong dates, wrong years, or words like 'નહીં', 'માત્ર', 'સિવાય'.\n" +
            "3. For Fill Blanks: read the sentence strictly LEFT-to-RIGHT, TOP-to-BOTTOM. Match blank #1 (first empty box) to '1:' and blank #2 (second empty box) to '2:'. NEVER swap their order.\n" +
            "4. For Match Pairs: read the LEFT column strictly TOP-to-BOTTOM (1 to 4). Verify EACH left item against ALL right items and assign 1-to-1 unique pairs (never reuse an option).\n" +
            "5. For Order/Sequence: FIRST read the EXACT NUMBER printed inside the circle/badge on the right side of each card (e.g., [3] text, [4] text). NEVER assume top-to-bottom position is 1, 2, 3, 4. Then arrange those EXACT badge numbers strictly by chronology/logic.\n" +
            "6. First write 1 short verification line (listing badge numbers or left-to-right blanks), THEN on a new line write 'ANS:' followed ONLY by the short final answer:\n" +
            "- True/False: TRUE or FALSE\n" +
            "- MCQ: exact option text\n" +
            "- Order: ONLY the correct badge number sequence, e.g. 3 -> 1 -> 2 -> 4\n" +
            "- Match: all 4 short A -> B pairs\n" +
            "- Fill blanks: strictly in reading order: 1:first_blank | 2:second_blank"

        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", base64Img)))
        val genCfg = JSONObject()
            .put("temperature", 0.0)
            .put("thinkingConfig", JSONObject().put("thinkingBudget", 1024))
        val json = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", genCfg)

        callGemini(json) { rawAns ->
            val finalAns = if (rawAns.contains("ANS:")) rawAns.substringAfter("ANS:").trim() else rawAns.trim()
            handler.post {
                captionText.text = if (finalAns.isNotEmpty()) finalAns else "Empty response"
            }
        }
    }

    private fun callGemini(json: JSONObject, onSuccess: (String) -> Unit) {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
        val req = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", geminiKey)
            .addHeader("Content-Type", "application/json")
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                handler.post { captionText.text = "Net: ${e.message}" }
            }
            override fun onResponse(call: Call, response: Response) {
                val resStr = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    val msg = try {
                        JSONObject(resStr).getJSONObject("error").getString("message")
                    } catch (e: Exception) {
                        resStr.take(140)
                    }
                    handler.post { captionText.text = "E${response.code}: $msg" }
                    return
                }
                try {
                    val candidates = JSONObject(resStr).getJSONArray("candidates")
                    val resParts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                    val ans = StringBuilder()
                    for (i in 0 until resParts.length()) {
                        val p = resParts.getJSONObject(i)
                        if (p.has("text")) ans.append(p.getString("text"))
                    }
                    onSuccess(ans.toString().trim())
                } catch (e: Exception) {
                    handler.post { captionText.text = "ParseErr: ${resStr.take(100)}" }
                }
            }
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::floatingView.isInitialized) windowManager.removeView(floatingView)
        virtualDisplay?.release()
        mediaProjection?.stop()
    }
}
