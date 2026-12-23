package expo.modules.panoramaview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*
import java.util.concurrent.Executors

/** Render an equirectangular image directly from camera rays; no sphere mesh or seams. */
internal class PanoramaRenderer(private val surface: GLSurfaceView, private val onRenderError: (String) -> Unit) : GLSurfaceView.Renderer {
  class Failure(val code: String, message: String) {
    val payload = mapOf("code" to code, "message" to message)
  }
  @Volatile var rotation = PanoramaRotation()
  @Volatile var zoom = 1f
  private var image: BitmapRegionDecoder? = null
  private var current: () -> Boolean = { true }
  private var completed: ((Failure?) -> Unit)? = null
  private class Tile(val core: Rect, val region: Rect, val sample: Int, w: Int, h: Int) {
    private fun normalized(r: Rect, w: Int, h: Int) = floatArrayOf(
      r.left.toFloat()/w, r.top.toFloat()/h, r.right.toFloat()/w, r.bottom.toFloat()/h)
    val bounds = normalized(core, w, h)
    val sampleRect = normalized(region, w, h)
    val footprint = TileFootprint(bounds)
    var texture = 0
    fun release() {
      if (texture != 0) glDeleteTextures(1, intArrayOf(texture), 0)
      texture = 0
    }
  }

  private val tiles = mutableListOf<Tile>()
  private var preview: Tile? = null
  private var pending: Tile? = null
  private var decoded: Bitmap? = null
  private var failure: Failure? = null
  private var dirty = true
  private var loaded = false
  private companion object {
    val worker = Executors.newSingleThreadExecutor()
  }
  private var bounds = 0
  private var sampleRect = 0
  private var program = 0
  private var aspect = 1f
  private var position = 0
  private var camera = 0
  private var scale = 0
  private var sampler = 0

  private val vertices = ByteBuffer.allocateDirect(8*4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
    put(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f)); position(0)
  }
  fun setImage(decoder: BitmapRegionDecoder?, valid: () -> Boolean = { true },
               callback: ((Failure?) -> Unit)? = null) {
    image?.let { old -> worker.execute { old.recycle() } }
    image = decoder
    current = valid
    completed = callback
    loaded = false
    dirty = true
    pending = null
    decoded?.recycle()
    decoded = null
    failure = null
  }

  private fun prepare(source: BitmapRegionDecoder) {
    val limit = IntArray(1)
    glGetIntegerv(GL_MAX_TEXTURE_SIZE, limit, 0)
    val w = source.width
    val h = source.height
    val edge = minOf(2048, limit[0])
    var sample = 1
    while (w.toLong()*h/sample/sample > 96_000_000L || maxOf(w,h)/sample > 32768) sample *= 2
    val full = Rect(0,0,w,h)
    var coarse = sample
    while (maxOf(w,h) > edge * coarse) coarse *= 2
    preview = Tile(full,full,coarse,w,h)
    if (coarse == sample) return
    val stride = (edge - 2) * sample
    for (y in 0 until h step stride) for (x in 0 until w step stride) {
      val core = Rect(x,y,minOf(x+stride,w),minOf(y+stride,h))
      val region = Rect(core).apply { inset(-sample,-sample); intersect(full) }
      tiles.add(Tile(core,region,sample,w,h))
    }
  }

  // Only one decode in flight. Re-evaluate visibility before uploading its result.
  private fun request(tile: Tile) {
    val source = image ?: return
    val valid = current
    pending = tile
    worker.execute {
      if (!valid()) return@execute
      val result = runCatching {
        source.decodeRegion(tile.region, BitmapFactory.Options().apply {
          inPreferredConfig = Bitmap.Config.ARGB_8888
          inSampleSize = tile.sample
        }) ?: error("Unable to decode panorama tile.")
      }
      surface.queueEvent {
        if (tile !== pending || !valid()) result.getOrNull()?.recycle()
        else {
          decoded = result.getOrNull()
          if (decoded == null) failure = Failure("DECODE_ERROR", result.exceptionOrNull()?.message ?: "Tile decoding failed.")
          surface.requestRender()
        }
      }
    }
  }

  private fun upload(tile: Tile, bitmap: Bitmap) {
    val names = IntArray(1)
    glGenTextures(1,names,0)
    tile.texture = names[0]
    glBindTexture(GL_TEXTURE_2D,tile.texture)
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
    GLUtils.texImage2D(GL_TEXTURE_2D,0,bitmap,0)
    check(glGetError() == GL_NO_ERROR) { "Unable to upload panorama tile." }
  }
  override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
    try {
      initializeProgram()
    } catch (error: IllegalStateException) {
      program = 0
      onRenderError(error.message ?: "Unable to initialize OpenGL.")
    }
  }

  private fun initializeProgram() {
    fun shader(type: Int, source: String): Int {
      val id = glCreateShader(type)
      glShaderSource(id, source); glCompileShader(id)
      val status = IntArray(1); glGetShaderiv(id, GL_COMPILE_STATUS, status, 0)
      check(status[0] != 0) { glGetShaderInfoLog(id) }
      return id
    }
    val vertex = shader(GL_VERTEX_SHADER, "attribute vec2 aPosition; varying vec2 vPosition; void main(){vPosition=aPosition;gl_Position=vec4(aPosition,0.0,1.0);}")
    val fragment = shader(GL_FRAGMENT_SHADER, """
      #ifdef GL_FRAGMENT_PRECISION_HIGH
      precision highp float;
      #else
      precision mediump float;
      #endif
      varying vec2 vPosition;
      uniform mat3 uCamera;
      uniform vec2 uScale;
      uniform sampler2D uImage;
      uniform vec4 uBounds, uSampleRect;
      void main(){

        vec3 ray=normalize(uCamera*vec3(vPosition*uScale,-1.0));
        vec2 uv=vec2(fract(0.5+atan(ray.x,-ray.z)/6.28318530718),0.5-asin(clamp(ray.y,-1.0,1.0))/3.14159265359);
        if(any(lessThan(uv,uBounds.xy)) || uv.x>=uBounds.z || (uv.y>=uBounds.w && uBounds.w<1.0)) discard;
        gl_FragColor=texture2D(uImage,(uv-uSampleRect.xy)/(uSampleRect.zw-uSampleRect.xy));
      }
    """.trimIndent())
    program = glCreateProgram(); glAttachShader(program,vertex); glAttachShader(program,fragment); glLinkProgram(program)
    val status = IntArray(1); glGetProgramiv(program, GL_LINK_STATUS, status, 0)
    check(status[0] != 0) { glGetProgramInfoLog(program) }
    glDeleteShader(vertex); glDeleteShader(fragment)
    position=glGetAttribLocation(program,"aPosition"); camera=glGetUniformLocation(program,"uCamera")
    scale=glGetUniformLocation(program,"uScale"); sampler=glGetUniformLocation(program,"uImage")
    bounds=glGetUniformLocation(program,"uBounds")
    sampleRect=glGetUniformLocation(program,"uSampleRect")
    tiles.clear()
    preview = null
    pending = null
    decoded?.recycle()
    decoded = null
    dirty=true // Re-upload after an EGL context loss.
  }
  override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
    glViewport(0,0,width,height); aspect=width.toFloat()/height.coerceAtLeast(1)
  }
  override fun onDrawFrame(gl: GL10?) {
    if (program == 0) return
    glUseProgram(program); glActiveTexture(GL_TEXTURE0)
    glClear(GL_COLOR_BUFFER_BIT)
    if (dirty) {
      dirty = false
      preview?.release()
      preview = null
      tiles.forEach { it.release() }
      tiles.clear()
      image?.let { prepare(it) }
    }
    if (!current()) return
    val base = preview ?: return
    val tangent = tan(Math.toRadians((75f/zoom).toDouble())/2).toFloat()
    val matrix = rotation.matrix()
    val visible = tiles.filter {
      val keep = it.footprint.visible(matrix,tangent*aspect,tangent)
      if (!keep) it.release()
      keep
    }
    decoded?.let { bitmap ->
      val tile = pending
      try {
        if (tile != null && (tile === base || tile in visible)) upload(tile,bitmap)
      } catch (error: Exception) {
        tile?.release()
        failure = Failure("RENDER_ERROR", error.message ?: "Tile upload failed.")
      } finally {
        bitmap.recycle()
        decoded = null
        pending = null
      }
    }
    if (failure != null) {
      completed?.invoke(failure)
      completed = null
    } else if (pending == null) {
      val next = if (base.texture == 0) base else visible.firstOrNull { it.texture == 0 }
      if (next != null) request(next)
      else if (!loaded) {
        loaded = true
        completed?.invoke(null)
      }
    }
    glUniform2f(scale,tangent*aspect,tangent)
    glUniformMatrix3fv(camera,1,false,matrix,0)
    glUniform1i(sampler,0)
    glEnableVertexAttribArray(position); glVertexAttribPointer(position,2,GL_FLOAT,false,0,vertices)
    for (tile in listOf(base) + visible) {
      if (tile.texture == 0) continue
      glBindTexture(GL_TEXTURE_2D,tile.texture)
      glUniform4fv(bounds,1,tile.bounds,0)
      glUniform4fv(sampleRect,1,tile.sampleRect,0)
      glDrawArrays(GL_TRIANGLE_STRIP,0,4)
    }
  }
}
