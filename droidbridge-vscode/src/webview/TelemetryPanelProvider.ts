import * as vscode from 'vscode';
import { BridgeClient } from '../bridge/BridgeClient';
import { PerfSnapshot, UnifiedLogEntry } from '../types';

export class TelemetryPanelProvider implements vscode.WebviewViewProvider, vscode.Disposable {
  public static readonly viewType = 'droidbridge.telemetryView';
  private view: vscode.WebviewView | undefined;
  private readonly disposables: vscode.Disposable[] = [];

  constructor(
    private readonly extensionUri: vscode.Uri,
    private readonly bridge: BridgeClient
  ) {
    this.disposables.push(
      this.bridge.onLogsAppended((entries) => {
        void this.view?.webview.postMessage({ type: 'appendLogs', entries });
      }),
      this.bridge.onPerfUpdated((perf) => {
        void this.view?.webview.postMessage({ type: 'perf', perf });
      })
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
      if (msg.type === 'ready') {
        this.pushInitial();
      } else if (msg.type === 'clear') {
        this.bridge.clearLocalLogs();
      } else if (msg.type === 'pull') {
        if (this.bridge.isConnected) {
          await this.bridge.sendCommand('request_logs', { limit: 150 });
        }
      }
    });
  }

  private pushInitial(): void {
    if (!this.view) return;
    const logs: UnifiedLogEntry[] = this.bridge.logs;
    const perf: PerfSnapshot | undefined = this.bridge.perf;
    void this.view.webview.postMessage({ type: 'init', logs, perf: perf ?? null });
  }

  private getHtml(): string {
    return /* html */ `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<style>
  :root {
    --bg: var(--vscode-panel-background, #0f172a);
    --fg: var(--vscode-foreground, #e2e8f0);
    --muted: var(--vscode-descriptionForeground, #94a3b8);
    --border: var(--vscode-panel-border, rgba(148,163,184,0.22));
    --mono: var(--vscode-editor-font-family, monospace);
  }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    height: 100vh;
    display: flex;
    flex-direction: column;
    background: var(--bg);
    color: var(--fg);
    font-family: var(--vscode-font-family, system-ui, sans-serif);
    font-size: 12px;
  }
  .toolbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 8px;
    padding: 6px 10px;
    border-bottom: 1px solid var(--border);
  }
  .group { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
  .chip {
    border: 1px solid var(--border);
    background: transparent;
    color: var(--muted);
    padding: 2px 8px;
    border-radius: 999px;
    font-size: 11px;
    cursor: pointer;
  }
  .chip.active { background: #2563eb; border-color: #2563eb; color: #fff; }
  input, select {
    background: var(--vscode-input-background, #1e293b);
    color: var(--fg);
    border: 1px solid var(--border);
    border-radius: 4px;
    padding: 3px 6px;
    font-size: 11px;
  }
  .perf {
    font-family: var(--mono);
    font-size: 11px;
    color: #10b981;
  }
  .logs {
    flex: 1;
    overflow-y: auto;
    font-family: var(--mono);
    font-size: 11px;
    line-height: 1.45;
    padding: 6px 10px;
  }
  .row { display: flex; gap: 8px; padding: 2px 0; border-bottom: 1px solid rgba(148,163,184,0.08); }
  .lvl-E { color: #f87171; }
  .lvl-W { color: #fbbf24; }
  .lvl-I { color: #60a5fa; }
  .lvl-D, .lvl-V { color: var(--muted); }
  .ch-agent { color: #34d399; font-weight: 600; }
  .msg { white-space: pre-wrap; word-break: break-word; flex: 1; }
</style>
</head>
<body>
  <div class="toolbar">
    <div class="group">
      <button class="chip active" data-ch="all">All</button>
      <button class="chip" data-ch="logcat">Logcat</button>
      <button class="chip" data-ch="crash">Crash/ANR</button>
      <button class="chip" data-ch="backend">Backend</button>
      <button class="chip" data-ch="agent">Agent</button>
      <select id="minLvl">
        <option value="V">V+</option>
        <option value="D">D+</option>
        <option value="I" selected>I+</option>
        <option value="W">W+</option>
        <option value="E">E</option>
      </select>
      <input id="search" placeholder="Filter tag or text…" />
    </div>
    <div class="group">
      <span class="perf" id="perfBar">Perf: waiting…</span>
      <button class="chip" id="btnPull">Pull Device Logs</button>
      <button class="chip" id="btnClear">Clear</button>
    </div>
  </div>
  <div class="logs" id="logs"></div>

<script>
  const vscode = acquireVsCodeApi();
  const logsEl = document.getElementById('logs');
  const perfBar = document.getElementById('perfBar');
  const searchEl = document.getElementById('search');
  const minLvlEl = document.getElementById('minLvl');
  const priority = { V: 0, D: 1, I: 2, W: 3, E: 4 };

  let allLogs = [];
  let channel = 'all';

  document.querySelectorAll('[data-ch]').forEach((b) => {
    b.onclick = () => {
      document.querySelectorAll('[data-ch]').forEach((x) => x.classList.remove('active'));
      b.classList.add('active');
      channel = b.getAttribute('data-ch');
      render();
    };
  });
  searchEl.oninput = render;
  minLvlEl.onchange = render;
  document.getElementById('btnPull').onclick = () => vscode.postMessage({ type: 'pull' });
  document.getElementById('btnClear').onclick = () => {
    allLogs = [];
    render();
    vscode.postMessage({ type: 'clear' });
  };

  function esc(s) {
    return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');
  }

  function render() {
    const q = searchEl.value.trim().toLowerCase();
    const minP = priority[minLvlEl.value] ?? 0;
    const filtered = allLogs.filter((l) => {
      if (channel !== 'all' && l.channel !== channel) return false;
      if ((priority[l.level] ?? 2) < minP) return false;
      if (q && !l.tag.toLowerCase().includes(q) && !l.message.toLowerCase().includes(q)) return false;
      return true;
    }).slice(-400);

    logsEl.innerHTML = filtered.map((l) => {
      const ts = new Date(l.timestamp).toTimeString().slice(0, 8);
      const chCls = l.channel === 'agent' ? 'ch-agent' : '';
      return '<div class="row lvl-' + l.level + '">' +
        '<span>' + ts + '</span>' +
        '<span class="' + chCls + '">[' + esc(l.channel) + '/' + l.level + ']</span>' +
        '<span>' + esc(l.tag) + '</span>' +
        '<span class="msg">' + esc(l.message) + '</span>' +
      '</div>';
    }).join('');
    logsEl.scrollTop = logsEl.scrollHeight;
  }

  window.addEventListener('message', (event) => {
    const msg = event.data;
    if (msg.type === 'init') {
      allLogs = msg.logs || [];
      if (msg.perf) updatePerf(msg.perf);
      render();
    } else if (msg.type === 'appendLogs') {
      allLogs.push(...(msg.entries || []));
      if (allLogs.length > 1500) allLogs = allLogs.slice(-1500);
      render();
    } else if (msg.type === 'perf' && msg.perf) {
      updatePerf(msg.perf);
    }
  });

  function updatePerf(p) {
    perfBar.textContent = 'RAM ' + p.usedMemoryMb + '/' + p.totalMemoryMb + 'MB • CPU ' +
      p.cpuLoadPercent.toFixed(1) + '% • Jank ' + p.droppedFramePercent.toFixed(1) + '%';
  }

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
