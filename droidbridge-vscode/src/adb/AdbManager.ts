import { execFile } from 'node:child_process';
import { existsSync } from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { promisify } from 'node:util';
import * as vscode from 'vscode';
import { AdbDevice, DROIDBRIDGE_ANDROID_PACKAGE, DROIDBRIDGE_MAIN_ACTIVITY } from '../types';

const execFileAsync = promisify(execFile);

export interface UsbBridgeSetupResult {
  serial: string;
  adbAvailable: boolean;
  companionInstalled: boolean;
  reverseConfigured: boolean;
  readLogsGranted: boolean;
  launchedApp: boolean;
  error?: string;
}

export class AdbManager implements vscode.Disposable {
  private pollTimer: NodeJS.Timeout | undefined;
  private isPolling = false;
  private lastDeviceKeys = '';
  private knownReadySerials = new Set<string>();

  private readonly _onDevicesChanged = new vscode.EventEmitter<AdbDevice[]>();
  readonly onDevicesChanged = this._onDevicesChanged.event;

  private readonly _onDeviceReady = new vscode.EventEmitter<AdbDevice>();
  readonly onDeviceReady = this._onDeviceReady.event;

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
      return devices;
    } catch {
      return [];
    }
  }

  async setupUsbPlugAndPlay(
    serial: string,
    wsPort: number,
    httpPort: number,
    autoLaunch: boolean
  ): Promise<UsbBridgeSetupResult> {
    const result: UsbBridgeSetupResult = {
      serial,
      adbAvailable: true,
      companionInstalled: false,
      reverseConfigured: false,
      readLogsGranted: false,
      launchedApp: false
    };

    try {
      await this.runAdb(['reverse', `tcp:${wsPort}`, `tcp:${wsPort}`], serial);
      await this.runAdb(['reverse', `tcp:${httpPort}`, `tcp:${httpPort}`], serial);
      result.reverseConfigured = true;
    } catch (err) {
      result.error = err instanceof Error ? err.message : String(err);
      return result;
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
          await this.runAdb(
            ['shell', 'am', 'start', '-n', DROIDBRIDGE_MAIN_ACTIVITY],
            serial
          );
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

  async installCompanionApk(serial: string, apkPath: string): Promise<{ ok: boolean; output: string }> {
    try {
      const out = await this.runAdb(['install', '-r', '-g', apkPath], serial, 60000);
      return { ok: out.includes('Success'), output: out };
    } catch (err) {
      return { ok: false, output: err instanceof Error ? err.message : String(err) };
    }
  }

  startWatching(intervalMs = 3000): void {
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
  }
}
