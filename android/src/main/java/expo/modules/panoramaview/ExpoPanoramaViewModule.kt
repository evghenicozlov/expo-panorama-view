package expo.modules.panoramaview
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.kotlin.records.Field
import expo.modules.kotlin.records.Record

class PanoramaSource : Record {
  @Field var uri: String = ""
  @Field var headers: Map<String, String> = emptyMap()
}

class ExpoPanoramaViewModule : Module() {
  override fun definition() = ModuleDefinition {
    Name("ExpoPanoramaView")
    View(ExpoPanoramaView::class) {
      Events("onTap", "onLoadStart", "onLoadEnd", "onLoadError", "onError", "onCameraChange")
      Prop("source") { view: ExpoPanoramaView, value: PanoramaSource? ->
        view.setSource(value?.uri, value?.headers.orEmpty())
       }
      Prop("yaw") { view: ExpoPanoramaView, value: Double? -> view.setYaw(value ?: 0.0) }
      Prop("pitch") { view: ExpoPanoramaView, value: Double? -> view.setPitch(value ?: 0.0) }
      Prop("zoom") { view: ExpoPanoramaView, value: Double? -> view.setZoom(value ?: 1.0) }
      Prop("enableGestures") { view: ExpoPanoramaView, value: Boolean? -> view.setEnableGestures(value ?: true) }
      Prop("useInitialTilt") { view: ExpoPanoramaView, value: Boolean? -> view.useInitialTilt = value ?: false }
      Prop("enableMotion") { view: ExpoPanoramaView, value: Boolean? -> view.setEnableMotion(value ?: false) }
      AsyncFunction("reload") { view: ExpoPanoramaView -> view.reload() }
      AsyncFunction("reset") { view: ExpoPanoramaView -> view.reset() }
    }
  }
}
