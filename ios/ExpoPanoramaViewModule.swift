import ExpoModulesCore

public class ExpoPanoramaViewModule: Module {
  public func definition() -> ModuleDefinition {
    Name("ExpoPanoramaView")

    View(ExpoPanoramaView.self) {
      Events("onTap", "onLoadStart", "onLoadEnd", "onLoadError", "onError", "onCameraChange")

      AsyncFunction("reload") { (view: ExpoPanoramaView) in
        view.reload()
      }

      AsyncFunction("reset") { (view: ExpoPanoramaView) in
        view.reset()
      }

      Prop("source") { (view: ExpoPanoramaView, source: [String: Any]?) in
        view.setSource(source?["uri"] as? String, headers: source?["headers"] as? [String: String] ?? [:])
      }
      Prop("yaw", 0.0) { (view: ExpoPanoramaView, value: Double) in
        view.setYaw(value)
      }
      Prop("pitch", 0.0) { (view: ExpoPanoramaView, value: Double) in
        view.setPitch(value)
      }
      Prop("zoom", 1.0) { (view: ExpoPanoramaView, value: Double) in
        view.setZoom(value)
      }
      Prop("useInitialTilt", false) { (view: ExpoPanoramaView, value: Bool) in
        view.useInitialTilt = value
      }
      Prop("enableMotion", false) { (view: ExpoPanoramaView, value: Bool) in
        view.setEnableMotion(value)
      }
      Prop("enableGestures", true) { (view: ExpoPanoramaView, value: Bool) in
        view.setEnableGestures(value)
      }
    }
  }
}
