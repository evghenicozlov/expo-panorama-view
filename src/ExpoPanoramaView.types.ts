import type { StyleProp, ViewStyle } from 'react-native';

export type OnTapEventPayload = Record<string, never>;
export type PanoramaCamera = { yaw: number; pitch: number; zoom: number };
type ViewEvent<T> = { nativeEvent: T };

export type PanoramaLoadErrorCode =
  | 'INVALID_URI'
  | 'NETWORK_ERROR'
  | 'TIMEOUT'
  | 'HTTP_ERROR'
  | 'FILE_ERROR'
  | 'IMAGE_TOO_LARGE'
  | 'DECODE_ERROR'
  | 'UNKNOWN';

export type PanoramaLoadError =
  | { code: 'HTTP_ERROR'; message: string; statusCode: number }
  | { code: Exclude<PanoramaLoadErrorCode, 'HTTP_ERROR'>; message: string; statusCode?: never };

export type PanoramaErrorCode = 'MOTION_UNAVAILABLE' | 'MOTION_ERROR' | 'RENDER_ERROR';
export type PanoramaError = { code: PanoramaErrorCode; message: string };

export type ExpoPanoramaViewRef = {
  /** iOS/Android: re-anchor device motion and clear drag rotation. Keeps yaw and pitch and resets zoom to 1×. */
  /** Restart image loading with the current source. Observe onLoadEnd or onLoadError for completion. */
  reload(): Promise<void>;
  reset(): Promise<void>;
};

export type ExpoPanoramaViewProps = {
  /** iOS/Android: equirectangular 360° image, ideally 2:1. Supports HTTP(S) and file URIs. */
  source?: {
    uri: string;
    /** Request headers for HTTP(S) images. Ignored for local files. */
    headers?: Record<string, string>;
  };
  /** iOS/Android: horizontal rotation in degrees. Defaults to 0. */
  yaw?: number;
  /** iOS/Android: vertical rotation in degrees, clamped to -89…89. Defaults to 0. */
  pitch?: number;
  /** iOS/Android: magnification, clamped to 1…4. Defaults to 1. */
  zoom?: number;
  /** iOS/Android: enables pan and pinch gestures. Defaults to true. */
  enableGestures?: boolean;
  /** iOS/Android: follows device orientation using fused motion sensors. Defaults to false. */
  enableMotion?: boolean;
  /** Use the physical device tilt when motion starts or reset() is called. Defaults to false. */
  useInitialTilt?: boolean;
  onTap?: (event: ViewEvent<OnTapEventPayload>) => void;
  /** Fired before a non-empty source starts loading, including local files. */
  onLoadStart?: (event: ViewEvent<{ uri: string }>) => void;
  /** Fired when the image loads successfully. Errors emit onLoadError instead. */
  onLoadEnd?: (event: ViewEvent<{ width: number; height: number }>) => void;
  /** Errors unrelated to image loading, including device motion failures. */
  onError?: (event: ViewEvent<PanoramaError>) => void;
  /** Image request, decoding or tile loading failure. */
  onLoadError?: (event: ViewEvent<PanoramaLoadError>) => void;
  onCameraChange?: (event: ViewEvent<PanoramaCamera>) => void;
  style?: StyleProp<ViewStyle>;
};
