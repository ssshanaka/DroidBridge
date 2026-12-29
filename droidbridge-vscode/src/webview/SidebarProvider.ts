import * as vscode from 'vscode';
import { AdbManager } from '../adb/AdbManager';
import { DeviceActionService } from '../agent/DeviceActionService';
import { LocalMcpProxy } from '../agent/LocalMcpProxy';
import { BridgeClient } from '../bridge/BridgeClient';
import { MdnsDiscovery } from '../discovery/MdnsDiscovery';
import { ActiveDeviceConnection, AdbDevice, AgentActivityItem, DiscoveredWifiDevice } from '../types';

export class SidebarProvider implements vscode.WebviewViewProvider, vscode.Disposable {
  public static readonly viewType = 'droidbridge.sidebarView';
  private view: vscode.WebviewView | undefined;
  private adbDevices: AdbDevice[] = [];
  private wifiDevices: DiscoveredWifiDevice[] = [];
  private readonly disposables: vscode.Disposable[] = [];

  constructor(
    private readonly extensionUri: vscode.Uri,
    private readonly adb: AdbManager,
    private readonly mdns: MdnsDiscovery,
    private readonly bridge: BridgeClient,
    private readonly actions: DeviceActionService,
    private readonly mcpProxy: LocalMcpProxy
  ) {
    this.disposables.push(
      this.adb.onDevicesChanged((devs) => {
        this.adbDevices = devs;
        this.postState();
      }),
      this.mdns.onDiscovered((devs) => {
        this.wifiDevices = devs;
        this.postState();
      }),
      this.bridge.onConnectionChanged(() => this.postState()),
      this.actions.onActivityChanged(() => this.postState())
    );
  }

  resolveWebviewView(webviewView: vscode.WebviewView): void {
    this.view = webviewView;
    webviewView.webview.options = {
      enableScripts: true,
      localResourceRoots: [this.extensionUri]
    };
    webviewView.webview.html = this.getHtml();

    webviewView.webview.onDidReceiveMessage(async (msg: Record<string, unknown>) => {
      switch (msg.type) {
        case 'ready':
          this.adbDevices = await this.adb.listDevices();
          this.postState();
          break;
        case 'connectUsb':
          await vscode.commands.executeCommand('droidbridge.connectUsb', msg.serial);
          break;
        case 'grantPermissions':
          await vscode.commands.executeCommand('droidbridge.grantPermissionsAdb', msg.serial);
          break;
        case 'switchDevice':
          await vscode.commands.executeCommand('droidbridge.switchDevice');
          break;
        case 'scanWifi':
          await this.mdns.scanOnce();
          this.postState();
          break;
        case 'pairWifi':
          await vscode.commands.executeCommand('droidbridge.connectWifi', msg.host, msg.httpPort, msg.wsPort);
          break;
        case 'disconnect':
          await vscode.commands.executeCommand('droidbridge.disconnect');
          break;
        case 'openMirror':
          await vscode.commands.executeCommand('droidbridge.openMirror');
          break;
        case 'openTelemetry':
          await vscode.commands.executeCommand('droidbridge.openTelemetry');
          break;
        case 'deployApk':
          await vscode.commands.executeCommand('droidbridge.deployApk');
          break;
        case 'installCompanion':
          await vscode.commands.executeCommand('droidbridge.installCompanionApk', msg.serial);
          break;
        case 'screenshot':
          await vscode.commands.executeCommand('droidbridge.takeScreenshot');
          break;
        case 'toggleRecord':
          await vscode.commands.executeCommand('droidbridge.toggleRecording');
          break;
        case 'debugBundle':
          await vscode.commands.executeCommand('droidbridge.captureDebugBundle');
          break;
        case 'pushClip':
          await vscode.commands.executeCommand('droidbridge.pushClipboard');
          break;
        case 'hotReload':
          await vscode.commands.executeCommand('droidbridge.hotReload');
          break;
        case 'copyMcp':
          await vscode.commands.executeCommand('droidbridge.copyMcpConfig');
          break;
        case 'openArtifact':
          if (typeof msg.path === 'string' && msg.path) {
            await vscode.commands.executeCommand('vscode.open', vscode.Uri.file(msg.path));
          }
          break;
      }
    });
  }

  public postState(): void {
    if (!this.view) return;
    const conn: ActiveDeviceConnection | undefined = this.bridge.connection;
    const activities: AgentActivityItem[] = this.actions.activities.slice(0, 12);
    void this.view.webview.postMessage({
      type: 'state',
      connection: conn ?? null,
      adbDevices: this.adbDevices,
      wifiDevices: this.wifiDevices,
      mcpEndpoint: this.mcpProxy.endpointUrl,
      activities
    });
  }

  private getHtml(): string {
    return /* html */ `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<style>
  :root {
    --bg: var(--vscode-sideBar-background, #0f172a);
    --card: var(--vscode-editor-background, #1e293b);
    --border: var(--vscode-panel-border, rgba(148,163,184,0.22));
    --fg: var(--vscode-foreground, #e2e8f0);
    --muted: var(--vscode-descriptionForeground, #94a3b8);
    --cobalt: #2563eb;
    --emerald: #10b981;
    --amber: #f59e0b;
    --crimson: #ef4444;
    --mono: var(--vscode-editor-font-family, monospace);
  }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    padding: 10px;
    font-family: var(--vscode-font-family, system-ui, sans-serif);
    font-size: 12px;
    color: var(--fg);
    background: var(--bg);
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .card {
    background: var(--card);
    border: 1px solid var(--border);
    border-radius: 8px;
    padding: 10px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .section-title {
    font-size: 10px;
    text-transform: uppercase;
    letter-spacing: 0.08em;
    color: var(--muted);
    font-weight: 700;
    display: flex;
    align-items: center;
    justify-content: space-between;
  }
  .row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
    flex-wrap: wrap;
  }
  .grid2 {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 6px;
  }
  .btn {
    border: 1px solid var(--border);
    background: transparent;
    color: var(--fg);
    padding: 6px 8px;
    border-radius: 6px;
    cursor: pointer;
    font-size: 11px;
    font-weight: 500;
    text-align: center;
  }
  .btn:hover { background: rgba(255,255,255,0.08); }
  .btn.primary { background: var(--cobalt); border-color: var(--cobalt); color: #fff; }
  .btn.sm { padding: 3px 7px; font-size: 10px; }
  .pill {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 2px 7px;
    border-radius: 999px;
    font-size: 10px;
    border: 1px solid var(--border);
    font-family: var(--mono);
  }
  .ok { color: var(--emerald); border-color: rgba(16,185,129,0.4); }
  .warn { color: var(--amber); border-color: rgba(245,158,11,0.4); }
  .err { color: var(--crimson); border-color: rgba(239,68,68,0.4); }
  .mono { font-family: var(--mono); font-size: 11px; word-break: break-all; }
  .item {
    padding: 6px 8px;
    border: 1px solid var(--border);
    border-radius: 6px;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .item.active-item {
    border-color: rgba(16,185,129,0.55);
  }
  .muted { color: var(--muted); font-size: 11px; }
</style>
</head>
<body>
  <div class="card">
    <div class="section-title">
      <span>Active Device</span>
      <span id="statusBadge" class="pill warn">Offline</span>
    </div>
    <div id="activeBody" class="muted">Plug in a USB debugging phone or pair over Wi-Fi.</div>
    <div class="grid2">
      <button class="btn primary" id="btnMirror">Open Live Mirror</button>
      <button class="btn" id="btnTelemetry">Open Telemetry</button>
    </div>
  </div>

  <div class="card">
    <div class="section-title">
      <span>USB &amp; Wi-Fi Devices</span>
      <div style="display:flex;gap:4px;">
        <button class="btn sm" id="btnSwitch">Switch</button>
        <button class="btn sm" id="btnScanWifi">Scan</button>
      </div>
    </div>
    <div id="devicesList" class="muted">Searching ADB &amp; LAN…</div>
    <button class="btn" id="btnManualWifi">Pair Wi-Fi by IP / Code</button>
  </div>

  <div class="card">
    <div class="section-title"><span>Quick Testing &amp; Deploy</span></div>
    <div class="grid2">
      <button class="btn" id="btnDeploy">Deploy APK</button>
      <button class="btn" id="btnDebugBundle">Debug Bundle</button>
      <button class="btn" id="btnShot">Screenshot</button>
      <button class="btn" id="btnRecord">Record MP4</button>
      <button class="btn" id="btnPushClip">Send Clipboard</button>
      <button class="btn" id="btnHotReload">Hot Reload</button>
    </div>
  </div>

  <div class="card">
    <div class="section-title">
      <span>AI Agent &amp; MCP Bridge</span>
      <button class="btn sm" id="btnCopyMcp">Copy MCP</button>
    </div>
    <div class="mono muted" id="mcpUrl">http://127.0.0.1:8776/mcp</div>
    <div id="agentFeed" class="muted">27 agent tools active (semantic tap/wait/assert, debug bundle, smoke test, clipboard, multi-device).</div>
  </div>

<script>
  const vscode = acquireVsCodeApi();
  const statusBadge = document.getElementById('statusBadge');
  const activeBody = document.getElementById('activeBody');
  const devicesList = document.getElementById('devicesList');
  const mcpUrl = document.getElementById('mcpUrl');
  const agentFeed = document.getElementById('agentFeed');

  document.getElementById('btnMirror').onclick = () => vscode.postMessage({ type: 'openMirror' });
  document.getElementById('btnTelemetry').onclick = () => vscode.postMessage({ type: 'openTelemetry' });
  document.getElementById('btnSwitch').onclick = () => vscode.postMessage({ type: 'switchDevice' });
  document.getElementById('btnScanWifi').onclick = () => vscode.postMessage({ type: 'scanWifi' });
  document.getElementById('btnManualWifi').onclick = () => vscode.postMessage({ type: 'pairWifi' });
  document.getElementById('btnDeploy').onclick = () => vscode.postMessage({ type: 'deployApk' });
  document.getElementById('btnDebugBundle').onclick = () => vscode.postMessage({ type: 'debugBundle' });
  document.getElementById('btnHotReload').onclick = () => vscode.postMessage({ type: 'hotReload' });
  document.getElementById('btnShot').onclick = () => vscode.postMessage({ type: 'screenshot' });
  document.getElementById('btnRecord').onclick = () => vscode.postMessage({ type: 'toggleRecord' });
  document.getElementById('btnPushClip').onclick = () => vscode.postMessage({ type: 'pushClip' });
  document.getElementById('btnCopyMcp').onclick = () => vscode.postMessage({ type: 'copyMcp' });

  function escapeHtml(s) {
    return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');
  }

  window.addEventListener('message', (event) => {
    const msg = event.data;
    if (msg.type !== 'state') return;

    mcpUrl.textContent = msg.mcpEndpoint;

    const conn = msg.connection;
    if (conn && conn.reconnecting) {
      statusBadge.textContent = 'Reconnecting…';
      statusBadge.className = 'pill warn';
      activeBody.innerHTML = '<div><strong>' + escapeHtml(conn.name) + '</strong></div><div class="muted">Auto-reconnecting with backoff…</div>';
    } else if (conn && conn.authenticated) {
      statusBadge.textContent = conn.transport.toUpperCase() + ' Connected';
      statusBadge.className = 'pill ok';
      const r = conn.readiness;
      let readinessHtml = '';
      if (r) {
        readinessHtml = '<div style="display:flex;flex-wrap:wrap;gap:4px;margin-top:6px;">' +
          '<span class="pill ' + (r.accessibilityEnabled ? 'ok' : 'warn') + '">Touch ' + (r.accessibilityEnabled ? 'OK' : 'Off') + '</span>' +
          '<span class="pill ' + (r.screenCaptureGranted ? 'ok' : 'warn') + '">Mirror ' + (r.screenCaptureGranted ? 'OK' : 'Off') + '</span>' +
          '<span class="pill ' + (r.systemLogcatGranted ? 'ok' : 'warn') + '">Logcat ' + (r.systemLogcatGranted ? 'OK' : 'App') + '</span>' +
          '</div>';
      }
      const adbFixBtn = conn.serial
        ? '<button class="btn sm" onclick="grantPermissions(\'' + escapeHtml(conn.serial) + '\')">Fix Perms (ADB)</button>'
        : '';
      activeBody.innerHTML =
        '<div><strong>' + escapeHtml(conn.name) + '</strong> <span class="mono muted">(' + escapeHtml(conn.host) + ':' + conn.wsPort + ')</span></div>' +
        readinessHtml +
        '<div style="display:flex;gap:6px;margin-top:6px;">' + adbFixBtn + '<button class="btn sm" onclick="disconnect()">Disconnect</button></div>';
    } else {
      statusBadge.textContent = 'Offline';
      statusBadge.className = 'pill warn';
      activeBody.textContent = 'Plug in a USB debugging phone or pair over Wi-Fi.';
    }

    const adb = msg.adbDevices || [];
    const wifi = msg.wifiDevices || [];
    if (adb.length === 0 && wifi.length === 0) {
      devicesList.innerHTML = '<div class="muted">No USB or Wi-Fi devices found yet.</div>';
    } else {
      let html = '';
      for (const d of adb) {
        const isActive = conn && conn.serial === d.serial;
        html += '<div class="item ' + (isActive ? 'active-item' : '') + '">' +
          '<div class="row"><strong>USB: ' + escapeHtml(d.model) + '</strong><span class="pill ' + (isActive ? 'ok' : (d.state === 'device' ? 'ok' : 'warn')) + '">' + (isActive ? 'Active' : escapeHtml(d.state)) + '</span></div>' +
          '<div class="mono muted">' + escapeHtml(d.serial) + '</div>' +
          '<div class="row">' +
          '<button class="btn sm primary" onclick="connectUsb(\'' + escapeHtml(d.serial) + '\')">' + (isActive ? 'Reconnect' : 'Use Phone') + '</button>' +
          '<button class="btn sm" onclick="grantPermissions(\'' + escapeHtml(d.serial) + '\')">ADB Perms</button>' +
          '<button class="btn sm" onclick="installCompanion(\'' + escapeHtml(d.serial) + '\')">Install</button>' +
          '</div></div>';
      }
      for (const w of wifi) {
        const isActive = conn && conn.transport === 'wifi' && conn.host === w.host;
        html += '<div class="item ' + (isActive ? 'active-item' : '') + '">' +
          '<div class="row"><strong>Wi-Fi: ' + escapeHtml(w.serviceName) + '</strong><span class="pill ok">' + (isActive ? 'Active' : 'LAN') + '</span></div>' +
          '<div class="mono muted">' + escapeHtml(w.host) + ':' + w.wsPort + '</div>' +
          '<button class="btn sm primary" onclick="pairWifi(\'' + escapeHtml(w.host) + '\',' + w.httpPort + ',' + w.wsPort + ')">' + (isActive ? 'Reconnect' : 'Pair & Use') + '</button>' +
          '</div>';
      }
      devicesList.innerHTML = html;
    }

    const acts = msg.activities || [];
    if (acts.length === 0) {
      agentFeed.innerHTML = '<div class="muted">Ready for AI agents (27 LM tools + MCP proxy active).</div>';
    } else {
      agentFeed.innerHTML = acts.map((a) => {
        const cls = a.status === 'ok' ? 'ok' : (a.status === 'error' ? 'err' : 'warn');
        const link = a.artifactPath
          ? ' <button class="btn sm" onclick="openArtifact(\'' + escapeHtml(a.artifactPath).replace(/\\\\/g, '\\\\\\\\') + '\')">Open</button>'
          : '';
        return '<div class="item"><div class="row"><span class="mono">' + escapeHtml(a.toolName) + '</span><span class="pill ' + cls + '">' + escapeHtml(a.status) + '</span></div>' +
          '<div class="muted">' + escapeHtml(a.summary) + link + '</div></div>';
      }).join('');
    }
  });

  window.connectUsb = (serial) => vscode.postMessage({ type: 'connectUsb', serial });
  window.grantPermissions = (serial) => vscode.postMessage({ type: 'grantPermissions', serial });
  window.installCompanion = (serial) => vscode.postMessage({ type: 'installCompanion', serial });
  window.pairWifi = (host, httpPort, wsPort) => vscode.postMessage({ type: 'pairWifi', host, httpPort, wsPort });
  window.disconnect = () => vscode.postMessage({ type: 'disconnect' });
  window.openArtifact = (p) => vscode.postMessage({ type: 'openArtifact', path: p });

  vscode.postMessage({ type: 'ready' });
</script>
</body>
</html>`;
  }

  dispose(): void {
    while (this.disposables.length > 0) {
      this.disposables.pop()?.dispose();
    }
  }
}
