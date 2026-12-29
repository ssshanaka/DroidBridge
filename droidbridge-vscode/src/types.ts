export type TransportType = 'usb' | 'wifi';
export type StreamQualityPreset = 'eco' | 'balanced' | 'smooth';
export type DeviceOrientationMode = 'portrait' | 'landscape' | 'auto';

export interface AdbDevice {
  serial: string;
  state: 'device' | 'offline' | 'unauthorized' | string;
  model: string;
  product: string;
  transportId?: string;
}

export interface DiscoveredWifiDevice {
  id: string;
  serviceName: string;
  host: string;
  wsPort: number;
  httpPort: number;
  serviceType: string;
  discoveredAt: number;
}

export interface DeviceReadinessStatus {
  ok: boolean;
  model: string;
  androidVersion: string;
  apiLevel: number;
  resolution: string;
  orientation: 'portrait' | 'landscape';
  rotationDeg: number;
  ipAddress: string;
  networkTransport: string;
  batteryPercent: number;
  isCharging: boolean;
  accessibilityEnabled: boolean;
  screenCaptureGranted: boolean;
  systemLogcatGranted: boolean;
  canInstallPackages: boolean;
  usbLoopbackTrusted: boolean;
  isStreaming: boolean;
  streamFps: number;
  isRecording: boolean;
  lastRecordingAvailable: boolean;
  lastRecordingName: string;
  lastRecordingSizeBytes: number;
  appPackage: string;
}

export interface ActiveDeviceConnection {
  id: string;
  name: string;
  transport: TransportType;
  serial?: string;
  host: string;
  wsPort: number;
  httpPort: number;
  authenticated: boolean;
  reconnecting?: boolean;
  latencyMs: number;
  readiness?: DeviceReadinessStatus;
}

export interface UnifiedLogEntry {
  id: string;
  timestamp: number;
  channel: 'logcat' | 'backend' | 'crash' | 'perf' | 'agent';
  level: 'V' | 'D' | 'I' | 'W' | 'E';
  tag: string;
  process: string;
  message: string;
}

export interface PerfSnapshot {
  usedMemoryMb: number;
  totalMemoryMb: number;
  jvmHeapMb: number;
  cpuLoadPercent: number;
  droppedFramePercent: number;
  avgFrameTimeMs: number;
  networkRxKbps: number;
  networkTxKbps: number;
  timestamp: number;
}

export interface AgentActivityItem {
  id: string;
  toolName: string;
  summary: string;
  status: 'running' | 'ok' | 'error';
  timestamp: number;
  artifactPath?: string;
}

export interface AgentReticleEvent {
  kind: 'tap' | 'swipe' | 'long_press' | 'text' | 'key';
  x?: number;
  y?: number;
  x2?: number;
  y2?: number;
  label: string;
  timestamp: number;
}

export interface AppBehaviorEventItem {
  seq: number;
  timestamp_ms: number;
  category: string;
  package_name: string;
  class_name: string;
  summary: string;
  details?: Record<string, unknown>;
}

export interface QaScenarioStep {
  label?: string;
  action: string;
  params?: Record<string, unknown>;
  continue_on_failure?: boolean;
}

export interface QaScenarioRequest {
  name: string;
  stop_on_failure?: boolean;
  default_timeout_ms?: number;
  capture_failure_bundle?: boolean;
  steps: QaScenarioStep[];
}

export interface QaScenarioStepResult {
  index: number;
  label: string;
  action: string;
  passed: boolean;
  duration_ms: number;
  summary: string;
  error?: string;
  state_diff?: Record<string, unknown>;
  output?: Record<string, unknown>;
  failure_artifact_path?: string;
}

export interface QaScenarioReport {
  ok: boolean;
  scenario_name: string;
  passed: boolean;
  device: string;
  started_at: string;
  duration_ms: number;
  total_steps: number;
  passed_steps: number;
  failed_steps: number;
  report_path: string;
  steps: QaScenarioStepResult[];
}

export interface ProtocolEnvelope<T = Record<string, unknown>> {
  type: string;
  request_id?: string;
  timestamp: number;
  payload: T;
}

export const DBSF_MAGIC = Buffer.from([0x44, 0x42, 0x53, 0x46]); // "DBSF"
export const DBPK_MAGIC = Buffer.from([0x44, 0x42, 0x50, 0x4b]); // "DBPK"
export const DBPK_TYPE_METADATA = 0x01;
export const DBPK_TYPE_CHUNK = 0x02;
export const DBPK_TYPE_FINISH = 0x03;

export const DROIDBRIDGE_ANDROID_PACKAGE = 'com.aistudio.droidbridge.xkmqpw';
export const DROIDBRIDGE_MAIN_ACTIVITY = `${DROIDBRIDGE_ANDROID_PACKAGE}/com.example.MainActivity`;
export const DROIDBRIDGE_ACCESSIBILITY_SERVICE = `${DROIDBRIDGE_ANDROID_PACKAGE}/com.example.service.DroidBridgeAccessibilityService`;
