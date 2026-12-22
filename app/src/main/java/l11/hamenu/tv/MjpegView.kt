package l11.hamenu.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Consumes Frigate's native multipart JPEG feed, entirely outside the video/WebView stack. */
class MjpegView(context: Context, baseUrl: String, camera: String, private val haToken: String? = null, height: Int = 360) : FrameLayout(context) {
    private val url = baseUrl.trim().trimEnd('/').toHttpUrlOrNull()?.newBuilder()
        ?.addPathSegment("api")?.apply {
            if (haToken != null) addPathSegment("camera_proxy_stream")
            addPathSegment(camera.trim())
            if (haToken == null) { addQueryParameter("fps", "5"); addQueryParameter("height", height.toString()) }
        }?.build()
        ?.takeIf { camera.isNotBlank() }
    private val main = Handler(Looper.getMainLooper())
    private val image = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.BLACK)
        isFocusable = false
    }
    private val status = TextView(context).apply {
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        textSize = 16f
        text = "MJPEG …"
        isFocusable = false
    }
    private val running = AtomicBoolean(false)
    private val queued = AtomicBoolean(false)
    @Volatile private var call: Call? = null
    @Volatile private var worker: Thread? = null
    /**
     * Bitmaps decoded into in turn, so no new pixel memory is needed per frame. Three, because the render
     * thread may still draw the previous one while the next is being decoded. Worker thread only.
     */
    private val pool = arrayOfNulls<Bitmap>(3)
    private var slot = 0

    init {
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun start() {
        val target = url ?: run { status.text = "Camera URL / name missing"; return }
        if (!running.compareAndSet(false, true)) return
        worker = Thread({
            while (running.get()) {
                try {
                    val request = Request.Builder().url(target).header("Accept", "multipart/x-mixed-replace").apply {
                        if (haToken != null) header("Authorization", "Bearer $haToken")
                    }.build()
                    val current = CLIENT.newCall(request)
                    call = current
                    if (!running.get()) { current.cancel(); break }
                    current.execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        val body = response.body ?: throw IOException("Empty response")
                        if (!body.contentType().toString().startsWith("multipart/", ignoreCase = true))
                            throw IOException("Not an MJPEG feed")
                        Log.i(TAG, "MJPEG connected")
                        body.byteStream().use { input ->
                            val frames = JpegReader(input, MAX_FRAME)
                            while (running.get()) {
                                if (!frames.next()) throw IOException("MJPEG stream ended")
                                if (!queued.compareAndSet(false, true)) continue
                                val bitmap = decode(frames)
                                if (bitmap == null) { queued.set(false); continue }
                                main.post {
                                    try {
                                        if (running.get()) {
                                            image.setImageBitmap(bitmap)
                                            status.visibility = GONE
                                        }
                                    } finally { queued.set(false) }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!running.get()) break
                    Log.w(TAG, "MJPEG request failed: ${e.javaClass.simpleName}")
                    main.post { if (running.get()) { status.text = "MJPEG: ${if (e is IOException && e.message?.startsWith("HTTP ") == true) e.message else "connection interrupted"}"; status.visibility = VISIBLE } }
                    if (e.message == "HTTP 401" || e.message == "HTTP 403") break
                    try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
                } finally { call = null }
            }
        }, "frigate-mjpeg").apply { isDaemon = true; start() }
    }

    private fun decode(frame: JpegReader): Bitmap? {
        slot = (slot + 1) % pool.size
        val options = BitmapFactory.Options().apply { inMutable = true; inBitmap = pool[slot] }
        val bitmap = try {
            BitmapFactory.decodeByteArray(frame.data, frame.offset, frame.length, options)
        } catch (_: IllegalArgumentException) { // frame got larger than the reused bitmap
            options.inBitmap = null
            BitmapFactory.decodeByteArray(frame.data, frame.offset, frame.length, options)
        }
        if (bitmap != null) pool[slot] = bitmap
        return bitmap
    }

    fun stop() {
        running.set(false)
        call?.cancel()
        worker?.interrupt()
        worker = null
        image.setImageDrawable(null)
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    companion object {
        private const val TAG = "HAMenu"
        private const val MAX_FRAME = 4 * 1024 * 1024
        private val CLIENT = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS).build()
    }
}
