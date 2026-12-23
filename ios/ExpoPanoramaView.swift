import CoreMotion
import ExpoModulesCore
import SceneKit
import UIKit
import simd

/// Equirectangular (2:1) images viewed from the center of a sphere.
class ExpoPanoramaView: ExpoView {
  let onTap = EventDispatcher()
  let onLoadStart = EventDispatcher()
  let onLoadEnd = EventDispatcher()
  let onLoadError = EventDispatcher()
  let onError = EventDispatcher()
  let onCameraChange = EventDispatcher()

  private let sceneView = SCNView()
  private let cameraNode = SCNNode()
  private var panorama: PanoramaTiles?
  private var imageTask: URLSessionDataTask?
  private var loadID = UUID()
  private var currentURI: String?
  private var currentHeaders: [String: String] = [:]
  private let motionManager = CMMotionManager()
  private let motionQueue = OperationQueue()
  private var motionEnabled = false
  private var motionSession = UUID()
  var useInitialTilt = false
  private var needsInitialTilt = true
  private var lastScreen: simd_quatf?
  private var motionReference: simd_quatf?
  private var motionOffset = simd_quatf(angle: 0, axis: SIMD3<Float>(0, 1, 0))
  private var motionAnchor = simd_quatf(angle: 0, axis: SIMD3<Float>(0, 1, 0))
  private var motionInterfaceOrientation: UIInterfaceOrientation?
  private var gestureRotation = simd_quatf(angle: 0, axis: SIMD3<Float>(0, 1, 0))
  private var panStartRotation = simd_quatf(angle: 0, axis: SIMD3<Float>(0, 1, 0))
  private var panStartMotion = simd_quatf(angle: 0, axis: SIMD3<Float>(0, 1, 0))
  private var yaw = 0.0
  private var pitch = 0.0
  private var zoom = 1.0
  private var pinchStartZoom = 1.0
  private var panGesture: UIPanGestureRecognizer!
  private var pinchGesture: UIPinchGestureRecognizer!

  required init(appContext: AppContext? = nil) {
    super.init(appContext: appContext)
    motionQueue.maxConcurrentOperationCount = 1
    motionQueue.qualityOfService = .userInteractive
    NotificationCenter.default.addObserver(self, selector: #selector(updateMotionState),
      name: UIApplication.didBecomeActiveNotification, object: nil)
    NotificationCenter.default.addObserver(self, selector: #selector(stopMotion),
      name: UIApplication.willResignActiveNotification, object: nil)
    clipsToBounds = true
    sceneView.backgroundColor = .black
    sceneView.scene = SCNScene()
    sceneView.autoenablesDefaultLighting = false
    sceneView.allowsCameraControl = false
    addSubview(sceneView)

    cameraNode.camera = SCNCamera()
    cameraNode.camera?.projectionDirection = .vertical
    cameraNode.camera?.zNear = 0.01
    cameraNode.camera?.zFar = 20
    sceneView.scene?.rootNode.addChildNode(cameraNode)
    sceneView.pointOfView = cameraNode
    updateCamera()

    panGesture = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
    pinchGesture = UIPinchGestureRecognizer(target: self, action: #selector(handlePinch(_:)))
    let tap = UITapGestureRecognizer(target: self, action: #selector(handleTap))
    tap.require(toFail: panGesture)
    sceneView.addGestureRecognizer(panGesture)
    sceneView.addGestureRecognizer(pinchGesture)
    sceneView.addGestureRecognizer(tap)
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    sceneView.frame = bounds
    updateTiles()
  }

  override func didMoveToWindow() {
    super.didMoveToWindow()
    updateMotionState()
  }

  deinit {
    NotificationCenter.default.removeObserver(self)
    motionManager.stopDeviceMotionUpdates()
    imageTask?.cancel()
  }

  func setSource(_ uri: String?, headers: [String: String]) {
    guard uri != currentURI || headers != currentHeaders else { return }
    currentURI = uri
    currentHeaders = headers
    loadImage(bypassCache: false)
  }

  func reload() {
    loadImage(bypassCache: true)
  }

  private func loadImage(bypassCache: Bool) {
    imageTask?.cancel()
    imageTask = nil
    loadID = UUID()
    panorama?.node.removeFromParentNode()
    panorama = nil
    guard let uri = currentURI, !uri.isEmpty else { return }
    onLoadStart(["uri": uri])
    guard let url = URL(string: uri),
          let scheme = url.scheme?.lowercased(),
          ["http", "https", "file"].contains(scheme),
          url.isFileURL ? !url.path.isEmpty : !(url.host ?? "").isEmpty else {
      onLoadError(["code": "INVALID_URI", "message": "Expected an http, https or file URI."])
      return
    }
    let requestID = loadID
    if url.isFileURL {
      DispatchQueue.global(qos: .userInitiated).async { [weak self] in
        do {
          let data = try Data(contentsOf: url, options: .mappedIfSafe)
          let image = UIImage(data: data).flatMap(PanoramaTiles.init)
          DispatchQueue.main.async { [weak self] in
            self?.finishLoad(image, id: requestID)
          }
        } catch {
          DispatchQueue.main.async { [weak self] in
            self?.finishLoad(nil, id: requestID, code: "FILE_ERROR", message: error.localizedDescription)
          }
        }
      }
      return
    }
    var request = URLRequest(url: url)
    if bypassCache { request.cachePolicy = .reloadIgnoringLocalCacheData }
    request.allHTTPHeaderFields = currentHeaders
    imageTask = URLSession.shared.dataTask(with: request) { [weak self] data, response, error in
      let status = (response as? HTTPURLResponse)?.statusCode
      let image = error == nil && status.map({ (200..<300).contains($0) }) == true
        ? data.flatMap { UIImage(data: $0) }.flatMap(PanoramaTiles.init) : nil
      DispatchQueue.main.async { [weak self] in
        if let error {
          let code: String
          switch (error as? URLError)?.code {
          case .timedOut: code = "TIMEOUT"
          case .badURL, .unsupportedURL: code = "INVALID_URI"
          default: code = "NETWORK_ERROR"
          }
          self?.finishLoad(nil, id: requestID, code: code, message: error.localizedDescription)
        } else if let status, !(200..<300).contains(status) {
          self?.finishLoad(nil, id: requestID, code: "HTTP_ERROR", message: "HTTP \(status)", status: status)
        } else if status == nil {
          self?.finishLoad(nil, id: requestID, code: "UNKNOWN", message: "Missing HTTP response.")
        } else {
          self?.finishLoad(image, id: requestID)
        }
      }
    }
    imageTask?.resume()
  }

  private func finishLoad(_ image: PanoramaTiles?, id: UUID, code: String = "DECODE_ERROR",
                          message: String = "Unable to decode panorama image.", status: Int? = nil) {
    guard id == loadID else { return }
    imageTask = nil
    guard let image else {
      var payload: [String: Any] = ["code": code, "message": message]
      if let status { payload["statusCode"] = status }
      onLoadError(payload)
      return
    }
    panorama = image
    sceneView.scene?.rootNode.addChildNode(image.node)
    image.onReady = { [weak self, weak image] in
      guard let self, let image, self.loadID == id else { return }
      self.onLoadEnd(["width": image.width, "height": image.height])
    }
    image.onError = { [weak self] in
      guard let self, self.loadID == id else { return }
      self.onLoadError(["code": "DECODE_ERROR", "message": "Unable to decode panorama tile."])
    }
    updateTiles()
  }

  func setYaw(_ value: Double) {
    guard value.isFinite else { return }
    yaw = value.truncatingRemainder(dividingBy: 360)
    updateCamera()
  }

  func setPitch(_ value: Double) {
    guard value.isFinite else { return }
    pitch = min(89, max(-89, value))
    updateCamera()
  }

  func setZoom(_ value: Double) {
    guard value.isFinite else { return }
    zoom = min(4, max(1, value))
    updateCamera()
  }

  func setEnableGestures(_ enabled: Bool) {
    panGesture.isEnabled = enabled
    pinchGesture.isEnabled = enabled
  }

  /// Recenter fused gyroscope/accelerometer motion and clear accumulated drag.
  /// Keep the configured yaw and pitch and restore 1× zoom.
  func reset() {
    stopMotion() // Invalidate queued samples before accepting a fresh reference.
    let identity = simd_quatf(angle: 0, axis: SIMD3<Float>(0, 1, 0))
    needsInitialTilt = true
    motionOffset = motionEnabled && useInitialTilt ? lastScreen.map { PanoramaCameraRotation.initialTilt(screen: $0) } ?? identity : identity
    motionAnchor = motionOffset
    gestureRotation = identity
    zoom = 1.0
    pinchStartZoom = zoom
    pinchGesture.scale = 1.0
    panStartRotation = identity
    panStartMotion = identity
    motionInterfaceOrientation = nil
    panGesture.setTranslation(.zero, in: sceneView)
    updateCamera()
    emitCameraChange()
    updateMotionState()
  }

  func setEnableMotion(_ enabled: Bool) {
    guard enabled != motionEnabled else { return }
    if enabled { needsInitialTilt = true }
    motionEnabled = enabled
    updateMotionState()
  }

  @objc private func updateMotionState() {
    let shouldRun = motionEnabled && window != nil && UIApplication.shared.applicationState == .active
    guard shouldRun else {
      stopMotion()
      return
    }
    guard !motionManager.isDeviceMotionActive else { return }
    guard motionManager.isDeviceMotionAvailable,
          CMMotionManager.availableAttitudeReferenceFrames().contains(.xArbitraryZVertical) else {
      onError(["code": "MOTION_UNAVAILABLE", "message": "Device motion is unavailable on this device."])
      return
    }
    motionReference = nil
    motionSession = UUID()
    let session = motionSession
    motionManager.deviceMotionUpdateInterval = 1.0 / 60.0
    motionManager.startDeviceMotionUpdates(using: .xArbitraryZVertical, to: motionQueue) { [weak self] motion, error in
      DispatchQueue.main.async { [weak self] in
        guard let self, self.motionSession == session else { return }
        if let error {
          self.motionManager.stopDeviceMotionUpdates()
          self.motionSession = UUID()
          self.onError(["code": "MOTION_ERROR", "message": error.localizedDescription])
          return
        }
        guard let motion else { return }
        self.applyMotion(motion)
      }
    }
  }

  @objc private func stopMotion() {
    motionSession = UUID()
    motionManager.stopDeviceMotionUpdates()
    motionReference = nil
  }

  private func applyMotion(_ motion: CMDeviceMotion) {
    let orientation = window?.windowScene?.interfaceOrientation ?? .portrait
    if orientation != motionInterfaceOrientation {
      motionInterfaceOrientation = orientation
      motionReference = nil
    }
    // CoreMotion's quaternion maps device coordinates to its reference frame.
    // Rotate the screen axes for landscape before computing the relative rotation.
    let angle: Float
    switch orientation {
    case .landscapeLeft: angle = .pi / 2
    case .landscapeRight: angle = -.pi / 2
    case .portraitUpsideDown: angle = .pi
    default: angle = 0
    }
    let q = motion.attitude.quaternion
    let device = simd_quatf(ix: Float(q.x), iy: Float(q.y), iz: Float(q.z), r: Float(q.w))
    let screen = simd_normalize(device * simd_quatf(angle: angle, axis: SIMD3<Float>(0, 0, 1)))
    lastScreen = screen
    guard let reference = motionReference else {
      if needsInitialTilt {
        motionOffset = useInitialTilt ? PanoramaCameraRotation.initialTilt(screen: screen) : simd_quatf(angle: 0, axis: [0, 1, 0])
        needsInitialTilt = false
        updateCamera()
        emitCameraChange()
      }
      motionReference = screen
      motionAnchor = motionOffset
      return
    }
    motionOffset = simd_normalize(motionAnchor * reference.inverse * screen)
    updateCamera()
    emitCameraChange()
  }

  private func updateCamera() {
    let horizontal = simd_quatf(angle: Float(yaw * .pi / 180), axis: SIMD3<Float>(0, 1, 0))
    let vertical = simd_quatf(angle: Float(pitch * .pi / 180), axis: SIMD3<Float>(1, 0, 0))
    cameraNode.simdOrientation = simd_normalize(horizontal * vertical * gestureRotation * motionOffset)
    cameraNode.camera?.fieldOfView = 75 / zoom
    updateTiles()
  }

  private func updateTiles() {
    guard bounds.width > 0, bounds.height > 0 else { return }
    let tangent = Float(tan(75 / zoom * .pi / 360))
    panorama?.update(cameraNode.simdOrientation.inverse,
                     tangent * Float(bounds.width / bounds.height), tangent)
  }

  private func emitCameraChange() {
    let angles = cameraNode.eulerAngles
    onCameraChange(["yaw": Double(angles.y) * 180 / .pi,
                    "pitch": Double(angles.x) * 180 / .pi, "zoom": zoom])
  }

  @objc private func handlePan(_ gesture: UIPanGestureRecognizer) {
    if gesture.state == .began {
      panStartRotation = gestureRotation
      panStartMotion = motionOffset
    }
    let translation = gesture.translation(in: sceneView)
    let degreesPerPoint = (75 / zoom) / Double(max(sceneView.bounds.height, 1))
    // Use total displacement from the start so a closed path cannot accumulate roll.
    gestureRotation = PanoramaCameraRotation.applyingPan(
      to: panStartRotation, motion: panStartMotion,
      horizontal: Float(Double(translation.x) * degreesPerPoint * .pi / 180),
      vertical: Float(Double(translation.y) * degreesPerPoint * .pi / 180)
    )
    updateCamera()
    emitCameraChange()
  }

  @objc private func handlePinch(_ gesture: UIPinchGestureRecognizer) {
    if gesture.state == .began { pinchStartZoom = zoom }
    setZoom(pinchStartZoom * Double(gesture.scale))
    emitCameraChange()
  }

  @objc private func handleTap() {
    onTap([:])
  }
}

private final class PanoramaTiles {
  private struct Tile {
    let core: CGRect
    let region: CGRect
    let points: [SIMD3<Float>]
    let radius: Float

    init(_ core: CGRect, _ region: CGRect, _ w: CGFloat, _ h: CGFloat) {
      self.core = core
      self.region = region
      // A sphere around each cell center bounds the curved surface even at the poles.
      let dx = core.width / w * 2 * .pi, dy = core.height / h * .pi
      let nx = max(1, Int(ceil(dx * 16))), ny = max(1, Int(ceil(dy * 16)))
      radius = Float(hypot(dx / CGFloat(nx), dy / CGFloat(ny)) * 0.5) + 0.00001
      var centers = [SIMD3<Float>]()
      for j in 0..<ny {
        let lat = (0.5 - core.minY / h) * .pi - (CGFloat(j) + 0.5) * dy / CGFloat(ny)
        for i in 0..<nx {
          let lon = (core.minX / w - 0.5) * 2 * .pi + (CGFloat(i) + 0.5) * dx / CGFloat(nx)
          centers.append(SIMD3(Float(cos(lat) * sin(lon)), Float(sin(lat)), Float(-cos(lat) * cos(lon))))
        }
      }
      points = centers
    }

    func visible(_ inverse: simd_quatf, _ sx: Float, _ sy: Float) -> Bool {
      let rx = radius * sqrt(1 + sx * sx), ry = radius * sqrt(1 + sy * sy)
      return points.contains {
        let p = inverse.act($0)
        return p.z <= radius && abs(p.x) <= rx - p.z * sx && abs(p.y) <= ry - p.z * sy
      }
    }
  }

  private let source: CGImage
  private var tiles = [Tile]()
  private var visible = [Int]()
  private var resident = [Int: SCNNode]()
  private var busy = false
  private var failed = false
  var onReady: (() -> Void)?
  var onError: (() -> Void)?
  let node = SCNNode()
  let width: Int
  let height: Int

  init?(_ image: UIImage) {
    guard let original = image.cgImage else { return nil }
    width = original.width
    height = original.height
    let longest = max(width, height)
    let scale = min(1.0, 32768.0 / Double(longest),
                    sqrt(96_000_000 / (Double(width) * Double(height))))
    if scale < 1 || image.imageOrientation != .up {
      let size = CGSize(width: max(1, floor(image.size.width * image.scale * scale)),
                        height: max(1, floor(image.size.height * image.scale * scale)))
      guard let resized = image.preparingThumbnail(of: size)?.cgImage else { return nil }
      source = resized
    } else {
      source = original
    }

    let w = source.width, h = source.height
    let full = CGRect(x: 0, y: 0, width: w, height: h)
    let needsTiles = max(w,h) > 2048
    let preview: UIImage
    if needsTiles {
      guard let small = image.preparingThumbnail(of: CGSize(width: 2048, height: 2048)) else { return nil }
      preview = small
    } else {
      preview = UIImage(cgImage: source)
    }
    let background = makeNode(full, full, preview)
    background.scale = SCNVector3(1.1, 1.1, 1.1)
    node.addChildNode(background)
    guard needsTiles else { return }
    let columns = (w + 2045) / 2046, rows = (h + 2045) / 2046
    for row in 0..<rows {
      for column in 0..<columns {
        let x = column * w / columns, y = row * h / rows
        let core = CGRect(x: x, y: y, width: (column + 1) * w / columns - x,
                          height: (row + 1) * h / rows - y)
        let region = core.insetBy(dx: -1, dy: -1).intersection(full)
        tiles.append(Tile(core, region, CGFloat(w), CGFloat(h)))
      }
    }
  }

  private func makeNode(_ core: CGRect, _ region: CGRect, _ image: UIImage) -> SCNNode {
    let mesh = Self.patch(core, region, CGFloat(source.width), CGFloat(source.height))
    let material = SCNMaterial()
    material.lightingModel = .constant
    material.isDoubleSided = true
    material.diffuse.contents = image
    material.diffuse.mipFilter = .none
    mesh.firstMaterial = material
    return SCNNode(geometry: mesh)
  }

  func update(_ inverse: simd_quatf, _ sx: Float, _ sy: Float) {
    visible = tiles.indices.filter { tiles[$0].visible(inverse, sx, sy) }
    for index in Array(resident.keys) where !visible.contains(index) {
      resident.removeValue(forKey: index)?.removeFromParentNode()
    }
    loadNext()
  }

  private func loadNext() {
    guard !busy, !failed else { return }
    guard let index = visible.first(where: { resident[$0] == nil }) else {
      let callback = onReady
      onReady = nil
      callback?()
      return
    }
    busy = true
    let tile = tiles[index]
    DispatchQueue.global(qos: .userInitiated).async { [weak self, source] in
      guard self != nil else { return }
      let image = source.cropping(to: tile.region).flatMap { UIImage(cgImage: $0).preparingForDisplay() }
      DispatchQueue.main.async { [weak self] in
        guard let self else { return }
        self.busy = false
        if self.visible.contains(index) {
          guard let image else {
            self.failed = true
            self.onError?()
            return
          }
          let patch = self.makeNode(tile.core, tile.region, image)
          self.resident[index] = patch
          self.node.addChildNode(patch)
        }
        self.loadNext()
      }
    }
  }

  // Map the image center to -Z. Adjacent patches share boundary positions
  // but sample one extra pixel on each internal edge for bilinear filtering.
  private static func patch(_ core: CGRect, _ region: CGRect,
                            _ w: CGFloat, _ h: CGFloat) -> SCNGeometry {
    let nx = Int(ceil(128 * core.width / w))
    let ny = Int(ceil(64 * core.height / h))
    var vertices = [SCNVector3]()
    var uv = [CGPoint]()
    var indices = [Int32]()
    for j in 0...ny {
      let y = core.minY + core.height * CGFloat(j) / CGFloat(ny)
      let latitude = (0.5 - y / h) * .pi
      let radius = (y == 0 || y == h) ? 0 : 10 * cos(latitude)
      for i in 0...nx {
        let x = core.minX + core.width * CGFloat(i) / CGFloat(nx)
        let longitude = ((x == w ? 0 : x) / w - 0.5) * 2 * .pi
        vertices.append(SCNVector3(Float(radius * sin(longitude)), Float(10 * sin(latitude)),
                                   Float(-radius * cos(longitude))))
        uv.append(CGPoint(x: (x - region.minX) / region.width,
                          y: (y - region.minY) / region.height))
        if i < nx && j < ny {
          let a = Int32(j * (nx + 1) + i), b = a + Int32(nx + 1)
          indices += [a, b, a + 1, a + 1, b, b + 1]
        }
      }
    }
    return SCNGeometry(sources: [SCNGeometrySource(vertices: vertices),
                                 SCNGeometrySource(textureCoordinates: uv)],
                       elements: [SCNGeometryElement(indices: indices, primitiveType: .triangles)])
  }
}
