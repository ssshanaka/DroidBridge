import { execFile } from 'node:child_process';
import { existsSync } from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { promisify } from 'node:util';
import * as vscode from 'vscode';
import {
  AdbDevice,
  DeviceOrientationMode,
  DROIDBRIDGE_ACCESSIBILITY_SERVICE,
  DROIDBRIDGE_ANDROID_PACKAGE,
  DROIDBRIDGE_MAIN_ACTIVITY
} from '../types';

const execFileAsync = promisify(execFile);

export interface UsbBridgeSetupResult {
  serial: string;
  adbAvailable: boolean;
  companionInstalled: boolean;
  forwardConfigured: boolean;
  reverseConfigured: boolean;
  localWsPort: number;
  localHttpPort: number;
  readLogsGranted: boolean;
  launchedApp: boolean;
  error?: string;
}

export interface AdbPermissionHelperResult {
  ok: boolean;
  accessibilityEnabled: boolean;
  readLogsGranted: boolean;
  screenWoken: boolean;
  notes: string[];
}

export class AdbManager implements vscode.Disposable {
  private pollTimer: NodeJS.Timeout | undefined;
  private isPolling = false;
  private lastDeviceKeys = '';
  private knownReadySerials = new Set<string>();
  private lastDevices: AdbDevice[] = [];
  private readonly serialPortSlots = new Map<string, number>();

  private readonly _onDevicesChanged = new vscode.EventEmitter<AdbDevice[]>();
  readonly onDevicesChanged = this._onDevicesChanged.event;

  private readonly _onDeviceReady = new vscode.EventEmitter<AdbDevice>();
  readonly onDeviceReady = this._onDeviceReady.event;

  private readonly _onDeviceDisconnected = new vscode.EventEmitter<string>();
  readonly onDeviceDisconnected = this._onDeviceDisconnected.event;

  get cachedDevices(): AdbDevice[] {
    return this.lastDevices;
  }

  allocateLocalPorts(serial: string, deviceWsPort: number, deviceHttpPort: number): { localWsPort: number; localHttpPort: number } {
    let slot = this.serialPortSlots.get(serial);
    if (slot === undefined) {
      const used = new Set(this.serialPortSlots.values());
      slot = 0;
      while (used.has(slot)) {
        slot += 1;
      }
      this.serialPortSlots.set(serial, slot);
    }
    // Slot 0 uses base ports (8765/8766); additional USB devices get offset by +20 each (8785/8786, 8805/8806...)
    const offset = slot * 20;
    return {
      localWsPort: deviceWsPort + offset,
      localHttpPort: deviceHttpPort + offset
    };
  }

  resolveAdbBinary(): string {
    const config = vscode.workspace.getConfiguration('droidbridge');
    const custom = config.get<string>('adbPath', '').trim();
    if (custom && existsSync(custom)) {
      return custom;
    }

    const exe = process.platform === 'win32' ? 'adb.exe' : 'adb';
    const candidates = [
      process.env.ANDROID_HOME ? path.join(process.env.ANDROID_HOME, 'platform-tools', exe) : '',
      process.env.ANDROID_SDK_ROOT ? path.join(process.env.ANDROID_SDK_ROOT, 'platform-tools', exe) : '',
      path.join(os.homedir(), 'Android', 'Sdk', 'platform-tools', exe),
      path.join(os.homedir(), 'Library', 'Android', 'sdk', 'platform-tools', exe),
      process.platform === 'win32'
        ? path.join(os.homedir(), 'AppData', 'Local', 'Android', 'Sdk', 'platform-tools', exe)
        : ''
    ].filter(Boolean);

    for (const candidate of candidates) {
      if (existsSync(candidate)) {
        return candidate;
      }
    }
    return exe;
  }

  async runAdb(args: string[], serial?: string, timeoutMs = 12000): Promise<string> {
    const bin = this.resolveAdbBinary();
    const fullArgs = serial ? ['-s', serial, ...args] : args;
    const { stdout } = await execFileAsync(bin, fullArgs, { timeout: timeoutMs });
    return stdout.trim();
  }

  async isAdbAvailable(): Promise<boolean> {
    try {
      await this.runAdb(['version'], undefined, 4000);
      return true;
    } catch {
      return false;
    }
  }

  async listDevices(): Promise<AdbDevice[]> {
    try {
      const out = await this.runAdb(['devices', '-l'], undefined, 5000);
      const lines = out.split(/\r?\n/).slice(1);
      const devices: AdbDevice[] = [];
      for (const rawLine of lines) {
        const line = rawLine.trim();
        if (!line) continue;
        const parts = line.split(/\s+/);
        if (parts.length < 2) continue;
        const serial = parts[0];
        const state = parts[1];
        let model = serial;
        let product = '';
        let transportId: string | undefined;
        for (const token of parts.slice(2)) {
          if (token.startsWith('model:')) {
            model = token.slice(6).replace(/_/g, ' ');
          } else if (token.startsWith('product:')) {
            product = token.slice(8);
          } else if (token.startsWith('transport_id:')) {
            transportId = token.slice(13);
          }
        }
        devices.push({ serial, state, model, product, transportId });
      }
      this.lastDevices = devices;
      return devices;
    } catch {
      return [];
    }
  }

  async setupUsbPlugAndPlay(
    serial: string,
    deviceWsPort: number,
    deviceHttpPort: number,
    autoLaunch: boolean
  ): Promise<UsbBridgeSetupResult> {
    const { localWsPort, localHttpPort } = this.allocateLocalPorts(serial, deviceWsPort, deviceHttpPort);
    const result: UsbBridgeSetupResult = {
      serial,
      adbAvailable: true,
      companionInstalled: false,
      forwardConfigured: false,
      reverseConfigured: false,
      localWsPort,
      localHttpPort,
      readLogsGranted: false,
      launchedApp: false
    };

    try {
      // Host -> Device tunnel (allows connecting to multiple USB phones concurrently on distinct host ports)
      await this.runAdb(['forward', `tcp:${localWsPort}`, `tcp:${deviceWsPort}`], serial);
      await this.runAdb(['forward', `tcp:${localHttpPort}`, `tcp:${deviceHttpPort}`], serial);
      result.forwardConfigured = true;
    } catch (err) {
      result.error = err instanceof Error ? err.message : String(err);
      return result;
    }

    // Best-effort reverse tunnel for outbound Phone -> IDE mode
    try {
      await this.runAdb(['reverse', `tcp:${deviceWsPort}`, `tcp:${localWsPort}`], serial);
      await this.runAdb(['reverse', `tcp:${deviceHttpPort}`, `tcp:${localHttpPort}`], serial);
      result.reverseConfigured = true;
    } catch {
      result.reverseConfigured = false;
    }

    try {
      const pkgOut = await this.runAdb(['shell', 'pm', 'path', DROIDBRIDGE_ANDROID_PACKAGE], serial);
      result.companionInstalled = pkgOut.includes('package:');
    } catch {
      result.companionInstalled = false;
    }

    if (result.companionInstalled) {
      try {
        await this.runAdb(
          ['shell', 'pm', 'grant', DROIDBRIDGE_ANDROID_PACKAGE, 'android.permission.READ_LOGS'],
          serial
        );
        result.readLogsGranted = true;
      } catch {
        result.readLogsGranted = false;
      }

      if (autoLaunch) {
        try {
          await this.runAdb(['shell', 'am', 'start', '-n', DROIDBRIDGE_MAIN_ACTIVITY], serial);
          result.launchedApp = true;
        } catch {
          try {
            await this.runAdb(
              ['shell', 'monkey', '-p', DROIDBRIDGE_ANDROID_PACKAGE, '-c', 'android.intent.category.LAUNCHER', '1'],
              serial
            );
            result.launchedApp = true;
          } catch {
            result.launchedApp = false;
          }
        }
      }
    }

    return result;
  }

  async grantAllDebugPermissions(serial: string): Promise<AdbPermissionHelperResult> {
    const notes: string[] = [];
    let accessibilityEnabled = false;
    let readLogsGranted = false;
    let screenWoken = false;

    try {
      await this.runAdb(
        ['shell', 'pm', 'grant', DROIDBRIDGE_ANDROID_PACKAGE, 'android.permission.READ_LOGS'],
        serial
      );
      readLogsGranted = true;
      notes.push('Granted READ_LOGS for full system Logcat');
    } catch (err) {
      notes.push(`READ_LOGS skipped: ${err instanceof Error ? err.message : String(err)}`);
    }

    try {
      const existingRaw = await this.runAdb(
        ['shell', 'settings', 'get', 'secure', 'enabled_accessibility_services'],
        serial
      );
      const existing = existingRaw === 'null' ? '' : existingRaw.trim();
      const parts = existing
        .split(':')
        .map((s) => s.trim())
        .filter((s) => s.length > 0);
      if (!parts.includes(DROIDBRIDGE_ACCESSIBILITY_SERVICE)) {
        parts.push(DROIDBRIDGE_ACCESSIBILITY_SERVICE);
      }
      await this.runAdb(
        ['shell', 'settings', 'put', 'secure', 'enabled_accessibility_services', parts.join(':')],
        serial
      );
      await this.runAdb(['shell', 'settings', 'put', 'secure', 'accessibility_enabled', '1'], serial);
      accessibilityEnabled = true;
      notes.push('Enabled DroidBridge AccessibilityService for touch & UI tree');
    } catch (err) {
      notes.push(`Accessibility helper failed: ${err instanceof Error ? err.message : String(err)}`);
    }

    try {
      await this.runAdb(['shell', 'input', 'keyevent', 'KEYCODE_WAKEUP'], serial);
      await this.runAdb(['shell', 'wm', 'dismiss-keyguard'], serial);
      screenWoken = true;
      notes.push('Woke device screen');
    } catch {
      screenWoken = false;
    }

    return {
      ok: accessibilityEnabled || readLogsGranted || screenWoken,
      accessibilityEnabled,
      readLogsGranted,
      screenWoken,
      notes
    };
  }

  async setDeviceOrientation(serial: string, mode: DeviceOrientationMode): Promise<{ ok: boolean; mode: DeviceOrientationMode; error?: string }> {
    try {
      if (mode === 'auto') {
        await this.runAdb(['shell', 'settings', 'put', 'system', 'accelerometer_rotation', '1'], serial);
      } else {
        await this.runAdb(['shell', 'settings', 'put', 'system', 'accelerometer_rotation', '0'], serial);
        const userRot = mode === 'landscape' ? '1' : '0';
        await this.runAdb(['shell', 'settings', 'put', 'system', 'user_rotation', userRot], serial);
      }
      return { ok: true, mode };
    } catch (err) {
      return { ok: false, mode, error: err instanceof Error ? err.message : String(err) };
    }
  }

  async installApkViaAdb(serial: string, apkPath: string): Promise<{ ok: boolean; output: string }> {
    try {
      const out = await this.runAdb(['install', '-r', '-g', apkPath], serial, 90000);
      return { ok: out.includes('Success'), output: out };
    } catch (err) {
      return { ok: false, output: err instanceof Error ? err.message : String(err) };
    }
  }

  async installCompanionApk(serial: string, apkPath: string): Promise<{ ok: boolean; output: string }> {
    return this.installApkViaAdb(serial, apkPath);
  }

  startWatching(intervalMs = 2500): void {
    this.stopWatching();
    const tick = async () => {
      if (this.isPolling) return;
      this.isPolling = true;
      try {
        const devices = await this.listDevices();
        const key = devices.map((d) => `${d.serial}:${d.state}`).join('|');
        if (key !== this.lastDeviceKeys) {
          this.lastDeviceKeys = key;
          this._onDevicesChanged.fire(devices);
        }

        const readySet = new Set(devices.filter((d) => d.state === 'device').map((d) => d.serial));
        for (const oldSerial of this.knownReadySerials) {
          if (!readySet.has(oldSerial)) {
            this._onDeviceDisconnected.fire(oldSerial);
          }
        }
        for (const dev of devices) {
          if (dev.state === 'device' && !this.knownReadySerials.has(dev.serial)) {
            this._onDeviceReady.fire(dev);
          }
        }
        this.knownReadySerials = readySet;
      } finally {
        this.isPolling = false;
      }
    };

    void tick();
    this.pollTimer = setInterval(() => void tick(), intervalMs);
  }

  stopWatching(): void {
    if (this.pollTimer) {
      clearInterval(this.pollTimer);
      this.pollTimer = undefined;
    }
  }

  dispose(): void {
    this.stopWatching();
    this._onDevicesChanged.dispose();
    this._onDeviceReady.dispose();
    this._onDeviceDisconnected.dispose();
  }
}
