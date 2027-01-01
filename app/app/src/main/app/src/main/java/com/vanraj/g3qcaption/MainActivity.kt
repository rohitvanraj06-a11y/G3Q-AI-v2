package com.vanraj.g3qcaption

import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.speech.tts.TextToSpeech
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
import java.util.Locale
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
            text = "G3Q Live AI (Gemini + Tavily + TTS)"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 24)
        }
        geminiKeyInput = EditText(this).apply {
            hint = "1. Gemini Key ahiya paste karo"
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

class CaptureService : Service(), TextToSpeech.OnInitListener {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: LinearLayout
    private lateinit var captionText: TextView
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private var geminiKey: String = ""
    private var tavilyKey: String = ""
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()
    private val handler = Handler(Looper.getMainLooper())
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        tts = TextToSpeech(this, this)
        createOverlay()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val guLocale = Locale("gu", "IN")
            val result = tts?.setLanguage(guLocale)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale("en", "IN"))
            }
            tts?.setSpeechRate(1.25f)
            isTtsReady = true
        }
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
            .setContentTitle("G3Q Pro AI Active")
            .setContentText("Tap floating box to scan & speak answer")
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
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 80
        }

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#E6111827"))
            cornerRadius = 28f
            setStroke(3, Color.parseColor("#00FF66"))
        }

        floatingView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(36, 18, 36, 18)
            gravity = Gravity.CENTER
        }

        // મોટો અને સ્પષ્ટ અક્ષર (A / B / C / D અથવા 1-C, 2-A)
        captionText = TextView(this).apply {
            text = "TAP TO SCAN"
            setTextColor(Color.parseColor("#00FF66"))
            textSize = 26f
            maxLines = 4
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { captureAndSolve() }
        }
        floatingView.addView(captionText)
        windowManager.addView(floatingView, params)
    }

    private fun showAndSpeak(text: String, speak: Boolean = true) {
        val clean = text.trim()
        handler.post {
            captionText.text = clean
            if (speak && isTtsReady && clean.isNotEmpty()) {
                val speechText = clean
                    .replace("-", " ")
                    .replace("|", ", ")
                    .replace(",", ", ")
                tts?.speak(speechText, TextToSpeech.QUEUE_FLUSH, null, "g3q_ans")
            }
        }
    }

    private fun captureAndSolve() {
        floatingView.visibility = View.INVISIBLE
        handler.postDelayed({
            val image = imageReader?.acquireLatestImage()
            floatingView.visibility = View.VISIBLE
            if (image == null) {
                showAndSpeak("Retry", speak = false)
                return@postDelayed
            }
            showAndSpeak("...", speak = false)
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
        val strictPrompt = """
You are a precision Indian/Gujarat GK (G3Q) quiz solver. Read the image strictly TOP-TO-BOTTOM and LEFT-TO-RIGHT.

MANDATORY SEARCH RULE: Respond ONLY with 'SEARCH: <short English query>' if the question contains ANY of these:
- Exact date or year (e.g., 2024, 2025, 2026, May 1)
- Any Act/Law/Bill name, Government report/document/guide name
- Any number, budget (crore/lakh), km length, percentage (%), or ranking
- Fill-in-the-blank asking for a specific fact/number/length/year

OTHERWISE, answer directly using these STRICT ACCURACY & OUTPUT RULES (NO explanation):
1. MCQ (એક જ જવાબ): Output ONLY the single option letter or number. Example: B
2. TRUE / FALSE (ખરું / ખોટું): Output ONLY: સાચું OR ખોટું
3. MATCH THE FOLLOWING (જોડકાં):
   - Keep Left side strictly in order: 1, 2, 3, 4.
   - Double-check every pair before writing. Do NOT swap positions.
   - Output ONLY: 1-C, 2-A, 3-D, 4-B
4. FILL IN THE BLANKS (ખાલી જગ્યા):
   - Read sentence strictly left-to-right. Assign Blank 1, Blank 2, Blank 3 in exact order.
   - Verify each word fits grammatically & factually in THAT exact blank.
   - Output ONLY: 1: word1 | 2: word2 | 3: word3
5. SEQUENCE / ORDERING (ક્રમમાં ગોઠવો):
   - Output strictly the sequence numbers. Example: 3, 1, 4, 2
""".trimIndent()

        callGeminiVision(base64Img, strictPrompt) { answer ->
            if (answer.startsWith("SEARCH:", ignoreCase = true)) {
                val query = answer.substringAfter(":").trim()
                showAndSpeak("Web...", speak = false)
                searchTavily(query) { webContext ->
                    val finalPrompt = """
Web search facts:
$webContext

Using the facts above and reading the image strictly TOP-TO-BOTTOM and LEFT-TO-RIGHT, solve the quiz question.
Follow STRICT OUTPUT RULES (NO explanation, NO extra words):
- MCQ: ONLY option letter/number (e.g. B)
- TRUE/FALSE: ONLY સાચું or ખોટું
- MATCH (જોડકાં): Strictly Left 1,2,3,4 order without swapping -> 1-C, 2-A, 3-D, 4-B
- BLANKS (ખાલી જગ્યા): Strictly left-to-right order -> 1: word1 | 2: word2 | 3: word3
- SEQUENCE: ONLY numbers in order (e.g. 3, 1, 4, 2)
""".trimIndent()
                    callGeminiVision(base64Img, finalPrompt) { finalAns ->
                        showAndSpeak(finalAns, speak = true)
                    }
                }
            } else {
                showAndSpeak(answer, speak = true)
            }
        }
    }

    private fun callGeminiVision(base64Img: String, promptText: String, onResult: (String) -> Unit) {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$geminiKey"

        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", promptText))
                        put(JSONObject().apply {
                            put("inline_data", JSONObject().apply {
                                put("mime_type", "image/jpeg")
                                put("data", base64Img)
                            })
                        })
                    })
                })
            })
            // temperature = 0.0 જેથી જવાબોની અદલાબદલી ન થાય
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.0)
                put("topP", 0.1)
                put("topK", 1)
                put("maxOutputTokens", 80)
            })
        }

        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                showAndSpeak("Net Err", speak = false)
            }

            override fun onResponse(call: Call, response: Response) {
                val resBody = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    showAndSpeak("Err ${response.code}", speak = false)
                    return
                }
                try {
                    val json = JSONObject(resBody)
                    val text = json.getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")
                        .trim()
                    onResult(text)
                } catch (e: Exception) {
                    showAndSpeak("Parse Err", speak = false)
                }
            }
        })
    }

    private fun searchTavily(query: String, onResult: (String) -> Unit) {
        val url = "https://api.tavily.com/search"
        val bodyJson = JSONObject().apply {
            put("api_key", tavilyKey)
            put("query", query)
            put("max_results", 3)
            put("include_answer", true)
        }
        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                onResult("No web data available.")
            }

            override fun onResponse(call: Call, response: Response) {
                val resBody = response.body?.string() ?: ""
                try {
                    val json = JSONObject(resBody)
                    val sb = StringBuilder()
                    if (json.has("answer") && !json.isNull("answer")) {
                        sb.append(json.getString("answer")).append("\n")
                    }
                    val results = json.optJSONArray("results")
                    if (results != null) {
                        for (i in 0 until results.length()) {
                            val item = results.getJSONObject(i)
                            sb.append("- ").append(item.optString("content", "")).append("\n")
                        }
                    }
                    onResult(sb.toString())
                } catch (e: Exception) {
                    onResult("No web data available.")
                }
            }
        })
    }

    override fun onDestroy() {
        try {
            if (::floatingView.isInitialized) windowManager.removeView(floatingView)
        } catch (_: Exception) {}
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
