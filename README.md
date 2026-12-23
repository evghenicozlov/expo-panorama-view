# expo-panorama-view

Native 360° photo viewer for Expo and React Native. The panorama renderer is implemented on **iOS and Android**. Web still contains the generated placeholder view.

## Usage (iOS and Android)

Use an equirectangular panorama covering 360° × 180°, ideally with a 2:1 aspect ratio. Ordinary photos will appear stretched. With `yaw={0}` and `pitch={0}` (the defaults), the camera starts at the center of the photo. `reset()` returns to this center unless custom base angles are configured.

```tsx
import { ExpoPanoramaView } from 'expo-panorama-view';

export function PanoramaScreen() {
  return (
    <ExpoPanoramaView
      source={{ uri: 'https://your-server.example/panorama.jpg' }}
      yaw={0}
      pitch={0}
      zoom={1}
      enableGestures
      enableMotion
      onLoadEnd={({ nativeEvent }) => console.log(nativeEvent.width, nativeEvent.height)}
      onError={({ nativeEvent }) => console.warn(nativeEvent.message)}
      onLoadError={({ nativeEvent }) => console.warn(nativeEvent.message)}
      style={{ flex: 1 }}
    />
  );
}
```

`source` accepts `{ uri: string, headers?: Record<string, string> }` with an HTTPS, HTTP, or local `file://` URI. Prefer HTTPS; iOS transport security can block HTTP. Resolve bundled assets to a local URI before passing them. Changing or removing the source cancels the previous request and clears the previous image.

Call `ref.current?.reload()` on iOS or Android to cancel any pending load and read the current URI again with the same headers, bypassing the local HTTP cache. Camera orientation and zoom stay unchanged. With no source this does nothing. The promise resolves when the command runs. Use `onLoadEnd` or `onLoadError` for the result.

On iOS and Android, changing the headers reloads the image even when the URI stays the same. Local files ignore request headers.

```tsx
<ExpoPanoramaView
  source={{ uri, headers: { Authorization: `Bearer ${token}` } }}
  style={{ flex: 1 }}
/>
```

Drag to look around; pinch to zoom. Dragging rotates around the current camera’s screen axes, including when the phone is tilted or in landscape. Gesture rotation is stored separately from the base `yaw` and `pitch` props, so dragging can look past the base pitch limits. `yaw` and `pitch` are degrees. Pitch is limited to −89…89; zoom is limited to 1…4. Gestures update the camera internally and emit `onCameraChange` with `{ yaw, pitch, zoom }` under `nativeEvent`. Changing a camera prop updates that camera value. `enableGestures` defaults to `true`. `onTap` is also available.

The iOS renderer uses SceneKit; Android uses OpenGL ES 2.0. Neither needs third-party renderer dependencies. Video and Street View are not implemented.

## Motion controls (iOS and Android)

With motion enabled, `useInitialTilt` defaults to `false`. Starting motion or calling `reset()` treats the current phone pose as neutral and tracks subsequent movement relative to it. Set `useInitialTilt={true}` to include the phone’s physical tilt. Changing this prop takes effect on the next motion start or reset.

Set `enableMotion` to follow the phone using CoreMotion (gyroscope and accelerometer). It defaults to `false`. The first sensor sample anchors the current view, so enabling motion does not jump to an absolute heading. Portrait and landscape screen axes are supported. Drag and pinch remain available; `enableGestures={false}` disables them independently.

Motion stops when the view leaves its window or the app becomes inactive, and resumes with a new anchor. Turning motion off freezes the current orientation. `onCameraChange` reports the rendered camera angles (Euler degrees, which can wrap at ±180°). Sensor errors and unavailable hardware are reported through `onError`; gestures still work. Test on a physical iPhone — the simulator does not provide device motion.

## Development

This module requires a native development build; it is not included in Expo Go. After changing Swift code, rebuild the example:

```sh
cd example
npx expo run:ios
```

## Rotation regression check

```sh
xcrun swiftc ios/PanoramaCameraRotation.swift tests/panorama-rotation/main.swift -o /tmp/panorama-rotation-test
/tmp/panorama-rotation-test
```

Checks screen-relative pan in portrait, landscape, upside-down and tilted poses, and quaternion stability over repeated gestures.

If the example cannot find the native module after updating CocoaPods, run `pod install` with `example/ios` as the working directory, then rebuild the app. Running CocoaPods from the package root can generate the module provider using the wrong Expo configuration. JavaScript refresh alone cannot restore a missing native registration.

```sh
cd example/ios
pod install
cd ..
npx expo run:ios
```

## Reset motion (iOS and Android)

Use a typed ref to reset the fused gyroscope/accelerometer reference:

```tsx
import { useRef } from 'react';
import { Button } from 'react-native';
import { ExpoPanoramaView, type ExpoPanoramaViewRef } from 'expo-panorama-view';

export function Panorama() {
  const ref = useRef<ExpoPanoramaViewRef>(null);
  return (
    <>
      <ExpoPanoramaView
        ref={ref}
        source={{ uri: 'https://pannellum.org/images/alma.jpg' }}
        enableMotion
        style={{ flex: 1 }}
      />
      <Button title="Reset" onPress={() => {
        ref.current?.reset().catch(console.warn);
      }} />
    </>
  );
}
```

`reset(): Promise<void>` clears device and drag rotation, keeps the configured `yaw` and `pitch`, restores 1× zoom, emits `onCameraChange`, and takes the next fresh motion sample as its reference. It also works with motion disabled. It recenters the viewer rather than physically calibrating the sensors. The promise resolves after the reset is applied; the next sensor sample arrives asynchronously. Rebuild the native app after adding this method.

## Large panoramas

Both platforms download the full source file. A low-resolution preview stays visible while the viewer loads detailed tiles (up to 2048 pixels per side) in the background. Camera movement, zoom and viewport changes update the visible set. Tiles include a small overlap for filtering and a conservative visibility margin at the screen edges. The viewer releases off-screen detail textures. iOS retains the source CGImage, so peak CPU memory still depends on image size. Android decodes regions from the downloaded file.

## Android

Uses OpenGL ES 2.0 without third-party renderer dependencies. The center of the image is the default view. The API, screen-relative gestures, events, and `reset()` match iOS. Motion uses the fused game rotation vector (gyroscope/accelerometer), with rotation vector as a fallback. If unavailable, `onError` reports it and gestures remain usable.

HTTP(S) and `file://` sources are supported. Prefer HTTPS; Android may block cleartext HTTP according to the host app’s network configuration. Android streams up to 128 MiB into a temporary file and decodes regions separately. Images above 96 megapixels or 32768 pixels per side are downsampled (in powers of two on Android). `onLoadEnd` reports original dimensions.

```sh
cd example
npx expo run:android
```

Test motion on a physical device. The example’s Reset position button works on both native platforms.

## Loading events

`onLoadStart` fires before loading each non-empty source on iOS and Android, including local files. Its payload is `{ nativeEvent: { uri: string } }`. Clearing the source does not trigger it. Finish the loading indicator on success, load failure or a rendering failure. Motion errors do not interrupt image loading.

```tsx
<ExpoPanoramaView
  source={{ uri }}
  onLoadStart={() => setLoading(true)}
  onLoadEnd={() => setLoading(false)}
  onLoadError={({ nativeEvent: error }) => {
    setLoading(false);
    if (error.code === 'HTTP_ERROR') console.warn(error.statusCode);
    console.warn(error.code, error.message);
  }}
  onError={({ nativeEvent: error }) => {
    if (error.code === 'RENDER_ERROR') setLoading(false);
    console.warn(error.code, error.message);
  }}
  style={{ flex: 1 }}
/>
```

## Error codes

Both callbacks include a stable `code` and a diagnostic `message` in `nativeEvent`. Only `HTTP_ERROR` includes a numeric `statusCode`. The package exports `PanoramaLoadError` and `PanoramaError` for the payloads, and `PanoramaLoadErrorCode` and `PanoramaErrorCode` for their code unions.

| Callback | Code | Meaning |
| --- | --- | --- |
| `onLoadError` | `INVALID_URI` | Malformed URI or unsupported scheme |
| `onLoadError` | `NETWORK_ERROR` | Network request failed |
| `onLoadError` | `TIMEOUT` | Network request timed out |
| `onLoadError` | `HTTP_ERROR` | HTTP response outside 200–299 |
| `onLoadError` | `FILE_ERROR` | Local file or temporary storage error |
| `onLoadError` | `IMAGE_TOO_LARGE` | Android's 128 MiB input limit exceeded |
| `onLoadError` | `DECODE_ERROR` | Image or tile decoding failed |
| `onLoadError` | `UNKNOWN` | Other load failure |
| `onError` | `MOTION_UNAVAILABLE` | Device motion unavailable |
| `onError` | `MOTION_ERROR` | Motion startup or tracking failed |
| `onError` | `RENDER_ERROR` | Android OpenGL initialization or texture upload failed |
