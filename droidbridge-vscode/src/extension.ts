import * as path from 'node:path';
import * as vscode from 'vscode';
import { AdbManager } from './adb/AdbManager';
import { AgentToolManager } from './agent/AgentToolManager';
import { DeviceActionService } from './agent/DeviceActionService';
import { LocalMcpProxy } from './agent/LocalMcpProxy';
import { BridgeClient } from './bridge/BridgeClient';
import { MdnsDiscovery } from './discovery/MdnsDiscovery';
import { MirrorPanel } from './webview/MirrorPanel';
import { SidebarProvider } from './webview/SidebarProvider';
import { TelemetryPanelProvider } from './webview/TelemetryPanelProvider';

export async function activate(context: vscode.ExtensionContext): Promise<void> {
  const adb = new AdbManager();
  const mdns = new MdnsDiscovery(context.secrets);
  const bridge = new BridgeClient();
  const actions = new DeviceActionService(bridge);
  const agentTools = new AgentToolManager(actions);
  const mcpProxy = new LocalMcpProxy(actions, bridge);

  const cfg = vscode.workspace.getConfiguration('droidbridge');
  await mcpProxy.start(cfg.get<number>('mcpProxyPort', 8776));
  agentTools.registerAll();

  const statusBar = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left, 100);
  statusBar.command = 'droidbridge.openMirror';
  statusBar.show();

  const updateStatusBar = () => {
    const conn = bridge.connection;
    if (conn && conn.authenticated) {
      const lat = conn.latencyMs ? ` ${conn.latencyMs}ms` : '';
      statusBar.text = `$(device-mobile) DroidBridge: ${conn.name} (${conn.transport.toUpperCase()}${lat})`;
      statusBar.tooltip = `Connected to ${conn.name} (${conn.host}:${conn.wsPort}) • MCP Proxy: ${mcpProxy.endpointUrl}`;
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

  const connectUsbDevice = async (explicitSerial?: string) => {
    if (connectingUsb) return;
    connectingUsb = true;
    try {
      const devices = await adb.listDevices();
      const ready = explicitSerial
        ? devices.find((d) => d.serial === explicitSerial && d.state === 'device')
        : devices.find((d) => d.state === 'device');

      if (!ready) {
        if (explicitSerial !== undefined) {
          void vscode.window.showWarningMessage(
            'No authorized USB debugging Android device found. Enable USB Debugging and accept the RSA prompt.'
          );
        }
        return;
      }

      const conf = vscode.workspace.getConfiguration('droidbridge');
      const wsPort = conf.get<number>('wsPort', 8765);
      const httpPort = conf.get<number>('httpPort', 8766);
      const autoLaunch = conf.get<boolean>('autoLaunchCompanion', true);

      const setup = await adb.setupUsbPlugAndPlay(ready.serial, wsPort, httpPort, autoLaunch);
      if (!setup.companionInstalled) {
        const pick = await vscode.window.showInformationMessage(
          `USB device "${ready.model}" detected, but DroidBridge companion APK is not installed.`,
          'Install Companion APK'
        );
        if (pick === 'Install Companion APK') {
          await vscode.commands.executeCommand('droidbridge.installCompanionApk', ready.serial);
        }
        return;
      }

      // Give freshly launched Android server a brief moment to bind sockets
      await new Promise((r) => setTimeout(r, setup.launchedApp ? 900 : 150));

      await bridge.connect({
        id: `usb:${ready.serial}`,
        name: ready.model,
        transport: 'usb',
        serial: ready.serial,
        host: '127.0.0.1',
        wsPort,
        httpPort
      });

      void vscode.window.showInformationMessage(
        `DroidBridge connected to ${bridge.connection?.name ?? ready.model} over USB.`
      );
    } catch (err) {
      void vscode.window.showErrorMessage(
        `USB connection failed: ${err instanceof Error ? err.message : String(err)}`
      );
    } finally {
      connectingUsb = false;
    }
  };

  const connectWifiDevice = async (presetHost?: string, presetHttpPort?: number, presetWsPort?: number) => {
    let host = presetHost;
    if (!host) {
      const peers = await mdns.scanOnce();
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
        if (!picked) return;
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
      if (!host) return;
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
      if (!code) return;
      const pairRes = await mdns.pairWithCode(host, httpPort, code);
      if (!pairRes.ok || !pairRes.token) {
        void vscode.window.showErrorMessage(`Pairing failed: ${pairRes.error ?? 'Unknown error'}`);
        return;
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
    } catch (err) {
      await mdns.clearToken(host);
      void vscode.window.showErrorMessage(
        `Wi-Fi connection failed: ${err instanceof Error ? err.message : String(err)}`
      );
    }
  };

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
    vscode.window.registerWebviewViewProvider(SidebarProvider.viewType, sidebarProvider, {
      webviewOptions: { retainContextWhenHidden: true }
    }),
    vscode.window.registerWebviewViewProvider(TelemetryPanelProvider.viewType, telemetryProvider, {
      webviewOptions: { retainContextWhenHidden: true }
    }),
    bridge.onConnectionChanged(() => updateStatusBar()),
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

  adb.startWatching(3000);
}

export function deactivate(): void {
  // Handled by context.subscriptions disposables
}
