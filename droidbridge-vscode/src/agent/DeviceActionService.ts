import { exec } from 'node:child_process';
import * as fs from 'node:fs/promises';
import * as os from 'node:os';
import * as path from 'node:path';
import { promisify } from 'node:util';
import * as vscode from 'vscode';
import { AdbManager } from '../adb/AdbManager';
import { BridgeClient } from '../bridge/BridgeClient';
import { AgentActivityItem, AgentReticleEvent, DeviceOrientationMode } from '../types';

const execAsync = promisify(exec);

export interface DeviceDirectoryHooks {
  listAvailableDevices: () => Promise<Array<Record<string, unknown>>>;
  switchToDevice: (target: string) => Promise<Record<string, unknown>>;
}

export class DeviceActionService implements vscode.Disposable {
  private activityFeed: AgentActivityItem[] = [];
  private deviceHooks: DeviceDirectoryHooks | undefined;

  private readonly _onActivityChanged = new vscode.EventEmitter<AgentActivityItem[]>();
  readonly onActivityChanged = this._onActivityChanged.event;

  private readonly _onReticle = new vscode.EventEmitter<AgentReticleEvent>();
  readonly onReticle = this._onReticle.event;

  constructor(
    private readonly bridge: BridgeClient,
    private readonly adb: AdbManager
  ) {}

  setDeviceHooks(hooks: DeviceDirectoryHooks): void {
    this.deviceHooks = hooks;
  }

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

  async listDevices(): Promise<Record<string, unknown>> {
    if (!this.deviceHooks) {
      return { ok: true, active: this.bridge.connection ?? null, devices: [] };
    }
    const devices = await this.deviceHooks.listAvailableDevices();
    return {
      ok: true,
      active_device: this.bridge.connection ?? null,
      count: devices.length,
      devices
    };
  }

  async switchDevice(target: string): Promise<Record<string, unknown>> {
    if (!this.deviceHooks) {
      return { ok: false, error: 'Multi-device switcher not initialized' };
    }
    return this.runTracked('switch_device', `Switching active phone to ${target}`, async () => {
      const res = await this.deviceHooks!.switchToDevice(target);
      return {
        result: res,
        doneSummary: res.ok ? `Active device -> ${String(res.name ?? target)}` : String(res.error ?? 'Switch failed')
      };
    });
  }

  async getDeviceStatus(): Promise<Record<string, unknown>> {
    return this.runTracked('device_status', 'Checked device & readiness', async () => {
      const status = await this.bridge.fetchStatus();
      return {
        result: { ...status },
        doneSummary: `${status.model} (${status.orientation}) • Acc:${status.accessibilityEnabled} Cap:${status.screenCaptureGranted}`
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

  async tapByText(
    query?: string,
    viewId?: string,
    exact = false,
    timeoutMs = 3500
  ): Promise<Record<string, unknown>> {
    const label = query || viewId || 'element';
    return this.runTracked('tap_text', `Tap "${label}"`, async () => {
      const res = await this.bridge.sendCommand(
        'tap_text',
        { query: query ?? '', view_id: viewId ?? '', exact, timeout_ms: timeoutMs },
        timeoutMs + 5000
      );
      if (res.ok && typeof res.x === 'number' && typeof res.y === 'number') {
        this._onReticle.fire({
          kind: 'tap',
          x: res.x,
          y: res.y,
          label: `Tap "${label}"`,
          timestamp: Date.now()
        });
      }
      return {
        result: res,
        doneSummary: res.ok ? `Tapped "${label}"` : String(res.error ?? `Failed to tap "${label}"`)
      };
    });
  }

  async waitForElement(
    query?: string,
    viewId?: string,
    exact = false,
    timeoutMs = 5000
  ): Promise<Record<string, unknown>> {
    const label = query || viewId || 'element';
    return this.runTracked('wait_for_element', `Wait for "${label}"`, async () => {
      const res = await this.bridge.sendCommand(
        'wait_for_element',
        { query: query ?? '', view_id: viewId ?? '', exact, timeout_ms: timeoutMs },
        timeoutMs + 5000
      );
      return {
        result: res,
        doneSummary: res.found
          ? `Found "${label}" in ${res.elapsed_ms ?? 0}ms`
          : `Timed out waiting for "${label}"`
      };
    });
  }

  async assertVisible(
    query?: string,
    viewId?: string,
    exact = false,
    timeoutMs = 3000
  ): Promise<Record<string, unknown>> {
    const label = query || viewId || 'element';
    return this.runTracked('assert_visible', `Assert visible "${label}"`, async () => {
      const res = await this.bridge.sendCommand(
        'wait_for_element',
        { query: query ?? '', view_id: viewId ?? '', exact, timeout_ms: timeoutMs },
        timeoutMs + 5000
      );
      const passed = Boolean(res.found);
      return {
        result: {
          ok: passed,
          passed,
          assertion: `visible(${label})`,
          elapsed_ms: res.elapsed_ms ?? 0,
          matched_node: res.node ?? null,
          error: passed ? undefined : res.error
        },
        doneSummary: passed ? `PASS: "${label}" visible` : `FAIL: "${label}" not visible`
      };
    });
  }

  async scrollToText(
    query: string,
    direction: 'down' | 'up' | 'left' | 'right' = 'down',
    maxSwipes = 6
  ): Promise<Record<string, unknown>> {
    return this.runTracked('scroll_to_text', `Scroll ${direction} to "${query}"`, async () => {
      const res = await this.bridge.sendCommand(
        'scroll_to_text',
        { query, direction, max_swipes: maxSwipes },
        Math.max(15000, maxSwipes * 2000)
      );
      return {
        result: res,
        doneSummary: res.found
          ? `Found "${query}" after ${res.swipes_performed ?? 0} swipes`
          : `Not found: "${query}"`
      };
    });
  }

  async clipboard(action: 'get' | 'set', text?: string): Promise<Record<string, unknown>> {
    return this.runTracked('clipboard', `Clipboard ${action}`, async () => {
      if (action === 'set') {
        const res = await this.bridge.sendCommand('set_clipboard', { text: text ?? '' });
        return { result: res, doneSummary: `Wrote ${(text ?? '').length} chars to phone clipboard` };
      }
      const res = await this.bridge.sendCommand('get_clipboard', {});
      return { result: res, doneSummary: `Read ${res.length ?? 0} chars from phone clipboard` };
    });
  }

  async pushHostClipboardToDevice(): Promise<Record<string, unknown>> {
    const hostText = await vscode.env.clipboard.readText();
    return this.clipboard('set', hostText);
  }

  async pullDeviceClipboardToHost(): Promise<{ ok: boolean; text: string }> {
    const res = await this.clipboard('get');
    const text = String(res.text ?? '');
    if (res.ok) {
      await vscode.env.clipboard.writeText(text);
    }
    return { ok: Boolean(res.ok), text };
  }

  async setOrientation(mode: DeviceOrientationMode): Promise<Record<string, unknown>> {
    const serial = this.bridge.connection?.serial;
    if (!serial) {
      return { ok: false, error: 'Orientation lock requires a USB ADB device connection.' };
    }
    return this.runTracked('rotate_device', `Rotate device (${mode})`, async () => {
      const res = await this.adb.setDeviceOrientation(serial, mode);
      return { result: { ...res }, doneSummary: res.ok ? `Orientation set to ${mode}` : String(res.error ?? 'Failed') };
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
    return this.runTracked(
      'swipe',
      `Swipe (${x1.toFixed(2)},${y1.toFixed(2)}) → (${x2.toFixed(2)},${y2.toFixed(2)})`,
      async () => {
        const res = await this.bridge.sendCommand('inject_swipe', {
          x1,
          y1,
          x2,
          y2,
          duration_ms: durationMs,
          normalized
        });
        return { result: res };
      }
    );
  }

  async longPress(
    x: number,
    y: number,
    durationMs = 600,
    normalized = true,
    fromAgent = true
  ): Promise<Record<string, unknown>> {
    if (fromAgent) {
      this._onReticle.fire({
        kind: 'long_press',
        x,
        y,
        label: `Long Press (${x.toFixed(2)}, ${y.toFixed(2)})`,
        timestamp: Date.now()
      });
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
      }
    );
  }

  async captureDebugBundle(
    label = 'debug',
    logLimit = 80
  ): Promise<{
    ok: boolean;
    bundlePath: string;
    screenshotPath?: string;
    screenshotBase64?: string;
    summary: Record<string, unknown>;
  }> {
    return this.runTracked('debug_bundle', `Capturing one-call debug bundle (${label})`, async () => {
      const [status, uiTree, logs, crashes, shot] = await Promise.all([
        this.bridge.fetchStatus().catch(() => undefined),
        this.bridge.sendCommand('inspect_ui_tree', { max_nodes: 120 }).catch((e) => ({ ok: false, error: String(e) })),
        this.bridge.sendCommand('request_logs', { level: 'W', limit: logLimit }).catch((e) => ({ ok: false, error: String(e) })),
        this.bridge.sendCommand('request_logs', { channel: 'crash', limit: 25 }).catch((e) => ({ ok: false, error: String(e) })),
        this.captureScreenshot(`bundle_${label}`).catch(() => ({ ok: false, filePath: undefined, base64: undefined }))
      ]);

      const safeLabel = label.replace(/[^a-zA-Z0-9_-]/g, '_');
      const bundlePath = path.join(this.getCapturesDir(), `bundle_${safeLabel}_${Date.now()}.json`);
      const perf = this.bridge.perf ?? null;

      const fullBundle = {
        captured_at: new Date().toISOString(),
        label,
        connection: this.bridge.connection ?? null,
        device_status: status ?? null,
        screenshot_path: shot.filePath ?? null,
        perf,
        ui_tree: uiTree,
        crashes,
        recent_warn_error_logs: logs
      };

      await fs.mkdir(path.dirname(bundlePath), { recursive: true });
      await fs.writeFile(bundlePath, JSON.stringify(fullBundle, null, 2), 'utf8');

      const crashCount = Number((crashes as Record<string, unknown>).count ?? 0);
      const logCount = Number((logs as Record<string, unknown>).count ?? 0);
      const nodeCount = Number((uiTree as Record<string, unknown>).node_count ?? 0);

      const summary = {
        ok: true,
        bundle_path: bundlePath,
        screenshot_path: shot.filePath ?? null,
        device_model: status?.model ?? this.bridge.connection?.name ?? 'Unknown',
        orientation: status?.orientation ?? 'portrait',
        foreground_package: (uiTree as Record<string, unknown>).package_name ?? '',
        ui_node_count: nodeCount,
        crash_count: crashCount,
        warn_error_log_count: logCount,
        perf,
        crashes,
        recent_warn_error_logs: logs,
        ui_tree: uiTree
      };

      return {
        result: {
          ok: true,
          bundlePath,
          screenshotPath: shot.filePath,
          screenshotBase64: shot.base64,
          summary
        },
        doneSummary: `Bundle saved (${nodeCount} nodes, ${crashCount} crashes, ${logCount} W/E logs)`,
        artifactPath: bundlePath
      };
    });
  }

  async buildAndSmokeTest(options: {
    gradleTask?: string;
    apkPath?: string;
    packageName?: string;
    expectText?: string;
    waitSec?: number;
  }): Promise<{
    ok: boolean;
    passed: boolean;
    screenshotBase64?: string;
    report: Record<string, unknown>;
  }> {
    return this.runTracked<{
      ok: boolean;
      passed: boolean;
      screenshotBase64?: string;
      report: Record<string, unknown>;
    }>('build_smoke_test', 'Running automated build, deploy & smoke test', async () => {
      const wsRoot = vscode.workspace.workspaceFolders?.[0]?.uri.fsPath ?? process.cwd();
      const steps: Array<{ step: string; ok: boolean; detail: string }> = [];
      let resolvedApk = options.apkPath
        ? path.isAbsolute(options.apkPath)
          ? options.apkPath
          : path.join(wsRoot, options.apkPath)
        : undefined;

      // Step 1: Gradle build (if gradleTask specified or no apkPath provided)
      if (!resolvedApk || options.gradleTask) {
        const task = options.gradleTask || 'assembleDebug';
        const gradlew = process.platform === 'win32' ? 'gradlew.bat' : './gradlew';
        try {
          const { stdout, stderr } = await execAsync(`${gradlew} ${task}`, {
            cwd: wsRoot,
            timeout: 240_000,
            maxBuffer: 8 * 1024 * 1024
          });
          steps.push({
            step: `gradle:${task}`,
            ok: true,
            detail: (stdout || stderr).split(/\r?\n/).slice(-6).join('\n')
          });
        } catch (err) {
          const msg = err instanceof Error ? err.message : String(err);
          steps.push({ step: `gradle:${task}`, ok: false, detail: msg });
          return {
            result: { ok: false, passed: false, report: { ok: false, passed: false, steps } },
            doneSummary: `Gradle build failed (${task})`
          };
        }

        if (!resolvedApk) {
          const apks = await vscode.workspace.findFiles('**/build/outputs/apk/**/*.apk', '**/node_modules/**', 8);
          resolvedApk = apks.find((u) => u.fsPath.includes('debug'))?.fsPath ?? apks[0]?.fsPath;
        }
      }

      if (!resolvedApk) {
        steps.push({ step: 'locate_apk', ok: false, detail: 'No .apk artifact found in build/outputs/apk' });
        return {
          result: { ok: false, passed: false, report: { ok: false, passed: false, steps } },
          doneSummary: 'No APK found after build'
        };
      }
      steps.push({ step: 'locate_apk', ok: true, detail: resolvedApk });

      // Step 2: Install (fast zero-prompt ADB install if USB, otherwise DBPK WebSocket deploy)
      const conn = this.bridge.connection;
      if (!conn) {
        throw new Error('No connected DroidBridge device for smoke test');
      }

      if (conn.transport === 'usb' && conn.serial) {
        const adbRes = await this.adb.installApkViaAdb(conn.serial, resolvedApk);
        steps.push({ step: 'install_usb_adb', ok: adbRes.ok, detail: adbRes.output });
        if (!adbRes.ok) {
          return {
            result: { ok: false, passed: false, report: { ok: false, passed: false, steps } },
            doneSummary: 'ADB APK install failed'
          };
        }
      } else {
        const upload = await this.bridge.uploadApkChunked(resolvedApk, options.packageName, true);
        steps.push({
          step: 'install_wifi_dbpk',
          ok: true,
          detail: `Streamed ${Math.round(upload.totalBytes / 1024)} KB (transfer ${upload.transferId})`
        });
      }

      // Step 3: Launch package (if provided)
      if (options.packageName) {
        const launchRes = await this.bridge.sendCommand('launch_app', { package_name: options.packageName });
        steps.push({ step: 'launch_app', ok: Boolean(launchRes.ok), detail: JSON.stringify(launchRes) });
      }

      // Step 4: Wait for app to settle
      const waitMs = Math.min(15, Math.max(1, options.waitSec ?? 3)) * 1000;
      await new Promise((r) => setTimeout(r, waitMs));

      // Step 5: Check expected UI text (optional)
      let uiAssertionPassed = true;
      if (options.expectText) {
        const assertRes = await this.assertVisible(options.expectText, undefined, false, 5000);
        uiAssertionPassed = Boolean(assertRes.passed);
        steps.push({
          step: `assert_visible:${options.expectText}`,
          ok: uiAssertionPassed,
          detail: uiAssertionPassed ? 'Matched on screen' : String(assertRes.error ?? 'Not found')
        });
      }

      // Step 6: Check crashes + capture post-launch screenshot
      const crashes = await this.bridge
        .sendCommand('request_logs', { channel: 'crash', limit: 20 })
        .catch(() => ({ count: 0, logs: [] }));
      const crashCount = Number((crashes as Record<string, unknown>).count ?? 0);
      const shot = await this.captureScreenshot('smoke_test').catch(() => ({
        ok: false,
        filePath: undefined,
        base64: undefined
      }));

      const passed = steps.every((s) => s.ok) && uiAssertionPassed && crashCount === 0;
      const report = {
        ok: true,
        passed,
        device: conn.name,
        apk: resolvedApk,
        package_name: options.packageName ?? '',
        crash_count: crashCount,
        crashes,
        screenshot_path: shot.filePath ?? null,
        steps
      };

      return {
        result: { ok: true, passed, screenshotBase64: shot.base64, report },
        doneSummary: passed ? 'Smoke test PASSED (0 crashes)' : `Smoke test FAILED (${crashCount} crashes)`,
        artifactPath: shot.filePath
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
