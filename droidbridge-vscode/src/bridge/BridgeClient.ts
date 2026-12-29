import * as fs from 'node:fs/promises';
import * as http from 'node:http';
import * as path from 'node:path';
import { randomUUID } from 'node:crypto';
import * as vscode from 'vscode';
import WebSocket from 'ws';
import {
  ActiveDeviceConnection,
  AppBehaviorEventItem,
  DBPK_MAGIC,
  DBPK_TYPE_CHUNK,
  DBPK_TYPE_FINISH,
  DBPK_TYPE_METADATA,
  DBSF_MAGIC,
  DeviceReadinessStatus,
  PerfSnapshot,
  ProtocolEnvelope,
  TransportType,
  UnifiedLogEntry
} from '../types';

export interface DbsfFrame {
  width: number;
  height: number;
  timestamp: number;
  jpegBase64: string;
}

export interface ConnectOptions {
  id: string;
  name: string;
  transport: TransportType;
  serial?: string;
  host: string;
  wsPort: number;
  httpPort: number;
  token?: string;
}

interface PendingRequest {
  resolve: (payload: Record<string, unknown>) => void;
  reject: (err: Error) => void;
  timer: NodeJS.Timeout;
}

export class BridgeClient implements vscode.Disposable {
  private ws: WebSocket | undefined;
  private pingTimer: NodeJS.Timeout | undefined;
  private reconnectTimer: NodeJS.Timeout | undefined;
  private reconnectAttempts = 0;
  private intentionalDisconnect = false;
  private lastOptions: ConnectOptions | undefined;
  private pending = new Map<string, PendingRequest>();
  private logsBuffer: UnifiedLogEntry[] = [];
  private appEventsBuffer: AppBehaviorEventItem[] = [];
  private latestPerf: PerfSnapshot | undefined;
  private activeConnection: ActiveDeviceConnection | undefined;
  private authToken: string | undefined;

  private readonly _onConnectionChanged = new vscode.EventEmitter<ActiveDeviceConnection | undefined>();
  readonly onConnectionChanged = this._onConnectionChanged.event;

  private readonly _onFrame = new vscode.EventEmitter<DbsfFrame>();
  readonly onFrame = this._onFrame.event;

  private readonly _onLogsAppended = new vscode.EventEmitter<UnifiedLogEntry[]>();
  readonly onLogsAppended = this._onLogsAppended.event;

  private readonly _onAppEvent = new vscode.EventEmitter<AppBehaviorEventItem>();
  readonly onAppEvent = this._onAppEvent.event;

  private readonly _onPerfUpdated = new vscode.EventEmitter<PerfSnapshot>();
  readonly onPerfUpdated = this._onPerfUpdated.event;

  private readonly _onInstallStatus = new vscode.EventEmitter<Record<string, unknown>>();
  readonly onInstallStatus = this._onInstallStatus.event;

  private readonly _onStreamStatus = new vscode.EventEmitter<Record<string, unknown>>();
  readonly onStreamStatus = this._onStreamStatus.event;

  private readonly _onScreenRecord = new vscode.EventEmitter<Record<string, unknown>>();
  readonly onScreenRecord = this._onScreenRecord.event;

  private readonly _onStageInteraction = new vscode.EventEmitter<Record<string, unknown>>();
  readonly onStageInteraction = this._onStageInteraction.event;

  private readonly _onNeedsUsbRefresh = new vscode.EventEmitter<string>();
  readonly onNeedsUsbRefresh = this._onNeedsUsbRefresh.event;

  get connection(): ActiveDeviceConnection | undefined {
    return this.activeConnection;
  }

  get lastTarget(): ConnectOptions | undefined {
    return this.lastOptions;
  }

  get isConnected(): boolean {
    return Boolean(
      this.ws &&
        this.ws.readyState === WebSocket.OPEN &&
        this.activeConnection?.authenticated &&
        !this.activeConnection.reconnecting
    );
  }

  get logs(): UnifiedLogEntry[] {
    return this.logsBuffer;
  }

  get appEvents(): AppBehaviorEventItem[] {
    return this.appEventsBuffer;
  }

  get perf(): PerfSnapshot | undefined {
    return this.latestPerf;
  }

  async connect(options: ConnectOptions): Promise<ActiveDeviceConnection> {
    this.clearReconnectTimer();
    this.intentionalDisconnect = true;
    this.closeCurrentSocket();
    this.intentionalDisconnect = false;
    this.reconnectAttempts = 0;
    this.lastOptions = { ...options };
    this.authToken = options.token;

    return this.openSocket(options);
  }

  private async openSocket(options: ConnectOptions): Promise<ActiveDeviceConnection> {
    const wsUrl = `ws://${options.host}:${options.wsPort}/ws`;
    const conn: ActiveDeviceConnection = {
      id: options.id,
      name: options.name,
      transport: options.transport,
      serial: options.serial,
      host: options.host,
      wsPort: options.wsPort,
      httpPort: options.httpPort,
      authenticated: options.transport === 'usb',
      reconnecting: false,
      latencyMs: 0
    };

    return new Promise((resolve, reject) => {
      const ws = new WebSocket(wsUrl);
      this.ws = ws;
      let settled = false;

      const connectTimeout = setTimeout(() => {
        if (!settled) {
          settled = true;
          this.closeCurrentSocket();
          reject(new Error(`Timed out connecting to ${wsUrl}`));
        }
      }, 7000);

      ws.on('open', async () => {
        this.reconnectAttempts = 0;
        if (options.token) {
          this.sendRawEnvelope('auth', {
            token: options.token,
            ide_name: 'VS Code (DroidBridge)',
            ide_type: 'VSCODE'
          });
        } else if (options.transport === 'usb') {
          this.sendRawEnvelope('ping', { client: 'VS Code (DroidBridge)' });
        }

        this.activeConnection = conn;
        this.startHeartbeat();
        const readiness = await this.fetchStatus().catch(() => undefined);
        if (readiness) {
          conn.readiness = readiness;
          if (readiness.model) {
            conn.name = readiness.model;
          }
        }
        this._onConnectionChanged.fire({ ...conn });

        if (!settled) {
          settled = true;
          clearTimeout(connectTimeout);
          resolve(conn);
        }
      });

      ws.on('message', (data: WebSocket.RawData, isBinary: boolean) => {
        const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
        if (isBinary || (buf.length >= 16 && buf.subarray(0, 4).equals(DBSF_MAGIC))) {
          this.handleBinaryFrame(buf);
        } else {
          this.handleTextFrame(buf.toString('utf8'));
        }
      });

      ws.on('close', () => {
        const wasSettled = settled;
        settled = true;
        clearTimeout(connectTimeout);
        this.handleSocketDrop();
        if (!wasSettled) {
          reject(new Error(`WebSocket closed before handshake (${wsUrl})`));
        }
      });

      ws.on('error', (err) => {
        if (!settled) {
          settled = true;
          clearTimeout(connectTimeout);
          this.handleSocketDrop();
          reject(err);
        }
      });
    });
  }

  disconnect(): void {
    this.intentionalDisconnect = true;
    this.clearReconnectTimer();
    this.closeCurrentSocket();
    this.lastOptions = undefined;
    if (this.activeConnection) {
      this.activeConnection = undefined;
      this._onConnectionChanged.fire(undefined);
    }
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = undefined;
    }
  }

  private closeCurrentSocket(): void {
    if (this.pingTimer) {
      clearInterval(this.pingTimer);
      this.pingTimer = undefined;
    }
    if (this.ws) {
      try {
        this.ws.removeAllListeners();
        this.ws.close();
      } catch {
        // ignore
      }
      this.ws = undefined;
    }
    for (const req of this.pending.values()) {
      clearTimeout(req.timer);
      req.reject(new Error('Device disconnected'));
    }
    this.pending.clear();
  }

  private handleSocketDrop(): void {
    this.closeCurrentSocket();

    if (this.intentionalDisconnect || !this.lastOptions) {
      if (this.activeConnection) {
        this.activeConnection = undefined;
        this._onConnectionChanged.fire(undefined);
      }
      return;
    }

    const autoReconnect = vscode.workspace
      .getConfiguration('droidbridge')
      .get<boolean>('autoReconnect', true);

    if (!autoReconnect || this.reconnectAttempts >= 6) {
      this.activeConnection = undefined;
      this._onConnectionChanged.fire(undefined);
      return;
    }

    const target = this.lastOptions;
    this.reconnectAttempts += 1;
    const delayMs = Math.min(6000, 1400 * this.reconnectAttempts);

    this.activeConnection = {
      id: target.id,
      name: target.name,
      transport: target.transport,
      serial: target.serial,
      host: target.host,
      wsPort: target.wsPort,
      httpPort: target.httpPort,
      authenticated: false,
      reconnecting: true,
      latencyMs: 0
    };
    this._onConnectionChanged.fire({ ...this.activeConnection });

    this.clearReconnectTimer();
    this.reconnectTimer = setTimeout(async () => {
      if (this.intentionalDisconnect || !this.lastOptions) return;
      if (target.transport === 'usb' && target.serial) {
        this._onNeedsUsbRefresh.fire(target.serial);
      }
      try {
        await this.openSocket(target);
      } catch {
        // openSocket failure triggers another backoff step via close/error handler
      }
    }, delayMs);
  }

  private startHeartbeat(): void {
    if (this.pingTimer) clearInterval(this.pingTimer);
    this.pingTimer = setInterval(() => {
      if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return;
      const sentAt = Date.now();
      void this.sendCommand('ping', { ts: sentAt }, 4000)
        .then(() => {
          if (this.activeConnection) {
            this.activeConnection.latencyMs = Math.max(1, Date.now() - sentAt);
            this._onConnectionChanged.fire({ ...this.activeConnection });
          }
        })
        .catch(() => {
          // ignore transient ping timeout
        });
    }, 5000);
  }

  private sendRawEnvelope(type: string, payload: Record<string, unknown>, requestId?: string): void {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) {
      throw new Error('Not connected to DroidBridge device');
    }
    const frame: ProtocolEnvelope = {
      type,
      request_id: requestId,
      timestamp: Date.now(),
      payload
    };
    this.ws.send(JSON.stringify(frame));
  }

  async sendCommand(
    type: string,
    payload: Record<string, unknown> = {},
    timeoutMs = 15000
  ): Promise<Record<string, unknown>> {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) {
      throw new Error('No active DroidBridge device connection');
    }
    const requestId = randomUUID();
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(requestId);
        reject(new Error(`DroidBridge command "${type}" timed out`));
      }, timeoutMs);
      this.pending.set(requestId, { resolve, reject, timer });
      try {
        this.sendRawEnvelope(type, payload, requestId);
      } catch (err) {
        clearTimeout(timer);
        this.pending.delete(requestId);
        reject(err instanceof Error ? err : new Error(String(err)));
      }
    });
  }

  private handleBinaryFrame(buf: Buffer): void {
    if (buf.length < 16 || !buf.subarray(0, 4).equals(DBSF_MAGIC)) return;
    const width = buf.readUInt16BE(4);
    const height = buf.readUInt16BE(6);
    const timestamp = Number(buf.readBigInt64BE(8));
    const jpegBase64 = buf.subarray(16).toString('base64');
    this._onFrame.fire({ width, height, timestamp, jpegBase64 });
  }

  private handleTextFrame(raw: string): void {
    let msg: ProtocolEnvelope;
    try {
      msg = JSON.parse(raw) as ProtocolEnvelope;
    } catch {
      return;
    }

    const payload = (msg.payload ?? {}) as Record<string, unknown>;
    if (msg.request_id && this.pending.has(msg.request_id)) {
      const entry = this.pending.get(msg.request_id)!;
      this.pending.delete(msg.request_id);
      clearTimeout(entry.timer);
      entry.resolve(payload);
    }

    switch (msg.type) {
      case 'connection_status':
      case 'pair_response': {
        if (this.activeConnection && (payload.ok === true || payload.status === 'connected')) {
          this.activeConnection.authenticated = true;
          this.activeConnection.reconnecting = false;
          this._onConnectionChanged.fire({ ...this.activeConnection });
        }
        break;
      }
      case 'logcat_chunk': {
        const lines = Array.isArray(payload.lines)
          ? payload.lines
          : Array.isArray(payload.logs)
          ? payload.logs
          : [];
        const added: UnifiedLogEntry[] = [];
        for (const item of lines) {
          if (!item || typeof item !== 'object') continue;
          const row = item as Record<string, unknown>;
          added.push({
            id: `${row.timestamp ?? Date.now()}_${Math.random().toString(36).slice(2, 7)}`,
            timestamp: Number(row.timestamp ?? Date.now()),
            channel: normalizeChannel(String(row.channel ?? 'logcat')),
            level: normalizeLevel(String(row.level ?? 'I')),
            tag: String(row.tag ?? 'DroidBridge'),
            process: String(row.process ?? ''),
            message: String(row.message ?? '')
          });
        }
        if (added.length > 0) {
          this.appendLogs(added);
        }
        break;
      }
      case 'crash_report': {
        this.appendLogs([
          {
            id: `crash_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
            timestamp: Number(payload.timestamp ?? Date.now()),
            channel: 'crash',
            level: 'E',
            tag: String(payload.tag ?? 'CrashReport'),
            process: String(payload.process ?? ''),
            message: String(payload.trace ?? JSON.stringify(payload))
          }
        ]);
        break;
      }
      case 'app_event': {
        const evt: AppBehaviorEventItem = {
          seq: Number(payload.seq ?? 0),
          timestamp_ms: Number(payload.timestamp_ms ?? Date.now()),
          category: String(payload.category ?? 'app_event'),
          package_name: String(payload.package_name ?? ''),
          class_name: String(payload.class_name ?? ''),
          summary: String(payload.summary ?? ''),
          details:
            payload.details && typeof payload.details === 'object'
              ? (payload.details as Record<string, unknown>)
              : undefined
        };
        this.appEventsBuffer.push(evt);
        if (this.appEventsBuffer.length > 250) {
          this.appEventsBuffer = this.appEventsBuffer.slice(-250);
        }
        this._onAppEvent.fire(evt);
        break;
      }
      case 'perf_metrics': {
        const snap: PerfSnapshot = {
          usedMemoryMb: Number(payload.used_memory_mb ?? 0),
          totalMemoryMb: Number(payload.total_memory_mb ?? 0),
          jvmHeapMb: Number(payload.jvm_heap_mb ?? 0),
          cpuLoadPercent: Number(payload.cpu_load_percent ?? 0),
          droppedFramePercent: Number(payload.dropped_frame_percent ?? 0),
          avgFrameTimeMs: Number(payload.avg_frame_time_ms ?? 0),
          networkRxKbps: Number(payload.network_rx_kbps ?? 0),
          networkTxKbps: Number(payload.network_tx_kbps ?? 0),
          timestamp: Date.now()
        };
        this.latestPerf = snap;
        this._onPerfUpdated.fire(snap);
        break;
      }
      case 'install_status':
        this._onInstallStatus.fire(payload);
        break;
      case 'stream_status':
        this._onStreamStatus.fire(payload);
        if (this.activeConnection?.readiness) {
          this.activeConnection.readiness.isStreaming = Boolean(payload.streaming);
          this._onConnectionChanged.fire({ ...this.activeConnection });
        }
        break;
      case 'screen_record':
        this._onScreenRecord.fire(payload);
        break;
      case 'stage_interaction':
        this._onStageInteraction.fire(payload);
        break;
    }
  }

  private appendLogs(entries: UnifiedLogEntry[]): void {
    this.logsBuffer.push(...entries);
    if (this.logsBuffer.length > 1500) {
      this.logsBuffer = this.logsBuffer.slice(this.logsBuffer.length - 1500);
    }
    this._onLogsAppended.fire(entries);
  }

  clearLocalLogs(): void {
    this.logsBuffer = [];
  }

  async uploadApkChunked(
    apkPath: string,
    packageName?: string,
    autoLaunch = true,
    onProgress?: (sentChunks: number, totalChunks: number) => void
  ): Promise<{ transferId: string; totalBytes: number }> {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) {
      throw new Error('Connect to a DroidBridge device before deploying an APK.');
    }

    const fileBytes = await fs.readFile(apkPath);
    const transferId = randomUUID();
    const idBuf = Buffer.from(transferId, 'utf8');
    const chunkSize = 64 * 1024;
    const totalChunks = Math.max(1, Math.ceil(fileBytes.length / chunkSize));

    const metaPayload = Buffer.from(
      JSON.stringify({
        package_name: packageName ?? '',
        auto_launch: autoLaunch,
        total_splits: 1,
        file_name: path.basename(apkPath),
        total_bytes: fileBytes.length
      }),
      'utf8'
    );
    const metaFrame = Buffer.alloc(4 + 1 + 2 + idBuf.length + metaPayload.length);
    DBPK_MAGIC.copy(metaFrame, 0);
    metaFrame.writeUInt8(DBPK_TYPE_METADATA, 4);
    metaFrame.writeUInt16BE(idBuf.length, 5);
    idBuf.copy(metaFrame, 7);
    metaPayload.copy(metaFrame, 7 + idBuf.length);
    this.ws.send(metaFrame);

    for (let i = 0; i < totalChunks; i++) {
      const start = i * chunkSize;
      const slice = fileBytes.subarray(start, Math.min(fileBytes.length, start + chunkSize));
      const frame = Buffer.alloc(4 + 1 + 2 + idBuf.length + 2 + 4 + 4 + slice.length);
      let off = 0;
      DBPK_MAGIC.copy(frame, off);
      off += 4;
      frame.writeUInt8(DBPK_TYPE_CHUNK, off++);
      frame.writeUInt16BE(idBuf.length, off);
      off += 2;
      idBuf.copy(frame, off);
      off += idBuf.length;
      frame.writeUInt16BE(0, off);
      off += 2;
      frame.writeUInt32BE(i, off);
      off += 4;
      frame.writeUInt32BE(totalChunks, off);
      off += 4;
      slice.copy(frame, off);
      this.ws.send(frame);
      onProgress?.(i + 1, totalChunks);
    }

    const finishFrame = Buffer.alloc(4 + 1 + 2 + idBuf.length);
    DBPK_MAGIC.copy(finishFrame, 0);
    finishFrame.writeUInt8(DBPK_TYPE_FINISH, 4);
    finishFrame.writeUInt16BE(idBuf.length, 5);
    idBuf.copy(finishFrame, 7);
    this.ws.send(finishFrame);

    return { transferId, totalBytes: fileBytes.length };
  }

  async fetchStatus(): Promise<DeviceReadinessStatus> {
    const raw = await this.httpRequestJson('GET', '/api/status');
    const orientRaw = String(raw.orientation ?? 'portrait').toLowerCase();
    const status: DeviceReadinessStatus = {
      ok: Boolean(raw.ok),
      model: String(raw.model ?? 'Android Device'),
      androidVersion: String(raw.android_version ?? ''),
      apiLevel: Number(raw.api_level ?? 0),
      resolution: String(raw.resolution ?? ''),
      orientation: orientRaw === 'landscape' ? 'landscape' : 'portrait',
      rotationDeg: Number(raw.rotation_deg ?? 0),
      ipAddress: String(raw.ip_address ?? ''),
      networkTransport: String(raw.network_transport ?? ''),
      batteryPercent: Number(raw.battery_percent ?? 0),
      isCharging: Boolean(raw.is_charging),
      accessibilityEnabled: Boolean(raw.accessibility_enabled),
      screenCaptureGranted: Boolean(raw.screen_capture_granted),
      systemLogcatGranted: Boolean(raw.system_logcat_granted),
      canInstallPackages: Boolean(raw.can_install_packages),
      usbLoopbackTrusted: Boolean(raw.usb_loopback_trusted),
      isStreaming: Boolean(raw.is_streaming),
      streamFps: Number(raw.stream_fps ?? 0),
      isRecording: Boolean(raw.is_recording),
      lastRecordingAvailable: Boolean(raw.last_recording_available),
      lastRecordingName: String(raw.last_recording_name ?? ''),
      lastRecordingSizeBytes: Number(raw.last_recording_size_bytes ?? 0),
      appPackage: String(raw.app_package ?? '')
    };
    if (this.activeConnection) {
      this.activeConnection.readiness = status;
      this._onConnectionChanged.fire({ ...this.activeConnection });
    }
    return status;
  }

  async downloadLatestRecording(destPath: string): Promise<{ ok: boolean; bytes: number; path: string }> {
    const conn = this.activeConnection;
    if (!conn) throw new Error('No active DroidBridge connection');
    const buf = await this.httpRequestBuffer('GET', '/api/recording/latest');
    await fs.mkdir(path.dirname(destPath), { recursive: true });
    await fs.writeFile(destPath, buf);
    return { ok: true, bytes: buf.length, path: destPath };
  }

  async postStageRender(payload: Record<string, unknown>): Promise<Record<string, unknown>> {
    return this.httpRequestJson('POST', '/api/stage/render', payload);
  }

  async forwardMcpJsonRpc(rawJson: string): Promise<string> {
    const conn = this.activeConnection;
    if (!conn) {
      return JSON.stringify({
        jsonrpc: '2.0',
        id: null,
        error: { code: -32000, message: 'No DroidBridge Android device connected in VS Code.' }
      });
    }
    const headers: Record<string, string> = {
      'Content-Type': 'application/json',
      'Content-Length': String(Buffer.byteLength(rawJson))
    };
    if (this.authToken) {
      headers.Authorization = `Bearer ${this.authToken}`;
    }

    return new Promise((resolve, reject) => {
      const req = http.request(
        {
          host: conn.host,
          port: conn.httpPort,
          path: '/mcp',
          method: 'POST',
          headers,
          timeout: 25000
        },
        (res) => {
          const chunks: Buffer[] = [];
          res.on('data', (c: Buffer) => chunks.push(c));
          res.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
        }
      );
      req.on('error', (err) => reject(err));
      req.on('timeout', () => {
        req.destroy();
        reject(new Error('MCP request to device timed out'));
      });
      req.write(rawJson);
      req.end();
    });
  }

  private async httpRequestJson(
    method: 'GET' | 'POST',
    endpointPath: string,
    bodyObj?: Record<string, unknown>
  ): Promise<Record<string, unknown>> {
    const raw = await this.httpRequestBuffer(method, endpointPath, bodyObj ? JSON.stringify(bodyObj) : undefined);
    return JSON.parse(raw.toString('utf8')) as Record<string, unknown>;
  }

  private httpRequestBuffer(
    method: 'GET' | 'POST',
    endpointPath: string,
    bodyStr?: string
  ): Promise<Buffer> {
    const conn = this.activeConnection;
    if (!conn) return Promise.reject(new Error('No active DroidBridge connection'));

    const headers: Record<string, string> = {};
    if (this.authToken) {
      headers.Authorization = `Bearer ${this.authToken}`;
    }
    if (bodyStr !== undefined) {
      headers['Content-Type'] = 'application/json';
      headers['Content-Length'] = String(Buffer.byteLength(bodyStr));
    }

    return new Promise((resolve, reject) => {
      const req = http.request(
        {
          host: conn.host,
          port: conn.httpPort,
          path: endpointPath,
          method,
          headers,
          timeout: 15000
        },
        (res) => {
          const chunks: Buffer[] = [];
          res.on('data', (c: Buffer) => chunks.push(c));
          res.on('end', () => {
            const payload = Buffer.concat(chunks);
            if ((res.statusCode ?? 500) >= 400) {
              reject(new Error(`HTTP ${res.statusCode}: ${payload.toString('utf8')}`));
            } else {
              resolve(payload);
            }
          });
        }
      );
      req.on('error', reject);
      req.on('timeout', () => {
        req.destroy();
        reject(new Error(`HTTP ${method} ${endpointPath} timed out`));
      });
      if (bodyStr !== undefined) req.write(bodyStr);
      req.end();
    });
  }

  dispose(): void {
    this.disconnect();
    this._onConnectionChanged.dispose();
    this._onFrame.dispose();
    this._onLogsAppended.dispose();
    this._onAppEvent.dispose();
    this._onPerfUpdated.dispose();
    this._onInstallStatus.dispose();
    this._onStreamStatus.dispose();
    this._onScreenRecord.dispose();
    this._onStageInteraction.dispose();
    this._onNeedsUsbRefresh.dispose();
  }
}

function normalizeChannel(raw: string): UnifiedLogEntry['channel'] {
  const lower = raw.toLowerCase();
  if (lower === 'backend' || lower === 'crash' || lower === 'perf' || lower === 'agent') {
    return lower;
  }
  return 'logcat';
}

function normalizeLevel(raw: string): UnifiedLogEntry['level'] {
  const up = raw.trim().toUpperCase();
  if (up === 'V' || up === 'D' || up === 'I' || up === 'W' || up === 'E') {
    return up;
  }
  return 'I';
}
