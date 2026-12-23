package expo.modules.panoramaview

import android.content.Context
import android.graphics.BitmapRegionDecoder
import android.hardware.*
import android.net.Uri
import android.opengl.GLSurfaceView
import android.view.*
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.ReactContext
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.*

class ExpoPanoramaView(context: Context, appContext: AppContext) : ExpoView(context, appContext), SensorEventListener, LifecycleEventListener {
  private val onTap by EventDispatcher<Map<String, Any>>()
  private val onLoadStart by EventDispatcher<Map<String, Any>>()
  private val onLoadEnd by EventDispatcher<Map<String, Any>>()
  private val onLoadError by EventDispatcher<Map<String, Any>>()
  private val onError by EventDispatcher<Map<String, Any>>()
  private val onCameraChange by EventDispatcher<Map<String, Any>>()
  private val surface = GLSurfaceView(context)
  private val renderer = PanoramaRenderer(surface) { message ->
    post { onError(mapOf("code" to "RENDER_ERROR", "message" to message)) }
  }
  private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
  private val rotationSensor = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
  private var executor = Executors.newSingleThreadExecutor()
  private var load: Future<*>? = null
  @Volatile private var connection: HttpURLConnection? = null
  @Volatile private var generation = 0
  private var source: String? = null
  private var sourceHeaders: Map<String, String> = emptyMap()
  private var attached = false
  private var active = true
  private var listening = false
  private var gestures = true
  private var motion = false
  var useInitialTilt = false
  private var needsInitialTilt = true
  private var lastScreen: PanoramaRotation? = null
  private var reference: PanoramaRotation? = null
  private var anchor = PanoramaRotation()
  private var motionRotation = PanoramaRotation()
  private var drag = PanoramaRotation()
  private var screenRotation = -1
  private var panStartRotation = PanoramaRotation()
  private var panStartMotion = PanoramaRotation()
  private var panStartX = 0f
  private var panStartY = 0f
  private var reanchorPan = false
  private fun beginPan(x: Float, y: Float) {
    panStartRotation = drag
    panStartMotion = motionRotation
    panStartX = x
    panStartY = y
    reanchorPan = false
  }
  private var yaw = 0f
  private var pitch = 0f
  private var zoom = 1f
  private var lastSensorTimestamp = 0L
  private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
    override fun onScale(detector: ScaleGestureDetector): Boolean {
      setZoom((zoom*detector.scaleFactor).toDouble()); emitCamera(); return true
    }
  })
  private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
    override fun onDown(event: MotionEvent): Boolean {
      beginPan(event.x, event.y)
      return true
    }
    override fun onSingleTapUp(event: MotionEvent): Boolean {
      surface.performClick(); return true
    }
    override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
      if (!gestures || scaleDetector.isInProgress || current.pointerCount != 1) return false
      val radians = Math.toRadians((75f/zoom/height.coerceAtLeast(1)).toDouble()).toFloat()
      if (reanchorPan) beginPan(current.x, current.y)
      val horizontal = (current.x - panStartX) * radians
      val vertical = (current.y - panStartY) * radians
      val delta = PanoramaRotation.axis(horizontal, 0f, 1f, 0f) * PanoramaRotation.axis(vertical, 1f, 0f, 0f)
      drag = panStartRotation.applyingPan(panStartMotion, delta)
      updateCamera(); emitCamera(); return true
    }
  })
  override val shouldUseAndroidLayout = true

  init {
    surface.setEGLContextClientVersion(2)
    surface.preserveEGLContextOnPause = true
    surface.setRenderer(renderer)
    surface.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
    addView(surface, LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT))
    surface.setOnClickListener { performClick() }
    surface.setOnTouchListener { _, event ->
      if(event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(gestures)
      if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) reanchorPan = true
      if(gestures) scaleDetector.onTouchEvent(event)
      gestureDetector.onTouchEvent(event)
      if(event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) parent?.requestDisallowInterceptTouchEvent(false)
      true
    }
  }
  override fun performClick(): Boolean { super.performClick(); onTap(emptyMap()); return true }
  override fun onAttachedToWindow() {
    super.onAttachedToWindow(); attached=true
    if(executor.isShutdown) executor=Executors.newSingleThreadExecutor()
    (appContext.reactContext as? ReactContext)?.addLifecycleEventListener(this)
    surface.onResume(); updateSensors()
    source?.takeIf { it.isNotEmpty() }?.let { loadImage(it) }
  }
  override fun onDetachedFromWindow() {
    attached=false; stopSensors(); cancelLoad(); executor.shutdownNow()
    (appContext.reactContext as? ReactContext)?.removeLifecycleEventListener(this)
    surface.queueEvent { renderer.setImage(null) }
    surface.onPause(); super.onDetachedFromWindow()
  }
  override fun onHostResume() { active=true; surface.onResume(); updateSensors() }
  override fun onHostPause() { active=false; stopSensors(); surface.onPause() }
  override fun onHostDestroy() { active=false; stopSensors(); cancelLoad(); executor.shutdownNow(); surface.onPause() }
  fun setSource(value: String?, headers: Map<String, String>) {
    if (source == value && sourceHeaders == headers) return
    source = value
    sourceHeaders = headers
    cancelLoad()
    surface.queueEvent { renderer.setImage(null) }; surface.requestRender()
    if(!value.isNullOrEmpty() && attached) loadImage(value)
  }
  fun reload() {
    val uri = source
    if (uri.isNullOrEmpty() || !attached || executor.isShutdown) return
    surface.queueEvent { renderer.setImage(null) }
    surface.requestRender()
    loadImage(uri, bypassCache = true)
  }
  private fun cancelLoad() {
    generation++; load?.cancel(true); load=null
    connection?.disconnect(); connection=null
  }
  private class LoadFailure(val code: String, message: String, val status: Int? = null) : Exception(message)

  private fun loadImage(uri: String, bypassCache: Boolean = false) {
    val headers = sourceHeaders
    cancelLoad(); val id=generation
    onLoadStart(mapOf("uri" to uri))
    load=executor.submit {
      var temp: java.io.File? = null
      var http: HttpURLConnection? = null
      var ioCode = "NETWORK_ERROR"
      try {
        val parsed=Uri.parse(uri)
        val stream=when(parsed.scheme?.lowercase()) {
          "file" -> {
            val path = parsed.path
            if (path.isNullOrEmpty()) throw LoadFailure("INVALID_URI", "Missing file path.")
            ioCode = "FILE_ERROR"
            java.io.File(path).inputStream()
          }
          "http", "https" -> {
            if (parsed.host.isNullOrEmpty()) throw LoadFailure("INVALID_URI", "Missing host.")
            http=URL(uri).openConnection() as HttpURLConnection
            if(id!=generation) return@submit
            connection=http
            if (bypassCache) http!!.useCaches = false
            for ((name, value) in headers) http!!.setRequestProperty(name, value)
            http!!.connectTimeout=15000; http!!.readTimeout=15000
            val status = http!!.responseCode
            if (status < 0) throw java.io.IOException("Invalid HTTP response.")
            if (status !in 200..299) throw LoadFailure("HTTP_ERROR", "HTTP $status", status)
            http!!.inputStream
          }
          else -> throw LoadFailure("INVALID_URI", "Expected an http, https or file URI.")
        }
        val file = stream.use { input ->
          val sourceCode = ioCode
          ioCode = "FILE_ERROR"
          val target = java.io.File.createTempFile("panorama-", ".tmp", context.cacheDir)
          temp = target
          target.outputStream().use { output ->
            val buffer = ByteArray(65536)
            var size = 0L
            while (true) {
              if (Thread.currentThread().isInterrupted || id != generation) return@submit
              ioCode = sourceCode
              val count = input.read(buffer)
              ioCode = "FILE_ERROR"
              if (count < 0) break
              size += count
              if (size > 128L * 1024 * 1024) throw LoadFailure("IMAGE_TOO_LARGE", "Panorama exceeds the 128 MiB download limit.")
              output.write(buffer, 0, count)
            }
          }
          target
        }
        ioCode = "DECODE_ERROR"
        @Suppress("DEPRECATION")
        val decoder = BitmapRegionDecoder.newInstance(file.absolutePath, false)
          ?: throw LoadFailure("DECODE_ERROR", "Unable to decode panorama image.")
        val dimensions = mapOf("width" to decoder.width, "height" to decoder.height)
        surface.queueEvent {
          if (id != generation) decoder.recycle()
          else renderer.setImage(decoder, { id == generation }) { failure ->
            post {
              if (id == generation) {
                if (failure == null) onLoadEnd(dimensions)
                else if (failure.code == "RENDER_ERROR") onError(failure.payload)
                else onLoadError(failure.payload)
              }
            }
          }
        }
        surface.requestRender()
      } catch(error: Exception) {
        val code = when (error) {
          is LoadFailure -> error.code
          is java.net.MalformedURLException -> "INVALID_URI"
          is java.net.SocketTimeoutException -> "TIMEOUT"
          is java.io.IOException, is SecurityException -> ioCode
          else -> "UNKNOWN"
        }
        val payload = mutableMapOf<String, Any>("code" to code, "message" to (error.message ?: "Unable to load panorama."))
        (error as? LoadFailure)?.status?.let { payload["statusCode"] = it }
        post { if (id == generation) onLoadError(payload) }
      } finally {
        temp?.delete()
        http?.disconnect(); if(connection===http) connection=null
      }
    }
  }
  fun setYaw(value: Double) { if(value.isFinite()) { yaw=(value%360).toFloat(); updateCamera() } }
  fun setPitch(value: Double) { if(value.isFinite()) { pitch=value.coerceIn(-89.0,89.0).toFloat(); updateCamera() } }
  fun setZoom(value: Double) { if(value.isFinite()) { zoom=value.coerceIn(1.0,4.0).toFloat(); updateCamera() } }
  fun setEnableGestures(value: Boolean) { gestures=value }
  fun setEnableMotion(value: Boolean) {
    if (value == motion) return
    if (value) needsInitialTilt = true
    motion = value
    updateSensors()
  }
  fun reset() {
    stopSensors()
    needsInitialTilt = true
    motionRotation = if (motion && useInitialTilt) lastScreen?.initialTilt() ?: PanoramaRotation() else PanoramaRotation()
    anchor = motionRotation
    zoom = 1f
    drag = PanoramaRotation()
    reanchorPan=true; screenRotation=-1; updateCamera(); emitCamera(); updateSensors()
  }
  private fun stopSensors() { sensors.unregisterListener(this); listening=false; reference=null; lastSensorTimestamp=android.os.SystemClock.elapsedRealtimeNanos() }
  private fun updateSensors() {
    if(!attached || !active || !motion) { stopSensors(); return }
    if(listening) return
    if(rotationSensor==null) { onError(mapOf("code" to "MOTION_UNAVAILABLE", "message" to "Device motion is unavailable on this device.")); return }
    // Some Android devices emit a transient orientation while sensor fusion starts.
    // Wait for a settled pose before anchoring the panorama, including after reset.
    lastSensorTimestamp = android.os.SystemClock.elapsedRealtimeNanos() + 500_000_000L
    listening=sensors.registerListener(this,rotationSensor,16667)
    if(!listening) onError(mapOf("code" to "MOTION_ERROR", "message" to "Unable to start device motion."))
  }
  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
  override fun onSensorChanged(event: SensorEvent) {
    if(!listening || !motion || !active || !attached || event.timestamp<=lastSensorTimestamp) return
    lastSensorTimestamp=event.timestamp
    val rotation=display?.rotation ?: Surface.ROTATION_0
    if(rotation!=screenRotation) { screenRotation=rotation; reference=null }
    val angle=when(rotation) { Surface.ROTATION_90 -> -Math.PI/2; Surface.ROTATION_180 -> Math.PI; Surface.ROTATION_270 -> Math.PI/2; else -> 0.0 }.toFloat()
    val q=FloatArray(4); SensorManager.getQuaternionFromVector(q,event.values)
    val screen=PanoramaRotation(q[1],q[2],q[3],q[0]).normalized()*PanoramaRotation.axis(angle,0f,0f,1f)
    val start=reference
    lastScreen = screen
    if (start == null) {
      reference = screen
      if (needsInitialTilt) {
        motionRotation = if (useInitialTilt) screen.initialTilt() else PanoramaRotation()
        needsInitialTilt = false
        updateCamera()
        emitCamera()
      }
      anchor = motionRotation
      return
    }
    motionRotation=anchor*start.inverse()*screen
    updateCamera(); emitCamera()
  }
  private fun updateCamera() {
    renderer.rotation=PanoramaRotation.axis(Math.toRadians(yaw.toDouble()).toFloat(),0f,1f,0f)*
      PanoramaRotation.axis(Math.toRadians(pitch.toDouble()).toFloat(),1f,0f,0f)*drag*motionRotation
    renderer.zoom=zoom; surface.requestRender()
  }
  private fun emitCamera() {
    val m=renderer.rotation.matrix()
    val p=asin((-m[7]).coerceIn(-1f,1f)); val y=atan2(m[6],m[8])
    onCameraChange(mapOf("yaw" to Math.toDegrees(y.toDouble()),"pitch" to Math.toDegrees(p.toDouble()),"zoom" to zoom))
  }
}
