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
    private lateinit var apiKeyInput: EditText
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
            text = "G3Q Caption AI (Accurate v2)"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        }
        apiKeyInput = EditText(this).apply {
            hint = "Gemini Key (AQ. ...) ahiya paste karo"
            setText(prefs.getString("gemini_api_key", ""))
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
            text = "2. Start Floating Caption AI"
            setOnClickListener {
                val key = apiKeyInput.text.toString().trim()
                if (key.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Pela Gemini AQ. Key paste karo!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Pela Overlay Permission aapo!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                prefs.edit().putString("gemini_api_key", key).apply()
                startActivityForResult(projectionManager.createScreenCaptureIntent(), REQ_CAPTURE)
            }
        }
        layout.addView(title)
        layout.addView(apiKeyInput)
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
                putExtra("api_key", apiKeyInput.text.toString().trim())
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
    private var apiKey: String = ""
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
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
        apiKey = intent.getStringExtra("api_key") ?: ""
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
            .setContentTitle("G3Q Gemini 3.5 AI Active")
            .setContentText("Tap floating button to scan")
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
            setOnClickListener { captureAndAskGemini() }
        }
        floatingView.addView(captionText)
        windowManager.addView(floatingView, params)
    }

    private fun captureAndAskGemini() {
        floatingView.visibility = View.INVISIBLE
        handler.postDelayed({
            val image = imageReader?.acquireLatestImage()
            floatingView.visibility = View.VISIBLE
            if (image == null) {
                captionText.text = "Retry tap"
                return@postDelayed
            }
            captionText.text = "Reading carefully..."
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bitmap = Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(buffer)
            image.close()

            val targetWidth = 720
            val targetHeight = (bitmap.height.toFloat() * targetWidth / bitmap.width).toInt()
            val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)

            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 75, out)
            sendToGemini(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
        }, 150)
    }

    private fun sendToGemini(base64Img: String) {
        val prompt = "Solve this Indian/Gujarat GK quiz screenshot accurately.\n" +
            "Step 1: Read EVERY left-side item, number/year, and EVERY right-side/bottom option word-for-word.\n" +
            "Step 2: For Match Pairs, verify each pair logically and make sure no option is reused.\n" +
            "Step 3: For Sentence Order/Sequence, arrange them strictly by chronological year or logical cause-to-effect.\n" +
            "Step 4: For MCQ or True/False, verify the exact fact.\n" +
            "After thinking, write ONLY the final answer after 'ANS:' in short format:\n" +
            "- True/False: TRUE or FALSE\n" +
            "- MCQ: exact option text\n" +
            "- Order: e.g. 1 -> 2 -> 3 -> 4\n" +
            "- Match: short A -> B pairs (all 4 pairs)\n" +
            "- Fill blanks: 1:word | 2:word"

        val inlineData = JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", base64Img)

        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inlineData", inlineData))

        val contents = JSONArray()
            .put(JSONObject().put("parts", parts))

        val genConfig = JSONObject()
            .put("temperature", 0.0)

        val json = JSONObject().apply {
            put("contents", contents)
            put("generationConfig", genConfig)
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent"
        val req = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                handler.post { captionText.text = "Net: ${e.message}" }
            }
            override fun onResponse(call: Call, response: Response) {
                val resStr = response.body?.string() ?: ""
                handler.post {
                    if (!response.isSuccessful) {
                        val msg = try {
                            JSONObject(resStr).getJSONObject("error").getString("message")
                        } catch (e: Exception) {
                            resStr.take(140)
                        }
                        captionText.text = "E${response.code}: $msg"
                        return@post
                    }
                    try {
                        val candidates = JSONObject(resStr).getJSONArray("candidates")
                        val resParts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                        val ans = StringBuilder()
                        for (i in 0 until resParts.length()) {
                            val p = resParts.getJSONObject(i)
                            if (p.has("text")) ans.append(p.getString("text"))
                        }
                        val rawAns = ans.toString().trim()
                        val finalAns = if (rawAns.contains("ANS:")) rawAns.substringAfter("ANS:").trim() else rawAns
                        captionText.text = if (finalAns.isNotEmpty()) finalAns else "Empty response"
                    } catch (e: Exception) {
                        captionText.text = "ParseErr: ${resStr.take(100)}"
                    }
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
