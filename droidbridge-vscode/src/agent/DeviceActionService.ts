import { exec } from 'node:child_process';
import * as fs from 'node:fs/promises';
import * as os from 'node:os';
import * as path from 'node:path';
import { promisify } from 'node:util';
import * as vscode from 'vscode';
import { AdbManager } from '../adb/AdbManager';
import { BridgeClient } from '../bridge/BridgeClient';
import {
  AgentActivityItem,
  AgentReticleEvent,
  DeviceOrientationMode,
  QaScenarioReport,
  QaScenarioRequest
} from '../types';
import { executeQaScenario } from './QaScenarioRunner';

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

  async inspectUiTree(
    maxNodes = 180,
    includeAllWindows = true,
    includeNonInteractive = false
  ): Promise<Record<string, unknown>> {
    return this.runTracked('inspect_ui', 'Inspected multi-window Accessibility UI tree', async () => {
      const res = await this.bridge.sendCommand('inspect_ui_tree', {
        max_nodes: maxNodes,
        include_all_windows: includeAllWindows,
        include_non_interactive: includeNonInteractive
      });
      return {
        result: res,
        doneSummary: `Captured ${res.node_count ?? 0} nodes across ${res.window_count ?? 1} win (${res.package_name ?? 'unknown'})`
      };
    });
  }

  async auditUiLayout(includeAllWindows = true): Promise<Record<string, unknown>> {
    return this.runTracked('audit_ui_layout', 'Auditing UI placements & layout health', async () => {
      const res = await this.bridge.sendCommand('audit_ui_layout', {
        include_all_windows: includeAllWindows
      });
      return {
        result: res,
        doneSummary: `Layout score ${res.score ?? '?'}/100 • ${res.issue_count ?? 0} issue(s)`
      };
    });
  }

  async getAppState(): Promise<Record<string, unknown>> {
    return this.runTracked('get_app_state', 'Checked foreground app & window state', async () => {
      const res = await this.bridge.sendCommand('get_app_state', {});
      const pkg = String(res.package_name ?? 'unknown');
      const ime = res.ime_visible ? ' • IME open' : '';
      return {
        result: res,
        doneSummary: `${pkg} (${res.window_count ?? 0} win${ime})`
      };
    });
  }

  async getAppEvents(
    sinceSeq = 0,
    category?: string,
    packageName?: string,
    limit = 50
  ): Promise<Record<string, unknown>> {
    return this.runTracked('get_app_events', 'Fetched live app behavior events', async () => {
      const res = await this.bridge.sendCommand('get_app_events', {
        since_seq: sinceSeq,
        category: category ?? '',
        package_name: packageName ?? '',
        limit
      });
      return {
        result: res,
        doneSummary: `${res.count ?? 0} app events (latest seq #${res.latest_seq ?? 0})`
      };
    });
  }

  async waitForAppEvent(options: {
    category?: string;
    query?: string;
    packageName?: string;
    sinceSeq?: number;
    timeoutMs?: number;
  }): Promise<Record<string, unknown>> {
    const timeoutMs = options.timeoutMs ?? 5000;
    const desc = options.category || options.query || 'any event';
    return this.runTracked('wait_for_app_event', `Wait for app event (${desc})`, async () => {
      const payload: Record<string, unknown> = {
        category: options.category ?? '',
        query: options.query ?? '',
        package_name: options.packageName ?? '',
        timeout_ms: timeoutMs
      };
      if (options.sinceSeq !== undefined) {
        payload.since_seq = options.sinceSeq;
      }
      const res = await this.bridge.sendCommand('wait_for_app_event', payload, timeoutMs + 5000);
      return {
        result: res,
        doneSummary: res.matched
          ? `Matched app event (${desc}) in ${res.elapsed_ms ?? 0}ms`
          : `Timed out waiting for event (${desc})`
      };
    });
  }

  async tapNode(options: {
    nodeId?: string;
    query?: string;
    viewId?: string;
    hint?: string;
    className?: string;
    exact?: boolean;
    nth?: number;
    timeoutMs?: number;
    includeDiff?: boolean;
  }): Promise<Record<string, unknown>> {
    const label = options.nodeId || options.query || options.viewId || options.hint || 'node';
    const timeoutMs = options.timeoutMs ?? 3500;
    return this.runTracked('tap_node', `Tap ${label}`, async () => {
      const res = await this.bridge.sendCommand(
        'tap_node',
        {
          node_id: options.nodeId ?? '',
          query: options.query ?? '',
          view_id: options.viewId ?? '',
          hint: options.hint ?? '',
          class_name: options.className ?? '',
          exact: options.exact ?? false,
          nth: options.nth ?? 0,
          timeout_ms: timeoutMs,
          include_diff: options.includeDiff ?? true
        },
        timeoutMs + 5000
      );
      if (res.ok && typeof res.x === 'number' && typeof res.y === 'number') {
        this._onReticle.fire({
          kind: 'tap',
          x: res.x,
          y: res.y,
          label: `Tap ${label}`,
          timestamp: Date.now()
        });
      }
      return {
        result: res,
        doneSummary: res.ok ? `Tapped ${label}` : String(res.error ?? `Tap ${label} failed`)
      };
    });
  }

  async doubleTapElement(options: {
    nodeId?: string;
    query?: string;
    viewId?: string;
    exact?: boolean;
    nth?: number;
    timeoutMs?: number;
    includeDiff?: boolean;
  }): Promise<Record<string, unknown>> {
    const label = options.nodeId || options.query || options.viewId || 'element';
    const timeoutMs = options.timeoutMs ?? 3500;
    return this.runTracked('double_tap_element', `Double-tap ${label}`, async () => {
      const res = await this.bridge.sendCommand(
        'double_tap_element',
        {
          node_id: options.nodeId ?? '',
          query: options.query ?? '',
          view_id: options.viewId ?? '',
          exact: options.exact ?? false,
          nth: options.nth ?? 0,
          timeout_ms: timeoutMs,
          include_diff: options.includeDiff ?? true
        },
        timeoutMs + 5000
      );
      return { result: res, doneSummary: res.ok ? `Double-tapped ${label}` : String(res.error ?? 'Double-tap failed') };
    });
  }

  async longPressElement(options: {
    nodeId?: string;
    query?: string;
    viewId?: string;
    exact?: boolean;
    nth?: number;
    durationMs?: number;
    timeoutMs?: number;
    includeDiff?: boolean;
  }): Promise<Record<string, unknown>> {
    const label = options.nodeId || options.query || options.viewId || 'element';
    const timeoutMs = options.timeoutMs ?? 3500;
    return this.runTracked('long_press_element', `Long-press ${label}`, async () => {
      const res = await this.bridge.sendCommand(
        'long_press_element',
        {
          node_id: options.nodeId ?? '',
          query: options.query ?? '',
          view_id: options.viewId ?? '',
          exact: options.exact ?? false,
          nth: options.nth ?? 0,
          duration_ms: options.durationMs ?? 700,
          timeout_ms: timeoutMs,
          include_diff: options.includeDiff ?? true
        },
        timeoutMs + 5000
      );
      return { result: res, doneSummary: res.ok ? `Long-pressed ${label}` : String(res.error ?? 'Long-press failed') };
    });
  }

  async dragAndDrop(options: {
    fromNodeId?: string;
    fromQuery?: string;
    toNodeId?: string;
    toQuery?: string;
    x1?: number;
    y1?: number;
    x2?: number;
    y2?: number;
    durationMs?: number;
    normalized?: boolean;
    includeDiff?: boolean;
  }): Promise<Record<string, unknown>> {
    return this.runTracked('drag_and_drop', 'Drag and drop gesture', async () => {
      const payload: Record<string, unknown> = {
        from_node_id: options.fromNodeId ?? '',
        from_query: options.fromQuery ?? '',
        to_node_id: options.toNodeId ?? '',
        to_query: options.toQuery ?? '',
        duration_ms: options.durationMs ?? 550,
        normalized: options.normalized ?? true,
        include_diff: options.includeDiff ?? true
      };
      if (options.x1 !== undefined) payload.x1 = options.x1;
      if (options.y1 !== undefined) payload.y1 = options.y1;
      if (options.x2 !== undefined) payload.x2 = options.x2;
      if (options.y2 !== undefined) payload.y2 = options.y2;
      const res = await this.bridge.sendCommand('drag_and_drop', payload);
      return { result: res, doneSummary: res.ok ? 'Drag and drop completed' : String(res.error ?? 'Drag failed') };
    });
  }

  async typeIntoField(options: {
    nodeId?: string;
    query?: string;
    viewId?: string;
    hint?: string;
    text: string;
    clearFirst?: boolean;
    submit?: boolean;
    exact?: boolean;
    timeoutMs?: number;
    includeDiff?: boolean;
  }): Promise<Record<string, unknown>> {
    const label = options.nodeId || options.hint || options.query || options.viewId || 'field';
    const timeoutMs = options.timeoutMs ?? 3500;
    return this.runTracked('type_into_field', `Type into "${label}"`, async () => {
      const res = await this.bridge.sendCommand(
        'type_into_field',
        {
          node_id: options.nodeId ?? '',
          query: options.query ?? '',
          view_id: options.viewId ?? '',
          hint: options.hint ?? '',
          text: options.text,
          clear_first: options.clearFirst ?? true,
          submit: options.submit ?? false,
          exact: options.exact ?? false,
          timeout_ms: timeoutMs,
          include_diff: options.includeDiff ?? true
        },
        timeoutMs + 5000
      );
      this._onReticle.fire({
        kind: 'text',
        label: `Type into ${label}`,
        timestamp: Date.now()
      });
      return {
        result: res,
        doneSummary: res.ok ? `Typed ${options.text.length} chars into "${label}"` : String(res.error ?? 'Type failed')
      };
    });
  }

  async scrollAction(options: {
    direction?: 'down' | 'up' | 'left' | 'right';
    nodeId?: string;
    distanceRatio?: number;
    durationMs?: number;
    includeDiff?: boolean;
  }): Promise<Record<string, unknown>> {
    const direction = options.direction ?? 'down';
    return this.runTracked('scroll_action', `Scroll ${direction}`, async () => {
      const res = await this.bridge.sendCommand('scroll_action', {
        direction,
        node_id: options.nodeId ?? '',
        distance_ratio: options.distanceRatio ?? 0.52,
        duration_ms: options.durationMs ?? 320,
        include_diff: options.includeDiff ?? true
      });
      return {
        result: res,
        doneSummary: res.reached_end
          ? `Scrolled ${direction} (reached end)`
          : `Scrolled ${direction} (+${res.newly_visible_count ?? 0} new items)`
      };
    });
  }

  async waitForIdle(quietMs = 450, timeoutMs = 5000): Promise<Record<string, unknown>> {
    return this.runTracked('wait_for_idle', `Wait for UI idle (${quietMs}ms)`, async () => {
      const res = await this.bridge.sendCommand(
        'wait_for_idle',
        { quiet_ms: quietMs, timeout_ms: timeoutMs },
        timeoutMs + 5000
      );
      return {
        result: res,
        doneSummary: res.idle ? `UI settled in ${res.elapsed_ms ?? 0}ms` : 'UI idle wait timed out'
      };
    });
  }

  async waitUntilGone(
    query?: string,
    viewId?: string,
    exact = false,
    timeoutMs = 5000
  ): Promise<Record<string, unknown>> {
    const label = query || viewId || 'element';
    return this.runTracked('wait_until_gone', `Wait until "${label}" gone`, async () => {
      const res = await this.bridge.sendCommand(
        'wait_until_gone',
        { query: query ?? '', view_id: viewId ?? '', exact, timeout_ms: timeoutMs },
        timeoutMs + 5000
      );
      return {
        result: res,
        doneSummary: res.gone ? `"${label}" disappeared in ${res.elapsed_ms ?? 0}ms` : `"${label}" still visible`
      };
    });
  }

  async assertElementState(options: {
    nodeId?: string;
    query?: string;
    viewId?: string;
    hint?: string;
    exact?: boolean;
    expectedVisible?: boolean;
    expectedText?: string;
    expectedEnabled?: boolean;
    expectedChecked?: boolean;
    expectedSelected?: boolean;
    expectedFocused?: boolean;
    expectedError?: string;
    timeoutMs?: number;
  }): Promise<Record<string, unknown>> {
    const label = options.nodeId || options.query || options.viewId || options.hint || 'element';
    const timeoutMs = options.timeoutMs ?? 3500;
    return this.runTracked('assert_element_state', `Assert state of "${label}"`, async () => {
      const payload: Record<string, unknown> = {
        node_id: options.nodeId ?? '',
        query: options.query ?? '',
        view_id: options.viewId ?? '',
        hint: options.hint ?? '',
        exact: options.exact ?? false,
        expected_visible: options.expectedVisible ?? true,
        timeout_ms: timeoutMs
      };
      if (options.expectedText !== undefined) payload.expected_text = options.expectedText;
      if (options.expectedEnabled !== undefined) payload.expected_enabled = options.expectedEnabled;
      if (options.expectedChecked !== undefined) payload.expected_checked = options.expectedChecked;
      if (options.expectedSelected !== undefined) payload.expected_selected = options.expectedSelected;
      if (options.expectedFocused !== undefined) payload.expected_focused = options.expectedFocused;
      if (options.expectedError !== undefined) payload.expected_error = options.expectedError;

      const res = await this.bridge.sendCommand('assert_element_state', payload, timeoutMs + 5000);
      return {
        result: res,
        doneSummary: res.passed ? `PASS: state of "${label}" verified` : `FAIL: ${String(res.error ?? label)}`
      };
    });
  }

  async openDeepLink(uri: string, packageName?: string): Promise<Record<string, unknown>> {
    return this.runTracked('open_deep_link', `Open deep link ${uri}`, async () => {
      const res = await this.bridge.sendCommand('open_deep_link', {
        uri,
        package_name: packageName ?? ''
      });
      return {
        result: res,
        doneSummary: res.ok ? `Opened ${uri}` : String(res.error ?? `Failed to open ${uri}`)
      };
    });
  }

  async sendAppBroadcast(
    action: string,
    packageName?: string,
    extras?: Record<string, unknown>
  ): Promise<Record<string, unknown>> {
    return this.runTracked('send_app_broadcast', `Broadcast ${action}`, async () => {
      const res = await this.bridge.sendCommand('send_app_broadcast', {
        action,
        package_name: packageName ?? '',
        extras: extras ?? {}
      });
      return {
        result: res,
        doneSummary: res.ok ? `Sent broadcast ${action}` : String(res.error ?? 'Broadcast failed')
      };
    });
  }

  async runQaScenario(request: QaScenarioRequest): Promise<{
    report: QaScenarioReport;
    failureScreenshotBase64?: string;
  }> {
    const scenarioTitle = request.name || 'QA Scenario';
    return this.runTracked<{
      report: QaScenarioReport;
      failureScreenshotBase64?: string;
    }>('run_qa_scenario', `Running QA scenario "${scenarioTitle}" (${request.steps.length} steps)`, async () => {
      const deviceName = this.bridge.connection?.name ?? 'Android Device';
      const execOut = await executeQaScenario(this, deviceName, request, (stepIdx, total, label) => {
        this.recordActivity('run_qa_scenario', `[${stepIdx}/${total}] ${scenarioTitle}: ${label}`, 'running');
      });
      const r = execOut.report;
      return {
        result: execOut,
        doneSummary: r.passed
          ? `QA PASS: ${r.scenario_name} (${r.passed_steps}/${r.total_steps} in ${r.duration_ms}ms)`
          : `QA FAIL: ${r.scenario_name} (${r.passed_steps}/${r.total_steps} passed, ${r.failed_steps} failed)`,
        artifactPath: r.report_path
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
