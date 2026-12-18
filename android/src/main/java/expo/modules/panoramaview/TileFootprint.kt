package expo.modules.panoramaview

import kotlin.math.*

/** Cover each curved patch with small bounding spheres. The half diagonal in
 * longitude/latitude bounds spherical distance, including at the poles. */
internal class TileFootprint(bounds: FloatArray) {
  private val dx = (bounds[2]-bounds[0])*2*PI
  private val dy = (bounds[3]-bounds[1])*PI
  private val nx = ceil(dx*16).toInt().coerceAtLeast(1)
  private val ny = ceil(dy*16).toInt().coerceAtLeast(1)
  private val radius = (hypot(dx/nx,dy/ny)*0.5 + 0.00001).toFloat()
  private val points = FloatArray(nx*ny*3).apply {
    for (j in 0 until ny) for (i in 0 until nx) {
      val lon = (bounds[0]-0.5)*2*PI + (i+0.5)*dx/nx
      val lat = (0.5-bounds[1])*PI - (j+0.5)*dy/ny
      val k = (j*nx+i)*3
      this[k] = (cos(lat)*sin(lon)).toFloat()
      this[k+1] = sin(lat).toFloat()
      this[k+2] = (-cos(lat)*cos(lon)).toFloat()
    }
  }

  fun visible(m: FloatArray, horizontal: Float, vertical: Float): Boolean {
    val rx = radius * sqrt(1+horizontal*horizontal)
    val ry = radius * sqrt(1+vertical*vertical)
    for (k in points.indices step 3) {
      val x = points[k]; val y = points[k+1]; val z = points[k+2]
      val depth = -(x*m[6]+y*m[7]+z*m[8])
      if (depth < -radius) continue
      if (abs(x*m[0]+y*m[1]+z*m[2]) > depth*horizontal+rx) continue
      if (abs(x*m[3]+y*m[4]+z*m[5]) <= depth*vertical+ry) return true
    }
    return false
  }
}
