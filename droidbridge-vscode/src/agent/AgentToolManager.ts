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

    reg<{ max_nodes?: number }>('droidbridge_inspect_ui', async (input) =>
      jsonResult(await this.actions.inspectUiTree(input.max_nodes ?? 140))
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
