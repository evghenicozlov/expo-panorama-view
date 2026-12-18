package expo.modules.panoramaview

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class TileFootprintTest {
  private val tiles = List(32) {
    val u = (it%8)/8f
    val v = (it/8)/4f
    TileFootprint(floatArrayOf(u,v,u+0.125f,v+0.25f))
  }

  @Test fun evictsBackAndShrinksWithZoom() {
    val m = PanoramaRotation().matrix()
    val wide = tiles.indices.filter { tiles[it].visible(m,1.4f,0.77f) }
    val zoom = tiles.indices.filter { tiles[it].visible(m,0.25f,0.16f) }
    assertTrue(wide.size < tiles.size)
    assertTrue(wide.size > zoom.size)
    assertEquals(listOf(11,12,19,20), zoom)
  }

  @Test fun coversViewportIncludingWrapAndPoles() {
    for (yaw in listOf(0f,1.2f,PI.toFloat())) for (pitch in listOf(-1.57f,0f,1.57f)) {
      val m = (PanoramaRotation.axis(yaw,0f,1f,0f) *
        PanoramaRotation.axis(pitch,1f,0f,0f) * PanoramaRotation.axis(0.6f,0f,0f,1f)).matrix()
      for (sx in listOf(0.35f,1.4f)) {
        val visible = tiles.map { it.visible(m,sx,0.77f) }
        for (i in -12..12) for (j in -12..12) {
          val x = sx*i/12
          val y = 0.77f*j/12
          fun ray(k: Int) = m[k]*x + m[k+3]*y - m[k+6]
          val u = 0.5 + atan2(ray(0),-ray(2))/(2*PI)
          val v = 0.5 - atan2(ray(1),hypot(ray(0),ray(2)))/PI
          assertTrue(visible[(v*4).toInt().coerceIn(0,3)*8 + (u*8).toInt().mod(8)])
        }
      }
    }
  }
}
