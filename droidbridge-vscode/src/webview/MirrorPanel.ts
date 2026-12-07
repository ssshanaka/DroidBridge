import * as vscode from 'vscode';
import { DeviceActionService } from '../agent/DeviceActionService';
import { BridgeClient, DbsfFrame } from '../bridge/BridgeClient';
import { ActiveDeviceConnection, AgentReticleEvent } from '../types';

export class MirrorPanel implements vscode.Disposable {
  public static currentPanel: MirrorPanel | undefined;
  private readonly panel: vscode.WebviewPanel;
  private readonly disposables: vscode.Disposable[] = [];
  private isRecording = false;
  private isStreaming = false;

  public static createOrShow(
    extensionUri: vscode.Uri,
    bridge: BridgeClient,
    actions: DeviceActionService
  ): MirrorPanel {
    const column = vscode.ViewColumn.Beside;
    if (MirrorPanel.currentPanel) {
      MirrorPanel.currentPanel.panel.reveal(column);
      MirrorPanel.currentPanel.syncState();
      return MirrorPanel.currentPanel;
    }

    const panel = vscode.window.createWebviewPanel(
      'droidbridge.liveMirror',
      'DroidBridge: Live Device',
      column,
      {
        enableScripts: true,
        retainContextWhenHidden: true,
        localResourceRoots: [extensionUri]
      }
    );

    MirrorPanel.currentPanel = new MirrorPanel(panel, bridge, actions);
    return MirrorPanel.currentPanel;
  }

  private constructor(
    panel: vscode.WebviewPanel,
    private readonly bridge: BridgeClient,
    private readonly actions: DeviceActionService
  ) {
    this.panel = panel;
    this.panel.webview.html = this.getHtml();

    this.disposables.push(
      this.panel.onDidDispose(() => this.dispose()),
      this.bridge.onConnectionChanged((conn) => this.postConnectionState(conn)),
      this.bridge.onFrame((frame) => this.postFrame(frame)),
      this.bridge.onStreamStatus((st) => {
        this.isStreaming = Boolean(st.streaming);
        void this.panel.webview.postMessage({ type: 'streamStatus', streaming: this.isStreaming });
      }),
      this.bridge.onScreenRecord((rec) => {
        this.isRecording = rec.status === 'recording';
        void this.panel.webview.postMessage({ type: 'recordStatus', recording: this.isRecording });
      }),
      this.actions.onReticle((reticle) => this.postReticle(reticle)),
      this.panel.webview.onDidReceiveMessage((msg) => void this.handleWebviewMessage(msg))
    );

    this.syncState();
    if (this.bridge.isConnected) {
      void this.startStream();
    }
  }

  public syncState(): void {
    this.postConnectionState(this.bridge.connection);
  }

  public async startStream(): Promise<void> {
    if (!this.bridge.isConnected) return;
    const cfg = vscode.workspace.getConfiguration('droidbridge');
    const fps = cfg.get<number>('streamFps', 18);
    const quality = cfg.get<number>('streamQuality', 70);
    const maxWidth = cfg.get<number>('streamMaxWidth', 540);
    try {
      const res = await this.bridge.sendCommand('stream_screen', {
        action: 'start',
        fps,
        quality,
        max_width: maxWidth
      });
      this.isStreaming = Boolean(res.streaming ?? res.ok);
      void this.panel.webview.postMessage({
        type: 'streamStatus',
        streaming: this.isStreaming,
        error: res.ok === false ? String(res.error ?? '') : undefined
      });
    } catch (err) {
      void this.panel.webview.postMessage({
        type: 'streamStatus',
        streaming: false,
        error: err instanceof Error ? err.message : String(err)
      });
    }
  }

  public async stopStream(): Promise<void> {
    if (!this.bridge.isConnected) return;
    try {
      await this.bridge.sendCommand('stream_screen', { action: 'stop' });
    } catch {
      // ignore
    }
    this.isStreaming = false;
    void this.panel.webview.postMessage({ type: 'streamStatus', streaming: false });
  }

  private postConnectionState(conn: ActiveDeviceConnection | undefined): void {
    void this.panel.webview.postMessage({
      type: 'connectionState',
      connected: Boolean(conn && conn.authenticated),
      connection: conn ?? null,
      recording: this.isRecording,
      streaming: this.isStreaming
    });
  }

  private postFrame(frame: DbsfFrame): void {
    void this.panel.webview.postMessage({
      type: 'frame',
      width: frame.width,
      height: frame.height,
      timestamp: frame.timestamp,
      jpegBase64: frame.jpegBase64
    });
  }

  private postReticle(reticle: AgentReticleEvent): void {
    void this.panel.webview.postMessage({ type: 'agentReticle', reticle });
  }

  private async handleWebviewMessage(msg: Record<string, unknown>): Promise<void> {
    const type = String(msg.type ?? '');
    try {
      switch (type) {
        case 'ready':
          this.syncState();
          if (this.bridge.isConnected && !this.isStreaming) {
            await this.startStream();
          }
          break;
        case 'tap':
          await this.actions.tap(Number(msg.x), Number(msg.y), true, false);
          break;
        case 'longPress':
          await this.actions.longPress(Number(msg.x), Number(msg.y), Number(msg.durationMs ?? 600), true, false);
          break;
        case 'swipe':
          await this.actions.swipe(
            Number(msg.x1),
            Number(msg.y1),
            Number(msg.x2),
            Number(msg.y2),
            Number(msg.durationMs ?? 240),
            true,
            false
          );
          break;
        case 'injectText':
          await this.actions.typeText(String(msg.text ?? ''), false);
          break;
        case 'pressKey':
          await this.actions.pressKey(String(msg.key ?? 'BACK'), false);
          break;
        case 'toggleStream':
          if (this.isStreaming) {
            await this.stopStream();
          } else {
            await this.startStream();
          }
          break;
        case 'screenshot':
          await vscode.commands.executeCommand('droidbridge.takeScreenshot');
          break;
        case 'toggleRecord':
          await vscode.commands.executeCommand('droidbridge.toggleRecording');
          break;
        case 'refreshStatus':
          if (this.bridge.isConnected) {
            await this.bridge.fetchStatus();
            if (!this.isStreaming) await this.startStream();
          }
          break;
        case 'connectUsb':
          await vscode.commands.executeCommand('droidbridge.connectUsb');
          break;
      }
    } catch (err) {
      void vscode.window.showErrorMessage(
        `DroidBridge mirror error: ${err instanceof Error ? err.message : String(err)}`
      );
    }
  }

  private getHtml(): string {
    return /* html */ `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<style>
  :root {
    --bg: var(--vscode-editor-background, #0f172a);
    --surface: var(--vscode-sideBar-background, #1e293b);
    --border: var(--vscode-panel-border, rgba(148,163,184,0.22));
    --fg: var(--vscode-editor-foreground, #f8fafc);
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
    padding: 0;
    height: 100vh;
    display: flex;
    flex-direction: column;
    background: var(--bg);
    color: var(--fg);
    font-family: var(--vscode-font-family, system-ui, sans-serif);
    overflow: hidden;
    user-select: none;
  }
  .topbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    padding: 8px 14px;
    border-bottom: 1px solid var(--border);
    background: var(--surface);
    font-size: 12px;
  }
  .pill {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 3px 9px;
    border-radius: 999px;
    border: 1px solid var(--border);
    font-family: var(--mono);
    font-size: 11px;
  }
  .dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--muted);
  }
  .dot.live { background: var(--emerald); box-shadow: 0 0 8px var(--emerald); }
  .dot.agent { background: var(--cobalt); box-shadow: 0 0 8px var(--cobalt); }
  .btn {
    border: 1px solid var(--border);
    background: transparent;
    color: var(--fg);
    padding: 4px 10px;
    border-radius: 6px;
    cursor: pointer;
    font-size: 11px;
    font-weight: 500;
  }
  .btn:hover { background: rgba(255,255,255,0.08); }
  .btn.primary { background: var(--cobalt); border-color: var(--cobalt); color: #fff; }
  .btn.recording { background: var(--crimson); border-color: var(--crimson); color: #fff; }

  .stage {
    flex: 1;
    min-height: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 14px;
    position: relative;
  }
  .phone-bezel {
    position: relative;
    padding: 10px;
    border-radius: 24px;
    background: #0b1120;
    border: 2px solid rgba(148,163,184,0.28);
    box-shadow: 0 22px 48px rgba(0,0,0,0.45);
    display: flex;
    align-items: center;
    justify-content: center;
    max-height: 100%;
    max-width: 100%;
  }
  .screen-wrap {
    position: relative;
    border-radius: 16px;
    overflow: hidden;
    background: #020617;
    display: flex;
    align-items: center;
    justify-content: center;
  }
  canvas#screen {
    display: block;
    max-height: calc(100vh - 155px);
    max-width: 100%;
    width: auto;
    height: auto;
    cursor: crosshair;
    outline: none;
  }
  canvas#overlay {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    pointer-events: none;
  }
  .empty-state {
    position: absolute;
    inset: 0;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    text-align: center;
    padding: 24px;
    gap: 10px;
    background: rgba(2, 6, 23, 0.88);
    backdrop-filter: blur(6px);
  }
  .empty-state.hidden { display: none; }
  .empty-state h3 { margin: 0; font-size: 14px; }
  .empty-state p { margin: 0; font-size: 12px; color: var(--muted); max-width: 280px; line-height: 1.45; }

  .bottom-bar {
    display: flex;
    align-items: center;
    justify-content: center;
    flex-wrap: wrap;
    gap: 6px;
    padding: 8px 12px;
    border-top: 1px solid var(--border);
    background: var(--surface);
  }
  .text-input {
    background: var(--bg);
    color: var(--fg);
    border: 1px solid var(--border);
    border-radius: 6px;
    padding: 4px 8px;
    font-size: 12px;
    width: 150px;
  }
</style>
</head>
<body>
  <div class="topbar">
    <div style="display:flex;align-items:center;gap:8px;min-width:0;">
      <span class="pill"><span id="connDot" class="dot"></span><span id="connLabel">Disconnected</span></span>
      <span class="pill" id="fpsPill">-- FPS</span>
      <span class="pill hidden" id="agentPill" style="display:none;"><span class="dot agent"></span><span id="agentLabel">Agent</span></span>
    </div>
    <div style="display:flex;align-items:center;gap:6px;">
      <button class="btn" id="btnToggleStream">Start Mirror</button>
      <button class="btn" id="btnRefresh">Refresh</button>
    </div>
  </div>

  <div class="stage">
    <div class="phone-bezel">
      <div class="screen-wrap">
        <canvas id="screen" width="540" height="1140" tabindex="0"></canvas>
        <canvas id="overlay" width="540" height="1140"></canvas>
        <div id="emptyState" class="empty-state">
          <h3 id="emptyTitle">Connect Your Android Device</h3>
          <p id="emptyDesc">Plug in via USB debugging (auto-connects) or pair over Wi-Fi in the DroidBridge sidebar.</p>
          <button class="btn primary" id="btnEmptyAction">Connect USB Device</button>
        </div>
      </div>
    </div>
  </div>

  <div class="bottom-bar">
    <button class="btn" data-key="BACK">◀ Back</button>
    <button class="btn" data-key="HOME">● Home</button>
    <button class="btn" data-key="RECENTS">■ Recents</button>
    <button class="btn" data-key="NOTIFICATIONS">▾ Shade</button>
    <input class="text-input" id="textInput" placeholder="Type & press Enter…" />
    <button class="btn" id="btnShot">📷 Shot</button>
    <button class="btn" id="btnRecord">⏺ Record MP4</button>
  </div>

<script>
  const vscode = acquireVsCodeApi();
  const screenCanvas = document.getElementById('screen');
  const overlayCanvas = document.getElementById('overlay');
  const ctx = screenCanvas.getContext('2d');
  const octx = overlayCanvas.getContext('2d');
  const connDot = document.getElementById('connDot');
  const connLabel = document.getElementById('connLabel');
  const fpsPill = document.getElementById('fpsPill');
  const agentPill = document.getElementById('agentPill');
  const agentLabel = document.getElementById('agentLabel');
  const emptyState = document.getElementById('emptyState');
  const emptyTitle = document.getElementById('emptyTitle');
  const emptyDesc = document.getElementById('emptyDesc');
  const btnEmptyAction = document.getElementById('btnEmptyAction');
  const btnToggleStream = document.getElementById('btnToggleStream');
  const btnRecord = document.getElementById('btnRecord');
  const textInput = document.getElementById('textInput');

  let frameCount = 0;
  let lastFpsTick = performance.now();
  let isConnected = false;
  let isStreaming = false;
  let downPoint = null;
  let longPressTimer = null;
  let longPressFired = false;
  let reticles = [];
  let textBuffer = '';
  let textFlushTimer = null;

  setInterval(() => {
    const now = performance.now();
    const dt = (now - lastFpsTick) / 1000;
    if (dt >= 1) {
      const fps = Math.round(frameCount / dt);
      fpsPill.textContent = isStreaming ? fps + ' FPS' : 'Paused';
      frameCount = 0;
      lastFpsTick = now;
    }
  }, 500);

  function renderOverlay() {
    const now = Date.now();
    reticles = reticles.filter((r) => now - r.ts < 950);
    octx.clearRect(0, 0, overlayCanvas.width, overlayCanvas.height);
    for (const r of reticles) {
      const alpha = Math.max(0, 1 - (now - r.ts) / 950);
      octx.save();
      octx.globalAlpha = alpha;
      octx.strokeStyle = r.agent ? '#10b981' : '#3b82f6';
      octx.lineWidth = 3;
      if (r.x2 !== undefined && r.y2 !== undefined) {
        octx.beginPath();
        octx.moveTo(r.x * overlayCanvas.width, r.y * overlayCanvas.height);
        octx.lineTo(r.x2 * overlayCanvas.width, r.y2 * overlayCanvas.height);
        octx.stroke();
      }
      if (r.x !== undefined && r.y !== undefined) {
        const cx = r.x * overlayCanvas.width;
        const cy = r.y * overlayCanvas.height;
        const radius = 12 + (1 - alpha) * 18;
        octx.beginPath();
        octx.arc(cx, cy, radius, 0, Math.PI * 2);
        octx.stroke();
      }
      octx.restore();
    }
    if (reticles.length > 0) {
      requestAnimationFrame(renderOverlay);
    }
  }

  function addReticle(r) {
    reticles.push({ ...r, ts: Date.now() });
    requestAnimationFrame(renderOverlay);
  }

  function getNormCoords(evt) {
    const rect = screenCanvas.getBoundingClientRect();
    const x = Math.min(1, Math.max(0, (evt.clientX - rect.left) / Math.max(1, rect.width)));
    const y = Math.min(1, Math.max(0, (evt.clientY - rect.top) / Math.max(1, rect.height)));
    return { x, y };
  }

  screenCanvas.addEventListener('pointerdown', (evt) => {
    if (!isConnected) return;
    screenCanvas.focus();
    screenCanvas.setPointerCapture(evt.pointerId);
    const pt = getNormCoords(evt);
    downPoint = { ...pt, time: Date.now() };
    longPressFired = false;
    clearTimeout(longPressTimer);
    longPressTimer = setTimeout(() => {
      if (!downPoint) return;
      longPressFired = true;
      addReticle({ x: downPoint.x, y: downPoint.y, agent: false });
      vscode.postMessage({ type: 'longPress', x: downPoint.x, y: downPoint.y, durationMs: 650 });
    }, 520);
  });

  screenCanvas.addEventListener('pointermove', (evt) => {
    if (!downPoint || longPressFired) return;
    const pt = getNormCoords(evt);
    const dist = Math.hypot(pt.x - downPoint.x, pt.y - downPoint.y);
    if (dist > 0.025) {
      clearTimeout(longPressTimer);
    }
  });

  screenCanvas.addEventListener('pointerup', (evt) => {
    clearTimeout(longPressTimer);
    if (!downPoint) return;
    const up = getNormCoords(evt);
    const elapsed = Math.max(60, Date.now() - downPoint.time);
    const dist = Math.hypot(up.x - downPoint.x, up.y - downPoint.y);

    if (!longPressFired) {
      if (dist > 0.025) {
        addReticle({ x: downPoint.x, y: downPoint.y, x2: up.x, y2: up.y, agent: false });
        vscode.postMessage({
          type: 'swipe',
          x1: downPoint.x,
          y1: downPoint.y,
          x2: up.x,
          y2: up.y,
          durationMs: Math.min(900, Math.max(140, elapsed))
        });
      } else {
        addReticle({ x: up.x, y: up.y, agent: false });
        vscode.postMessage({ type: 'tap', x: up.x, y: up.y });
      }
    }
    downPoint = null;
  });

  screenCanvas.addEventListener('wheel', (evt) => {
    if (!isConnected) return;
    evt.preventDefault();
    const pt = getNormCoords(evt);
    const dy = evt.deltaY > 0 ? -0.22 : 0.22;
    const y2 = Math.min(0.95, Math.max(0.05, pt.y + dy));
    vscode.postMessage({ type: 'swipe', x1: pt.x, y1: pt.y, x2: pt.x, y2, durationMs: 180 });
  }, { passive: false });

  screenCanvas.addEventListener('keydown', (evt) => {
    if (!isConnected) return;
    if (evt.key === 'Enter') {
      evt.preventDefault();
      flushTextBuffer();
      vscode.postMessage({ type: 'pressKey', key: 'ENTER' });
      return;
    }
    if (evt.key === 'Escape') {
      evt.preventDefault();
      vscode.postMessage({ type: 'pressKey', key: 'BACK' });
      return;
    }
    if (evt.key.length === 1 && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
      evt.preventDefault();
      textBuffer += evt.key;
      clearTimeout(textFlushTimer);
      textFlushTimer = setTimeout(flushTextBuffer, 260);
    }
  });

  function flushTextBuffer() {
    if (!textBuffer) return;
    const out = textBuffer;
    textBuffer = '';
    vscode.postMessage({ type: 'injectText', text: out });
  }

  textInput.addEventListener('keydown', (evt) => {
    if (evt.key === 'Enter' && textInput.value.trim()) {
      vscode.postMessage({ type: 'injectText', text: textInput.value });
      textInput.value = '';
    }
  });

  document.querySelectorAll('[data-key]').forEach((btn) => {
    btn.addEventListener('click', () => {
      vscode.postMessage({ type: 'pressKey', key: btn.getAttribute('data-key') });
    });
  });

  btnToggleStream.addEventListener('click', () => vscode.postMessage({ type: 'toggleStream' }));
  document.getElementById('btnRefresh').addEventListener('click', () => vscode.postMessage({ type: 'refreshStatus' }));
  document.getElementById('btnShot').addEventListener('click', () => vscode.postMessage({ type: 'screenshot' }));
  btnRecord.addEventListener('click', () => vscode.postMessage({ type: 'toggleRecord' }));
  btnEmptyAction.addEventListener('click', () => {
    vscode.postMessage({ type: isConnected ? 'refreshStatus' : 'connectUsb' });
  });

  window.addEventListener('message', (event) => {
    const msg = event.data;
    if (msg.type === 'frame') {
      emptyState.classList.add('hidden');
      const img = new Image();
      img.onload = () => {
        if (screenCanvas.width !== msg.width || screenCanvas.height !== msg.height) {
          screenCanvas.width = msg.width;
          screenCanvas.height = msg.height;
          overlayCanvas.width = msg.width;
          overlayCanvas.height = msg.height;
        }
        ctx.drawImage(img, 0, 0, screenCanvas.width, screenCanvas.height);
        frameCount += 1;
      };
      img.src = 'data:image/jpeg;base64,' + msg.jpegBase64;
    } else if (msg.type === 'connectionState') {
      isConnected = Boolean(msg.connected);
      isStreaming = Boolean(msg.streaming);
      if (isConnected && msg.connection) {
        connDot.classList.add('live');
        const c = msg.connection;
        connLabel.textContent = c.name + ' (' + c.transport.toUpperCase() + (c.latencyMs ? ' ' + c.latencyMs + 'ms' : '') + ')';
        const r = c.readiness;
        if (r && !r.screenCaptureGranted) {
          emptyState.classList.remove('hidden');
          emptyTitle.textContent = 'Enable Screen Capture on Phone';
          emptyDesc.textContent = 'Tap "Live Mirror" or "Guided Setup" inside DroidBridge on your Android device to grant screen projection.';
          btnEmptyAction.textContent = 'Check Readiness Again';
        } else if (!isStreaming) {
          emptyState.classList.remove('hidden');
          emptyTitle.textContent = 'Ready to Stream';
          emptyDesc.textContent = 'Connected to ' + c.name + '. Click Start Mirror to view and control the live screen.';
          btnEmptyAction.textContent = 'Start Live Mirror';
        } else {
          emptyState.classList.add('hidden');
        }
      } else {
        connDot.classList.remove('live');
        connLabel.textContent = 'Disconnected';
        emptyState.classList.remove('hidden');
        emptyTitle.textContent = 'Connect Your Android Device';
        emptyDesc.textContent = 'Plug in via USB debugging (auto-connects) or pair over Wi-Fi in the DroidBridge sidebar.';
        btnEmptyAction.textContent = 'Connect USB Device';
      }
      btnToggleStream.textContent = isStreaming ? 'Pause Mirror' : 'Start Mirror';
    } else if (msg.type === 'streamStatus') {
      isStreaming = Boolean(msg.streaming);
      btnToggleStream.textContent = isStreaming ? 'Pause Mirror' : 'Start Mirror';
      if (msg.error) {
        emptyState.classList.remove('hidden');
        emptyTitle.textContent = 'Mirror Needs Permission';
        emptyDesc.textContent = msg.error;
        btnEmptyAction.textContent = 'Retry Mirror';
      } else if (isStreaming) {
        emptyState.classList.add('hidden');
      }
    } else if (msg.type === 'recordStatus') {
      const rec = Boolean(msg.recording);
      btnRecord.textContent = rec ? '⏹ Stop & Save MP4' : '⏺ Record MP4';
      btnRecord.classList.toggle('recording', rec);
    } else if (msg.type === 'agentReticle') {
      const r = msg.reticle;
      agentPill.style.display = 'inline-flex';
      agentLabel.textContent = r.label;
      if (r.x !== undefined && r.y !== undefined) {
        addReticle({ x: r.x, y: r.y, x2: r.x2, y2: r.y2, agent: true });
      }
      setTimeout(() => {
        agentPill.style.display = 'none';
      }, 2500);
    }
  });

  vscode.postMessage({ type: 'ready' });
</script>
</body>
</html>`;
  }

  dispose(): void {
    MirrorPanel.currentPanel = undefined;
    while (this.disposables.length > 0) {
      this.disposables.pop()?.dispose();
    }
    this.panel.dispose();
  }
}
