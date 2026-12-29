import * as vscode from 'vscode';
import { DeviceActionService } from './DeviceActionService';

function jsonResult(data: unknown): vscode.LanguageModelToolResult {
  return new vscode.LanguageModelToolResult([
    new vscode.LanguageModelTextPart(JSON.stringify(data, null, 2))
  ]);
}

function jsonWithOptionalImage(data: unknown, base64?: string): vscode.LanguageModelToolResult {
  const parts: unknown[] = [new vscode.LanguageModelTextPart(JSON.stringify(data, null, 2))];
  const lmDataPart = (vscode as unknown as {
    LanguageModelDataPart?: { image: (data: Uint8Array, mime: string) => unknown };
  }).LanguageModelDataPart;

  if (base64 && lmDataPart?.image) {
    parts.push(lmDataPart.image(Buffer.from(base64, 'base64'), 'image/jpeg'));
  }
  return new vscode.LanguageModelToolResult(parts as vscode.LanguageModelTextPart[]);
}

export class AgentToolManager implements vscode.Disposable {
  private readonly disposables: vscode.Disposable[] = [];

  constructor(private readonly actions: DeviceActionService) {}

  registerAll(): void {
    const lmAny = vscode.lm as unknown as {
      registerTool?: <T extends Record<string, unknown>>(
        name: string,
        tool: vscode.LanguageModelTool<T>
      ) => vscode.Disposable;
    };

    if (!lmAny || typeof lmAny.registerTool !== 'function') {
      return;
    }

    const reg = <T extends Record<string, unknown>>(
      name: string,
      handler: (input: T) => Promise<vscode.LanguageModelToolResult>
    ) => {
      try {
        const d = lmAny.registerTool!(name, {
          invoke: async (options) => handler((options.input ?? {}) as T)
        });
        this.disposables.push(d);
      } catch {
        // Ignore if host IDE does not support a specific tool registration API
      }
    };

    reg('droidbridge_list_devices', async () => jsonResult(await this.actions.listDevices()));
    reg<{ target: string }>('droidbridge_switch_device', async (input) =>
      jsonResult(await this.actions.switchDevice(input.target ?? ''))
    );

    reg('droidbridge_device_status', async () => jsonResult(await this.actions.getDeviceStatus()));

    reg<{ max_nodes?: number; include_all_windows?: boolean; include_non_interactive?: boolean }>(
      'droidbridge_inspect_ui',
      async (input) =>
        jsonResult(
          await this.actions.inspectUiTree(
            input.max_nodes ?? 180,
            input.include_all_windows ?? true,
            input.include_non_interactive ?? false
          )
        )
    );

    reg<{ include_all_windows?: boolean }>('droidbridge_audit_ui_layout', async (input) =>
      jsonResult(await this.actions.auditUiLayout(input.include_all_windows ?? true))
    );

    reg('droidbridge_get_app_state', async () => jsonResult(await this.actions.getAppState()));

    reg<{ since_seq?: number; category?: string; package_name?: string; limit?: number }>(
      'droidbridge_get_app_events',
      async (input) =>
        jsonResult(
          await this.actions.getAppEvents(
            input.since_seq ?? 0,
            input.category,
            input.package_name,
            input.limit ?? 50
          )
        )
    );

    reg<{
      category?: string;
      query?: string;
      package_name?: string;
      since_seq?: number;
      timeout_ms?: number;
    }>('droidbridge_wait_for_app_event', async (input) =>
      jsonResult(
        await this.actions.waitForAppEvent({
          category: input.category,
          query: input.query,
          packageName: input.package_name,
          sinceSeq: input.since_seq,
          timeoutMs: input.timeout_ms ?? 5000
        })
      )
    );

    reg<{ query?: string; view_id?: string; exact?: boolean; timeout_ms?: number }>(
      'droidbridge_tap_text',
      async (input) =>
        jsonResult(
          await this.actions.tapByText(
            input.query,
            input.view_id,
            input.exact ?? false,
            input.timeout_ms ?? 3500
          )
        )
    );

    reg<{
      node_id?: string;
      query?: string;
      view_id?: string;
      hint?: string;
      class_name?: string;
      exact?: boolean;
      nth?: number;
      timeout_ms?: number;
      include_diff?: boolean;
    }>('droidbridge_tap_node', async (input) =>
      jsonResult(
        await this.actions.tapNode({
          nodeId: input.node_id,
          query: input.query,
          viewId: input.view_id,
          hint: input.hint,
          className: input.class_name,
          exact: input.exact,
          nth: input.nth,
          timeoutMs: input.timeout_ms,
          includeDiff: input.include_diff
        })
      )
    );

    reg<{
      node_id?: string;
      query?: string;
      view_id?: string;
      exact?: boolean;
      nth?: number;
      timeout_ms?: number;
    }>('droidbridge_double_tap_element', async (input) =>
      jsonResult(
        await this.actions.doubleTapElement({
          nodeId: input.node_id,
          query: input.query,
          viewId: input.view_id,
          exact: input.exact,
          nth: input.nth,
          timeoutMs: input.timeout_ms
        })
      )
    );

    reg<{
      node_id?: string;
      query?: string;
      view_id?: string;
      exact?: boolean;
      nth?: number;
      duration_ms?: number;
      timeout_ms?: number;
    }>('droidbridge_long_press_element', async (input) =>
      jsonResult(
        await this.actions.longPressElement({
          nodeId: input.node_id,
          query: input.query,
          viewId: input.view_id,
          exact: input.exact,
          nth: input.nth,
          durationMs: input.duration_ms,
          timeoutMs: input.timeout_ms
        })
      )
    );

    reg<{
      from_node_id?: string;
      from_query?: string;
      to_node_id?: string;
      to_query?: string;
      x1?: number;
      y1?: number;
      x2?: number;
      y2?: number;
      duration_ms?: number;
      normalized?: boolean;
    }>('droidbridge_drag_and_drop', async (input) =>
      jsonResult(
        await this.actions.dragAndDrop({
          fromNodeId: input.from_node_id,
          fromQuery: input.from_query,
          toNodeId: input.to_node_id,
          toQuery: input.to_query,
          x1: input.x1,
          y1: input.y1,
          x2: input.x2,
          y2: input.y2,
          durationMs: input.duration_ms,
          normalized: input.normalized
        })
      )
    );

    reg<{
      node_id?: string;
      query?: string;
      view_id?: string;
      hint?: string;
      text: string;
      clear_first?: boolean;
      submit?: boolean;
      exact?: boolean;
      timeout_ms?: number;
    }>('droidbridge_type_into_field', async (input) =>
      jsonResult(
        await this.actions.typeIntoField({
          nodeId: input.node_id,
          query: input.query,
          viewId: input.view_id,
          hint: input.hint,
          text: input.text ?? '',
          clearFirst: input.clear_first,
          submit: input.submit,
          exact: input.exact,
          timeoutMs: input.timeout_ms
        })
      )
    );

    reg<{
      direction?: 'down' | 'up' | 'left' | 'right';
      node_id?: string;
      distance_ratio?: number;
      duration_ms?: number;
    }>('droidbridge_scroll_action', async (input) =>
      jsonResult(
        await this.actions.scrollAction({
          direction: input.direction,
          nodeId: input.node_id,
          distanceRatio: input.distance_ratio,
          durationMs: input.duration_ms
        })
      )
    );

    reg<{ query?: string; view_id?: string; exact?: boolean; timeout_ms?: number }>(
      'droidbridge_wait_for_element',
      async (input) =>
        jsonResult(
          await this.actions.waitForElement(
            input.query,
            input.view_id,
            input.exact ?? false,
            input.timeout_ms ?? 5000
          )
        )
    );

    reg<{ quiet_ms?: number; timeout_ms?: number }>('droidbridge_wait_for_idle', async (input) =>
      jsonResult(await this.actions.waitForIdle(input.quiet_ms ?? 450, input.timeout_ms ?? 5000))
    );

    reg<{ query?: string; view_id?: string; exact?: boolean; timeout_ms?: number }>(
      'droidbridge_wait_until_gone',
      async (input) =>
        jsonResult(
          await this.actions.waitUntilGone(
            input.query,
            input.view_id,
            input.exact ?? false,
            input.timeout_ms ?? 5000
          )
        )
    );

    reg<{ query?: string; view_id?: string; exact?: boolean; timeout_ms?: number }>(
      'droidbridge_assert_visible',
      async (input) =>
        jsonResult(
          await this.actions.assertVisible(
            input.query,
            input.view_id,
            input.exact ?? false,
            input.timeout_ms ?? 3000
          )
        )
    );

    reg<{
      node_id?: string;
      query?: string;
      view_id?: string;
      hint?: string;
      exact?: boolean;
      expected_visible?: boolean;
      expected_text?: string;
      expected_enabled?: boolean;
      expected_checked?: boolean;
      expected_selected?: boolean;
      expected_focused?: boolean;
      expected_error?: string;
      timeout_ms?: number;
    }>('droidbridge_assert_element_state', async (input) =>
      jsonResult(
        await this.actions.assertElementState({
          nodeId: input.node_id,
          query: input.query,
          viewId: input.view_id,
          hint: input.hint,
          exact: input.exact,
          expectedVisible: input.expected_visible,
          expectedText: input.expected_text,
          expectedEnabled: input.expected_enabled,
          expectedChecked: input.expected_checked,
          expectedSelected: input.expected_selected,
          expectedFocused: input.expected_focused,
          expectedError: input.expected_error,
          timeoutMs: input.timeout_ms
        })
      )
    );

    reg<{ query: string; direction?: 'down' | 'up' | 'left' | 'right'; max_swipes?: number }>(
      'droidbridge_scroll_to_text',
      async (input) =>
        jsonResult(
          await this.actions.scrollToText(
            input.query ?? '',
            input.direction ?? 'down',
            input.max_swipes ?? 6
          )
        )
    );

    reg<{ uri: string; package_name?: string }>('droidbridge_open_deep_link', async (input) =>
      jsonResult(await this.actions.openDeepLink(input.uri ?? '', input.package_name))
    );

    reg<{ action: string; package_name?: string; extras?: Record<string, unknown> }>(
      'droidbridge_send_app_broadcast',
      async (input) =>
        jsonResult(await this.actions.sendAppBroadcast(input.action ?? '', input.package_name, input.extras))
    );

    reg<{
      name: string;
      stop_on_failure?: boolean;
      default_timeout_ms?: number;
      capture_failure_bundle?: boolean;
      steps: Array<{
        label?: string;
        action: string;
        params?: Record<string, unknown>;
        continue_on_failure?: boolean;
      }>;
    }>('droidbridge_run_qa_scenario', async (input) => {
      const execOut = await this.actions.runQaScenario({
        name: input.name ?? 'QA Scenario',
        stop_on_failure: input.stop_on_failure,
        default_timeout_ms: input.default_timeout_ms,
        capture_failure_bundle: input.capture_failure_bundle,
        steps: Array.isArray(input.steps) ? input.steps : []
      });
      return jsonWithOptionalImage(execOut.report, execOut.failureScreenshotBase64);
    });

    reg<{ action: 'get' | 'set'; text?: string }>('droidbridge_clipboard', async (input) =>
      jsonResult(await this.actions.clipboard(input.action === 'set' ? 'set' : 'get', input.text))
    );

    reg<{ label?: string; log_limit?: number }>('droidbridge_debug_bundle', async (input) => {
      const bundle = await this.actions.captureDebugBundle(input.label ?? 'debug', input.log_limit ?? 80);
      return jsonWithOptionalImage(bundle.summary, bundle.screenshotBase64);
    });

    reg<{
      gradle_task?: string;
      apk_path?: string;
      package_name?: string;
      expect_text?: string;
      wait_sec?: number;
    }>('droidbridge_build_and_smoke_test', async (input) => {
      const res = await this.actions.buildAndSmokeTest({
        gradleTask: input.gradle_task,
        apkPath: input.apk_path,
        packageName: input.package_name,
        expectText: input.expect_text,
        waitSec: input.wait_sec
      });
      return jsonWithOptionalImage(res.report, res.screenshotBase64);
    });

    reg<{ x: number; y: number; normalized?: boolean }>('droidbridge_tap', async (input) =>
      jsonResult(await this.actions.tap(input.x, input.y, input.normalized ?? true, true))
    );

    reg<{ x1: number; y1: number; x2: number; y2: number; duration_ms?: number; normalized?: boolean }>(
      'droidbridge_swipe',
      async (input) =>
        jsonResult(
          await this.actions.swipe(
            input.x1,
            input.y1,
            input.x2,
            input.y2,
            input.duration_ms ?? 280,
            input.normalized ?? true,
            true
          )
        )
    );

    reg<{ x: number; y: number; duration_ms?: number; normalized?: boolean }>(
      'droidbridge_long_press',
      async (input) =>
        jsonResult(
          await this.actions.longPress(
            input.x,
            input.y,
            input.duration_ms ?? 600,
            input.normalized ?? true,
            true
          )
        )
    );

    reg<{ text: string }>('droidbridge_type_text', async (input) =>
      jsonResult(await this.actions.typeText(input.text ?? '', true))
    );

    reg<{ key: string }>('droidbridge_press_key', async (input) =>
      jsonResult(await this.actions.pressKey(input.key ?? 'BACK', true))
    );

    reg<{ label?: string }>('droidbridge_screenshot', async (input) => {
      const shot = await this.actions.captureScreenshot(input.label);
      return jsonWithOptionalImage(
        { ok: shot.ok, filePath: shot.filePath, error: shot.error },
        shot.ok ? shot.base64 : undefined
      );
    });

    reg<{ action: 'start' | 'stop'; duration_sec?: number }>('droidbridge_record_screen', async (input) =>
      jsonResult(await this.actions.recordScreen(input.action ?? 'start', input.duration_sec ?? 20))
    );

    reg<{ channel?: string; level?: string; tag?: string; limit?: number }>(
      'droidbridge_query_logs',
      async (input) =>
        jsonResult(await this.actions.queryLogs(input.channel, input.level, input.tag, input.limit ?? 100))
    );

    reg('droidbridge_get_crashes', async () => jsonResult(await this.actions.getRecentCrashes()));
    reg('droidbridge_get_perf', async () => jsonResult(await this.actions.getPerfMetrics()));

    reg<{ message: string; level?: string; tag?: string }>('droidbridge_agent_log', async (input) =>
      jsonResult(await this.actions.logAgentStep(input.message, input.level ?? 'I', input.tag ?? 'VSCodeAgent'))
    );

    reg<{ package_name: string }>('droidbridge_launch_app', async (input) =>
      jsonResult(await this.actions.launchApp(input.package_name))
    );

    reg<{ package_name: string }>('droidbridge_stop_app', async (input) =>
      jsonResult(await this.actions.stopApp(input.package_name))
    );

    reg<{ apk_path: string; package_name?: string; auto_launch?: boolean }>(
      'droidbridge_install_apk',
      async (input) =>
        jsonResult(await this.actions.installApk(input.apk_path, input.package_name, input.auto_launch ?? true))
    );

    reg<Record<string, unknown>>('droidbridge_render_stage_ui', async (input) =>
      jsonResult(await this.actions.renderStageUi(input))
    );

    reg<{ framework: string; dev_server_url?: string }>('droidbridge_hot_reload', async (input) =>
      jsonResult(await this.actions.hotReload(input.framework ?? 'react_native', input.dev_server_url))
    );
  }

  dispose(): void {
    while (this.disposables.length > 0) {
      this.disposables.pop()?.dispose();
    }
  }
}
