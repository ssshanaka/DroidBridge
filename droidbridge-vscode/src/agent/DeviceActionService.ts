import * as fs from 'node:fs/promises';
import * as os from 'node:os';
import * as path from 'node:path';
import * as vscode from 'vscode';
import { BridgeClient } from '../bridge/BridgeClient';
import { AgentActivityItem, AgentReticleEvent } from '../types';

export class DeviceActionService implements vscode.Disposable {
  private activityFeed: AgentActivityItem[] = [];

  private readonly _onActivityChanged = new vscode.EventEmitter<AgentActivityItem[]>();
  readonly onActivityChanged = this._onActivityChanged.event;

  private readonly _onReticle = new vscode.EventEmitter<AgentReticleEvent>();
  readonly onReticle = this._onReticle.event;

  constructor(private readonly bridge: BridgeClient) {}

  get activities(): AgentActivityItem[] {
    return this.activityFeed;
  }

  getCapturesDir(): string {
    const wsFolder = vscode.workspace.workspaceFolders?.[0]?.uri.fsPath;
    if (wsFolder) {
      return path.join(wsFolder, '.droidbridge', 'captures');
    }
    return path.join(os.tmpdir(), 'droidbridge-captures');
  }

  private recordActivity(
    toolName: string,
    summary: string,
    status: AgentActivityItem['status'],
    artifactPath?: string
  ): string {
    const id = `${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
    const existingIdx = this.activityFeed.findIndex((a) => a.toolName === toolName && a.status === 'running');
    const item: AgentActivityItem = {
      id,
      toolName,
      summary,
      status,
      timestamp: Date.now(),
      artifactPath
    };
    if (status !== 'running' && existingIdx >= 0) {
      this.activityFeed[existingIdx] = item;
    } else {
      this.activityFeed.unshift(item);
      if (this.activityFeed.length > 60) {
        this.activityFeed = this.activityFeed.slice(0, 60);
      }
    }
    this._onActivityChanged.fire([...this.activityFeed]);
    return id;
  }

  private async runTracked<T>(
    toolName: string,
    summary: string,
    fn: () => Promise<{ result: T; doneSummary?: string; artifactPath?: string }>
  ): Promise<T> {
    this.recordActivity(toolName, summary, 'running');
    try {
      const { result, doneSummary, artifactPath } = await fn();
      this.recordActivity(toolName, doneSummary ?? summary, 'ok', artifactPath);
      return result;
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      this.recordActivity(toolName, `${summary} — ${msg}`, 'error');
      throw err;
    }
  }

  async getDeviceStatus(): Promise<Record<string, unknown>> {
    return this.runTracked('device_status', 'Checked device & readiness', async () => {
      const status = await this.bridge.fetchStatus();
      return {
        result: { ...status },
        doneSummary: `${status.model} (Android ${status.androidVersion}) • Acc:${status.accessibilityEnabled} Cap:${status.screenCaptureGranted}`
      };
    });
  }

  async inspectUiTree(maxNodes = 140): Promise<Record<string, unknown>> {
    return this.runTracked('inspect_ui', 'Inspected active Accessibility UI tree', async () => {
      const res = await this.bridge.sendCommand('inspect_ui_tree', { max_nodes: maxNodes });
      return {
        result: res,
        doneSummary: `Captured ${res.node_count ?? 0} UI nodes (${res.package_name ?? 'unknown'})`
      };
    });
  }

  async tap(x: number, y: number, normalized = true, fromAgent = true): Promise<Record<string, unknown>> {
    if (fromAgent) {
      this._onReticle.fire({ kind: 'tap', x, y, label: `Tap (${x.toFixed(2)}, ${y.toFixed(2)})`, timestamp: Date.now() });
    }
    return this.runTracked('tap', `Tap (${x.toFixed(3)}, ${y.toFixed(3)})`, async () => {
      const res = await this.bridge.sendCommand('inject_tap', { x, y, normalized });
      return { result: res };
    });
  }

  async swipe(
    x1: number,
    y1: number,
    x2: number,
    y2: number,
    durationMs = 280,
    normalized = true,
    fromAgent = true
  ): Promise<Record<string, unknown>> {
    if (fromAgent) {
      this._onReticle.fire({
        kind: 'swipe',
        x: x1,
        y: y1,
        x2,
        y2,
        label: `Swipe (${x1.toFixed(2)},${y1.toFixed(2)})→(${x2.toFixed(2)},${y2.toFixed(2)})`,
        timestamp: Date.now()
      });
    }
    return this.runTracked('swipe', `Swipe (${x1.toFixed(2)},${y1.toFixed(2)}) → (${x2.toFixed(2)},${y2.toFixed(2)})`, async () => {
      const res = await this.bridge.sendCommand('inject_swipe', {
        x1,
        y1,
        x2,
        y2,
        duration_ms: durationMs,
        normalized
      });
      return { result: res };
    });
  }

  async longPress(
    x: number,
    y: number,
    durationMs = 600,
    normalized = true,
    fromAgent = true
  ): Promise<Record<string, unknown>> {
    if (fromAgent) {
      this._onReticle.fire({ kind: 'long_press', x, y, label: `Long Press (${x.toFixed(2)}, ${y.toFixed(2)})`, timestamp: Date.now() });
    }
    return this.runTracked('long_press', `Long press (${x.toFixed(3)}, ${y.toFixed(3)})`, async () => {
      const res = await this.bridge.sendCommand('inject_long_press', {
        x,
        y,
        duration_ms: durationMs,
        normalized
      });
      return { result: res };
    });
  }

  async typeText(text: string, fromAgent = true): Promise<Record<string, unknown>> {
    if (fromAgent) {
      this._onReticle.fire({ kind: 'text', label: `Type "${text.slice(0, 24)}"`, timestamp: Date.now() });
    }
    return this.runTracked('type_text', `Injected text (${text.length} chars)`, async () => {
      const res = await this.bridge.sendCommand('inject_text', { text });
      return { result: res };
    });
  }

  async pressKey(key: string, fromAgent = true): Promise<Record<string, unknown>> {
    if (fromAgent) {
      this._onReticle.fire({ kind: 'key', label: `Key ${key.toUpperCase()}`, timestamp: Date.now() });
    }
    return this.runTracked('press_key', `Pressed ${key.toUpperCase()}`, async () => {
      const res = await this.bridge.sendCommand('press_key', { key: key.toUpperCase() });
      return { result: res };
    });
  }

  async captureScreenshot(label?: string): Promise<{
    ok: boolean;
    filePath?: string;
    base64?: string;
    error?: string;
  }> {
    return this.runTracked<{ ok: boolean; filePath?: string; base64?: string; error?: string }>(
      'screenshot',
      'Capturing device screenshot',
      async () => {
      const res = await this.bridge.sendCommand('screenshot', { format: 'jpeg' });
      const base64 = typeof res.image_base64 === 'string' ? res.image_base64 : undefined;
      if (!res.ok || !base64) {
        return {
          result: { ok: false, error: String(res.error ?? 'Screenshot failed') },
          doneSummary: String(res.error ?? 'Screenshot failed')
        };
      }
      const safeLabel = (label ?? 'shot').replace(/[^a-zA-Z0-9_-]/g, '_');
      const fileName = `${safeLabel}_${Date.now()}.jpg`;
      const destPath = path.join(this.getCapturesDir(), fileName);
      await fs.mkdir(path.dirname(destPath), { recursive: true });
      await fs.writeFile(destPath, Buffer.from(base64, 'base64'));
      return {
        result: { ok: true, filePath: destPath, base64 },
        doneSummary: `Saved screenshot ${fileName}`,
        artifactPath: destPath
      };
    });
  }

  async recordScreen(action: 'start' | 'stop', durationSec = 20): Promise<Record<string, unknown>> {
    return this.runTracked('record_screen', `Screen recording: ${action}`, async () => {
      const res = await this.bridge.sendCommand('record_screen', {
        action,
        duration_sec: durationSec
      });
      if (action === 'stop' && res.ok) {
        await new Promise((r) => setTimeout(r, 350));
        const destPath = path.join(this.getCapturesDir(), `recording_${Date.now()}.mp4`);
        try {
          const downloaded = await this.bridge.downloadLatestRecording(destPath);
          return {
            result: {
              ...res,
              local_file_path: downloaded.path,
              downloaded_bytes: downloaded.bytes
            },
            doneSummary: `Saved MP4 (${Math.round(downloaded.bytes / 1024)} KB)`,
            artifactPath: downloaded.path
          };
        } catch (err) {
          return {
            result: {
              ...res,
              download_warning: err instanceof Error ? err.message : String(err)
            },
            doneSummary: 'Stopped recording (device file only)'
          };
        }
      }
      return {
        result: res,
        doneSummary: action === 'start' ? `Recording started (max ${durationSec}s)` : 'Recording stopped'
      };
    });
  }

  async queryLogs(
    channel?: string,
    level?: string,
    tag?: string,
    limit = 100
  ): Promise<Record<string, unknown>> {
    return this.runTracked('query_logs', `Query logs (${channel ?? 'all'})`, async () => {
      const res = await this.bridge.sendCommand('request_logs', {
        channel: channel ?? '',
        level: level ?? '',
        tag: tag ?? '',
        limit
      });
      return {
        result: res,
        doneSummary: `Fetched ${res.count ?? 0} log entries`
      };
    });
  }

  async getRecentCrashes(): Promise<Record<string, unknown>> {
    return this.runTracked('get_crashes', 'Checked crash/ANR buffer', async () => {
      const res = await this.bridge.sendCommand('request_logs', {
        channel: 'crash',
        limit: 50
      });
      return {
        result: res,
        doneSummary: `Found ${res.count ?? 0} crash/ANR entries`
      };
    });
  }

  async getPerfMetrics(): Promise<Record<string, unknown>> {
    return this.runTracked('get_perf', 'Read performance metrics', async () => {
      const livePerf = this.bridge.perf;
      if (livePerf) {
        return {
          result: { ok: true, ...livePerf },
          doneSummary: `CPU ${livePerf.cpuLoadPercent.toFixed(1)}% • RAM ${livePerf.usedMemoryMb}MB`
        };
      }
      const res = await this.bridge.sendCommand('request_logs', { channel: 'perf', limit: 20 });
      return { result: res };
    });
  }

  async logAgentStep(message: string, level = 'I', tag = 'VSCodeAgent'): Promise<Record<string, unknown>> {
    return this.runTracked('agent_log', `${tag}: ${message}`, async () => {
      const res = await this.bridge.sendCommand('agent_log', { message, level, tag });
      return { result: res };
    });
  }

  async launchApp(packageName: string): Promise<Record<string, unknown>> {
    return this.runTracked('launch_app', `Launch ${packageName}`, async () => {
      const res = await this.bridge.sendCommand('launch_app', { package_name: packageName });
      return { result: res };
    });
  }

  async stopApp(packageName: string): Promise<Record<string, unknown>> {
    return this.runTracked('stop_app', `Stop ${packageName}`, async () => {
      const res = await this.bridge.sendCommand('stop_app', { package_name: packageName });
      return { result: res };
    });
  }

  async clearData(packageName: string): Promise<Record<string, unknown>> {
    return this.runTracked('clear_data', `Clear data ${packageName}`, async () => {
      const res = await this.bridge.sendCommand('clear_data', { package_name: packageName });
      return { result: res };
    });
  }

  async installApk(apkPath: string, packageName?: string, autoLaunch = true): Promise<Record<string, unknown>> {
    const resolved = path.isAbsolute(apkPath)
      ? apkPath
      : path.join(vscode.workspace.workspaceFolders?.[0]?.uri.fsPath ?? process.cwd(), apkPath);

    return this.runTracked('install_apk', `Deploy ${path.basename(resolved)}`, async () => {
      const upload = await this.bridge.uploadApkChunked(resolved, packageName, autoLaunch);
      return {
        result: {
          ok: true,
          transfer_id: upload.transferId,
          total_bytes: upload.totalBytes,
          file: resolved,
          note: 'APK streamed via DBPK; user confirmation or auto-install triggered on device.'
        },
        doneSummary: `Streamed ${path.basename(resolved)} (${Math.round(upload.totalBytes / 1024)} KB)`
      };
    });
  }

  async renderStageUi(payload: Record<string, unknown>): Promise<Record<string, unknown>> {
    return this.runTracked('render_stage_ui', `Push Live Stage UI`, async () => {
      const res = await this.bridge.postStageRender(payload);
      return {
        result: res,
        doneSummary: `Live Stage rev #${res.revision ?? '?'} rendered`
      };
    });
  }

  async hotReload(framework: string, devServerUrl?: string): Promise<Record<string, unknown>> {
    return this.runTracked('hot_reload', `Hot reload (${framework})`, async () => {
      const res = await this.bridge.sendCommand('hot_reload_trigger', {
        framework,
        dev_server_url: devServerUrl ?? ''
      });
      return { result: res };
    });
  }

  dispose(): void {
    this._onActivityChanged.dispose();
    this._onReticle.dispose();
  }
}
