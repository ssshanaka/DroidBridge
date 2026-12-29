import * as path from 'node:path';
import * as vscode from 'vscode';
import { AdbManager } from './adb/AdbManager';
import { AgentToolManager } from './agent/AgentToolManager';
import { DeviceActionService } from './agent/DeviceActionService';
import { LocalMcpProxy } from './agent/LocalMcpProxy';
import { BridgeClient } from './bridge/BridgeClient';
import { MdnsDiscovery } from './discovery/MdnsDiscovery';
import { DeviceOrientationMode, DiscoveredWifiDevice } from './types';
import { MirrorPanel } from './webview/MirrorPanel';
import { SidebarProvider } from './webview/SidebarProvider';
import { TelemetryPanelProvider } from './webview/TelemetryPanelProvider';

export async function activate(context: vscode.ExtensionContext): Promise<void> {
  const adb = new AdbManager();
  const mdns = new MdnsDiscovery(context.secrets);
  const bridge = new BridgeClient();
  const actions = new DeviceActionService(bridge, adb);
  const agentTools = new AgentToolManager(actions);
  const mcpProxy = new LocalMcpProxy(actions, bridge);

  let knownWifiDevices: DiscoveredWifiDevice[] = [];
  const cfg = vscode.workspace.getConfiguration('droidbridge');
  await mcpProxy.start(cfg.get<number>('mcpProxyPort', 8776));
  agentTools.registerAll();

  const statusBar = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left, 100);
  statusBar.command = 'droidbridge.openMirror';
  statusBar.show();

  const updateStatusBar = () => {
    const conn = bridge.connection;
    if (conn?.reconnecting) {
      statusBar.text = `$(sync~spin) DroidBridge: Reconnecting ${conn.name}…`;
      statusBar.tooltip = `Reconnecting to ${conn.name} • MCP Proxy: ${mcpProxy.endpointUrl}`;
    } else if (conn && conn.authenticated) {
      const lat = conn.latencyMs ? ` ${conn.latencyMs}ms` : '';
      statusBar.text = `$(device-mobile) DroidBridge: ${conn.name} (${conn.transport.toUpperCase()}${lat})`;
      statusBar.tooltip = `Connected to ${conn.name} (${conn.host}:${conn.wsPort}) • Click for Live Mirror • MCP: ${mcpProxy.endpointUrl}`;
    } else {
      statusBar.text = '$(plug) DroidBridge: Ready';
      statusBar.tooltip = `Click to open DroidBridge Live Mirror • MCP Proxy: ${mcpProxy.endpointUrl}`;
    }
  };
  updateStatusBar();

  const sidebarProvider = new SidebarProvider(
    context.extensionUri,
    adb,
    mdns,
    bridge,
    actions,
    mcpProxy
  );
  const telemetryProvider = new TelemetryPanelProvider(context.extensionUri, bridge);

  let activeRecording = false;
  let connectingUsb = false;

  const connectUsbDevice = async (explicitSerial?: string, silent = false): Promise<boolean> => {
    if (connectingUsb) return false;
    connectingUsb = true;
    try {
      const devices = await adb.listDevices();
      const ready = explicitSerial
        ? devices.find((d) => d.serial === explicitSerial && d.state === 'device')
        : devices.find((d) => d.state === 'device');

      if (!ready) {
        if (!silent && explicitSerial !== undefined) {
          void vscode.window.showWarningMessage(
            'No authorized USB debugging Android device found. Enable USB Debugging and accept the RSA prompt.'
          );
        }
        return false;
      }

      const conf = vscode.workspace.getConfiguration('droidbridge');
      const deviceWsPort = conf.get<number>('wsPort', 8765);
      const deviceHttpPort = conf.get<number>('httpPort', 8766);
      const autoLaunch = conf.get<boolean>('autoLaunchCompanion', true);

      const setup = await adb.setupUsbPlugAndPlay(ready.serial, deviceWsPort, deviceHttpPort, autoLaunch);
      if (!setup.companionInstalled) {
        if (!silent) {
          const pick = await vscode.window.showInformationMessage(
            `USB device "${ready.model}" detected, but DroidBridge companion APK is not installed.`,
            'Install Companion APK'
          );
          if (pick === 'Install Companion APK') {
            await vscode.commands.executeCommand('droidbridge.installCompanionApk', ready.serial);
          }
        }
        return false;
      }

      await new Promise((r) => setTimeout(r, setup.launchedApp ? 900 : 150));

      await bridge.connect({
        id: `usb:${ready.serial}`,
        name: ready.model,
        transport: 'usb',
        serial: ready.serial,
        host: '127.0.0.1',
        wsPort: setup.localWsPort,
        httpPort: setup.localHttpPort
      });

      if (!silent) {
        void vscode.window.showInformationMessage(
          `DroidBridge connected to ${bridge.connection?.name ?? ready.model} over USB (ports ${setup.localWsPort}/${setup.localHttpPort}).`
        );
      }
      return true;
    } catch (err) {
      if (!silent) {
        void vscode.window.showErrorMessage(
          `USB connection failed: ${err instanceof Error ? err.message : String(err)}`
        );
      }
      return false;
    } finally {
      connectingUsb = false;
    }
  };

  const connectWifiDevice = async (
    presetHost?: string,
    presetHttpPort?: number,
    presetWsPort?: number
  ): Promise<boolean> => {
    let host = presetHost;
    if (!host) {
      const peers = await mdns.scanOnce();
      knownWifiDevices = peers;
      if (peers.length > 0) {
        const picked = await vscode.window.showQuickPick(
          [
            ...peers.map((p) => ({
              label: p.serviceName,
              description: `${p.host}:${p.wsPort}`,
              peer: p
            })),
            { label: 'Enter IP Address Manually…', description: '', peer: undefined }
          ],
          { placeHolder: 'Select a DroidBridge device on Wi-Fi' }
        );
        if (!picked) return false;
        if (picked.peer) {
          host = picked.peer.host;
          presetHttpPort = picked.peer.httpPort;
          presetWsPort = picked.peer.wsPort;
        }
      }
    }

    if (!host) {
      host = await vscode.window.showInputBox({
        prompt: 'Enter your Android device Wi-Fi IP address shown in DroidBridge',
        placeHolder: '192.168.1.42'
      });
      if (!host) return false;
    }

    const conf = vscode.workspace.getConfiguration('droidbridge');
    const wsPort = presetWsPort ?? conf.get<number>('wsPort', 8765);
    const httpPort = presetHttpPort ?? conf.get<number>('httpPort', 8766);

    let token = await mdns.getSavedToken(host);
    if (!token) {
      const code = await vscode.window.showInputBox({
        prompt: `Enter the 6-digit pairing code shown in DroidBridge on ${host}`,
        placeHolder: '123456'
      });
      if (!code) return false;
      const pairRes = await mdns.pairWithCode(host, httpPort, code);
      if (!pairRes.ok || !pairRes.token) {
        void vscode.window.showErrorMessage(`Pairing failed: ${pairRes.error ?? 'Unknown error'}`);
        return false;
      }
      token = pairRes.token;
    }

    try {
      await bridge.connect({
        id: `wifi:${host}`,
        name: host,
        transport: 'wifi',
        host,
        wsPort,
        httpPort,
        token
      });
      void vscode.window.showInformationMessage(`DroidBridge connected to ${bridge.connection?.name ?? host} via Wi-Fi.`);
      return true;
    } catch (err) {
      await mdns.clearToken(host);
      void vscode.window.showErrorMessage(
        `Wi-Fi connection failed: ${err instanceof Error ? err.message : String(err)}`
      );
      return false;
    }
  };

  actions.setDeviceHooks({
    listAvailableDevices: async () => {
      const usbList = await adb.listDevices();
      const activeId = bridge.connection?.id;
      return [
        ...usbList.map((d) => ({
          id: `usb:${d.serial}`,
          target: d.serial,
          transport: 'usb',
          model: d.model,
          state: d.state,
          active: activeId === `usb:${d.serial}`
        })),
        ...knownWifiDevices.map((w) => ({
          id: w.id,
          target: w.host,
          transport: 'wifi',
          model: w.serviceName,
          state: 'lan',
          active: activeId === w.id
        }))
      ];
    },
    switchToDevice: async (target: string) => {
      const usbList = await adb.listDevices();
      const usbMatch = usbList.find(
        (d) => d.serial === target || `usb:${d.serial}` === target || d.model.toLowerCase() === target.toLowerCase()
      );
      if (usbMatch) {
        const ok = await connectUsbDevice(usbMatch.serial, true);
        return ok
          ? { ok: true, id: `usb:${usbMatch.serial}`, name: bridge.connection?.name ?? usbMatch.model }
          : { ok: false, error: `Failed to connect to USB device ${usbMatch.serial}` };
      }

      const wifiMatch = knownWifiDevices.find((w) => w.host === target || w.id === target);
      if (wifiMatch || /^\d+\.\d+\.\d+\.\d+$/.test(target)) {
        const host = wifiMatch?.host ?? target;
        const ok = await connectWifiDevice(host, wifiMatch?.httpPort, wifiMatch?.wsPort);
        return ok
          ? { ok: true, id: `wifi:${host}`, name: bridge.connection?.name ?? host }
          : { ok: false, error: `Failed to connect to Wi-Fi device ${host}` };
      }

      return { ok: false, error: `Unknown device target "${target}"` };
    }
  });

  context.subscriptions.push(
    adb,
    mdns,
    bridge,
    actions,
    agentTools,
    mcpProxy,
    statusBar,
    sidebarProvider,
    telemetryProvider,
    mdns.onDiscovered((devs) => {
      knownWifiDevices = devs;
    }),
    vscode.window.registerWebviewViewProvider(SidebarProvider.viewType, sidebarProvider, {
      webviewOptions: { retainContextWhenHidden: true }
    }),
    vscode.window.registerWebviewViewProvider(TelemetryPanelProvider.viewType, telemetryProvider, {
      webviewOptions: { retainContextWhenHidden: true }
    }),
    bridge.onConnectionChanged(() => updateStatusBar()),
    bridge.onNeedsUsbRefresh((serial) => {
      const conf = vscode.workspace.getConfiguration('droidbridge');
      void adb.setupUsbPlugAndPlay(
        serial,
        conf.get<number>('wsPort', 8765),
        conf.get<number>('httpPort', 8766),
        false
      );
    }),
    bridge.onInstallStatus((st) => {
      const status = String(st.status ?? '');
      if (status === 'installed') {
        void vscode.window.showInformationMessage(`APK installed on device (${st.package_name ?? 'app'}).`);
      } else if (status === 'failed' || status === 'rejected_by_user') {
        void vscode.window.showWarningMessage(`APK install ${status}: ${st.message ?? ''}`);
      }
    }),
    bridge.onScreenRecord((rec) => {
      activeRecording = rec.status === 'recording';
    }),
    adb.onDeviceReady((dev) => {
      const autoUsb = vscode.workspace.getConfiguration('droidbridge').get<boolean>('autoConnectUsb', true);
      if (autoUsb && !bridge.isConnected) {
        void connectUsbDevice(dev.serial);
      }
    }),
    vscode.workspace.onDidSaveTextDocument(async (doc) => {
      const autoStage = vscode.workspace.getConfiguration('droidbridge').get<boolean>('autoPushStageOnSave', true);
      if (autoStage && doc.fileName.endsWith('.stage.json') && bridge.isConnected) {
        try {
          const json = JSON.parse(doc.getText()) as Record<string, unknown>;
          await actions.renderStageUi({ ...json, focus_stage: true });
        } catch {
          // ignore invalid JSON during editing
        }
      }
    }),
    vscode.commands.registerCommand('droidbridge.connectUsb', async (serial?: string) => {
      await connectUsbDevice(serial);
    }),
    vscode.commands.registerCommand(
      'droidbridge.connectWifi',
      async (host?: string, httpPort?: number, wsPort?: number) => {
        await connectWifiDevice(host, httpPort, wsPort);
      }
    ),
    vscode.commands.registerCommand('droidbridge.switchDevice', async () => {
      const usbList = await adb.listDevices();
      const activeId = bridge.connection?.id;
      const items: Array<vscode.QuickPickItem & { kindType: 'usb' | 'wifi' | 'scan'; target?: string; httpPort?: number; wsPort?: number }> = [
        ...usbList
          .filter((d) => d.state === 'device')
          .map((d) => ({
            label: `$(plug) ${d.model}`,
            description: `USB • ${d.serial}${activeId === `usb:${d.serial}` ? ' (Active)' : ''}`,
            kindType: 'usb' as const,
            target: d.serial
          })),
        ...knownWifiDevices.map((w) => ({
          label: `$(radio-tower) ${w.serviceName}`,
          description: `Wi-Fi • ${w.host}:${w.wsPort}${activeId === w.id ? ' (Active)' : ''}`,
          kindType: 'wifi' as const,
          target: w.host,
          httpPort: w.httpPort,
          wsPort: w.wsPort
        })),
        {
          label: '$(search) Scan & Pair New Wi-Fi Device…',
          description: 'mDNS or Manual IP',
          kindType: 'scan' as const
        }
      ];

      const picked = await vscode.window.showQuickPick(items, {
        placeHolder: 'Switch active DroidBridge phone (for Live Mirror & AI Agents)'
      });
      if (!picked) return;
      if (picked.kindType === 'usb' && picked.target) {
        await connectUsbDevice(picked.target);
      } else if (picked.kindType === 'wifi' && picked.target) {
        await connectWifiDevice(picked.target, picked.httpPort, picked.wsPort);
      } else {
        await connectWifiDevice();
      }
    }),
    vscode.commands.registerCommand('droidbridge.grantPermissionsAdb', async (serial?: string) => {
      const target =
        serial ??
        bridge.connection?.serial ??
        (await adb.listDevices()).find((d) => d.state === 'device')?.serial;
      if (!target) {
        void vscode.window.showWarningMessage('Plug in an authorized USB debugging device to run ADB permission helpers.');
        return;
      }
      const res = await adb.grantAllDebugPermissions(target);
      if (bridge.isConnected) {
        await bridge.fetchStatus().catch(() => undefined);
      }
      if (res.ok) {
        void vscode.window.showInformationMessage(`ADB helpers complete: ${res.notes.join(' • ')}`);
      } else {
        void vscode.window.showWarningMessage(`ADB helpers could not complete: ${res.notes.join(' • ')}`);
      }
    }),
    vscode.commands.registerCommand('droidbridge.rotateDevice', async (mode?: DeviceOrientationMode) => {
      let chosen = mode;
      if (!chosen) {
        const pick = await vscode.window.showQuickPick(
          [
            { label: 'Portrait', value: 'portrait' as const },
            { label: 'Landscape', value: 'landscape' as const },
            { label: 'Auto-Rotate', value: 'auto' as const }
          ],
          { placeHolder: 'Select target Android screen orientation' }
        );
        if (!pick) return;
        chosen = pick.value;
      }
      const res = await actions.setOrientation(chosen);
      if (res.ok) {
        void vscode.window.showInformationMessage(`Device orientation set to ${chosen}.`);
      } else {
        void vscode.window.showWarningMessage(String(res.error ?? 'Orientation change requires a USB ADB device.'));
      }
    }),
    vscode.commands.registerCommand('droidbridge.pushClipboard', async () => {
      if (!bridge.isConnected) {
        void vscode.window.showWarningMessage('Connect a DroidBridge device first.');
        return;
      }
      const res = await actions.pushHostClipboardToDevice();
      if (res.ok) {
        void vscode.window.showInformationMessage(`Sent desktop clipboard (${res.length ?? 0} chars) to phone.`);
      } else {
        void vscode.window.showErrorMessage(String(res.error ?? 'Failed to push clipboard.'));
      }
    }),
    vscode.commands.registerCommand('droidbridge.pullClipboard', async () => {
      if (!bridge.isConnected) {
        void vscode.window.showWarningMessage('Connect a DroidBridge device first.');
        return;
      }
      const res = await actions.pullDeviceClipboardToHost();
      if (res.ok) {
        void vscode.window.showInformationMessage(`Copied phone clipboard (${res.text.length} chars) to desktop.`);
      } else {
        void vscode.window.showErrorMessage('Failed to read phone clipboard.');
      }
    }),
    vscode.commands.registerCommand('droidbridge.captureDebugBundle', async () => {
      if (!bridge.isConnected) {
        void vscode.window.showWarningMessage('Connect a DroidBridge device first.');
        return;
      }
      const bundle = await actions.captureDebugBundle('manual');
      const open = await vscode.window.showInformationMessage(
        `Saved Debug Bundle (${path.basename(bundle.bundlePath)})`,
        'Open JSON Bundle',
        'Open Screenshot'
      );
      if (open === 'Open JSON Bundle') {
        await vscode.commands.executeCommand('vscode.open', vscode.Uri.file(bundle.bundlePath));
      } else if (open === 'Open Screenshot' && bundle.screenshotPath) {
        await vscode.commands.executeCommand('vscode.open', vscode.Uri.file(bundle.screenshotPath));
      }
    }),
    vscode.commands.registerCommand('droidbridge.auditUiLayout', async () => {
      if (!bridge.isConnected) {
        void vscode.window.showWarningMessage('Connect a DroidBridge device first.');
        return;
      }
      const audit = await actions.auditUiLayout(true);
      const score = Number(audit.score ?? 0);
      const issues = Number(audit.issue_count ?? 0);
      const viewBtn = await vscode.window.showInformationMessage(
        `UI Layout Audit Score: ${score}/100 (${issues} issue${issues === 1 ? '' : 's'})`,
        'Open JSON Report'
      );
      if (viewBtn === 'Open JSON Report') {
        const doc = await vscode.workspace.openTextDocument({
          language: 'json',
          content: JSON.stringify(audit, null, 2)
        });
        await vscode.window.showTextDocument(doc);
      }
    }),
    vscode.commands.registerCommand('droidbridge.disconnect', () => {
      bridge.disconnect();
      void vscode.window.showInformationMessage('Disconnected from DroidBridge device.');
    }),
    vscode.commands.registerCommand('droidbridge.openMirror', () => {
      MirrorPanel.createOrShow(context.extensionUri, bridge, actions);
    }),
    vscode.commands.registerCommand('droidbridge.openTelemetry', async () => {
      await vscode.commands.executeCommand('droidbridge.telemetryView.focus');
    }),
    vscode.commands.registerCommand('droidbridge.deployApk', async () => {
      if (!bridge.isConnected) {
        void vscode.window.showWarningMessage('Connect a device via USB or Wi-Fi before deploying an APK.');
        return;
      }
      const found = await vscode.workspace.findFiles('**/build/outputs/apk/**/*.apk', '**/node_modules/**', 12);
      let apkPath: string | undefined;
      if (found.length > 0) {
        const picked = await vscode.window.showQuickPick(
          [
            ...found.map((u) => ({ label: path.basename(u.fsPath), description: u.fsPath, fsPath: u.fsPath })),
            { label: 'Browse for .apk file…', description: '', fsPath: '' }
          ],
          { placeHolder: 'Select an APK to stream to your phone via DBPK' }
        );
        if (!picked) return;
        apkPath = picked.fsPath || undefined;
      }
      if (!apkPath) {
        const uri = await vscode.window.showOpenDialog({
          canSelectMany: false,
          filters: { 'Android APK': ['apk'] }
        });
        if (!uri?.[0]) return;
        apkPath = uri[0].fsPath;
      }
      await vscode.window.withProgress(
        {
          location: vscode.ProgressLocation.Notification,
          title: `DroidBridge: Deploying ${path.basename(apkPath)}`,
          cancellable: false
        },
        async (progress) => {
          let lastPct = 0;
          await bridge.uploadApkChunked(apkPath!, undefined, true, (sent, total) => {
            const pct = Math.round((sent / total) * 100);
            if (pct > lastPct) {
              progress.report({ increment: pct - lastPct, message: `${pct}%` });
              lastPct = pct;
            }
          });
        }
      );
    }),
    vscode.commands.registerCommand('droidbridge.installCompanionApk', async (serial?: string) => {
      const devices = await adb.listDevices();
      const target = serial ?? devices.find((d) => d.state === 'device')?.serial;
      if (!target) {
        void vscode.window.showWarningMessage('No USB debugging device detected.');
        return;
      }
      const candidates = await vscode.workspace.findFiles('**/app/build/outputs/apk/**/*.apk', '**/node_modules/**', 5);
      let apkPath: string | undefined = candidates[0]?.fsPath;
      if (!apkPath) {
        const picked = await vscode.window.showOpenDialog({
          canSelectMany: false,
          title: 'Select DroidBridge Companion APK',
          filters: { 'Android APK': ['apk'] }
        });
        apkPath = picked?.[0]?.fsPath;
      }
      if (!apkPath) return;
      const res = await adb.installCompanionApk(target, apkPath);
      if (res.ok) {
        void vscode.window.showInformationMessage('DroidBridge installed! Connecting over USB…');
        await connectUsbDevice(target);
      } else {
        void vscode.window.showErrorMessage(`ADB install failed: ${res.output}`);
      }
    }),
    vscode.commands.registerCommand('droidbridge.takeScreenshot', async () => {
      if (!bridge.isConnected) {
        void vscode.window.showWarningMessage('Connect a DroidBridge device first.');
        return;
      }
      const res = await actions.captureScreenshot('manual');
      if (res.ok && res.filePath) {
        const open = await vscode.window.showInformationMessage(
          `Saved screenshot to ${path.basename(res.filePath)}`,
          'Open Image'
        );
        if (open === 'Open Image') {
          await vscode.commands.executeCommand('vscode.open', vscode.Uri.file(res.filePath));
        }
      } else {
        void vscode.window.showErrorMessage(res.error ?? 'Failed to capture screenshot');
      }
    }),
    vscode.commands.registerCommand('droidbridge.toggleRecording', async () => {
      if (!bridge.isConnected) {
        void vscode.window.showWarningMessage('Connect a DroidBridge device first.');
        return;
      }
      const nextAction = activeRecording ? 'stop' : 'start';
      const res = await actions.recordScreen(nextAction, 30);
      if (nextAction === 'start' && res.ok) {
        activeRecording = true;
        void vscode.window.showInformationMessage('Screen recording started on phone.');
      } else if (nextAction === 'stop') {
        activeRecording = false;
        const savedPath = typeof res.local_file_path === 'string' ? res.local_file_path : undefined;
        if (savedPath) {
          void vscode.window.showInformationMessage(`Saved screen recording: ${path.basename(savedPath)}`);
        } else {
          void vscode.window.showInformationMessage('Screen recording stopped.');
        }
      }
    }),
    vscode.commands.registerCommand('droidbridge.hotReload', async () => {
      if (!bridge.isConnected) {
        void vscode.window.showWarningMessage('Connect a DroidBridge device first.');
        return;
      }
      const fw = await vscode.window.showQuickPick(['react_native', 'flutter', 'compose_json'], {
        placeHolder: 'Select framework to trigger reload'
      });
      if (!fw) return;
      await actions.hotReload(fw);
      void vscode.window.showInformationMessage(`Sent ${fw} hot reload signal.`);
    }),
    vscode.commands.registerCommand('droidbridge.copyMcpConfig', async () => {
      const snippet = JSON.stringify(
        {
          mcpServers: {
            droidbridge: {
              url: mcpProxy.endpointUrl
            }
          }
        },
        null,
        2
      );
      await vscode.env.clipboard.writeText(snippet);
      void vscode.window.showInformationMessage(`Copied DroidBridge MCP config (${mcpProxy.endpointUrl}) to clipboard.`);
    })
  );

  adb.startWatching(2500);
}

export function deactivate(): void {
  // Handled by context.subscriptions disposables
}
