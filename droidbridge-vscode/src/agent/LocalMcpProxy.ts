import * as http from 'node:http';
import * as vscode from 'vscode';
import { BridgeClient } from '../bridge/BridgeClient';
import { DeviceActionService } from './DeviceActionService';

export class LocalMcpProxy implements vscode.Disposable {
  private server: http.Server | undefined;
  private boundPort = 8776;
  private providerDisposable: vscode.Disposable | undefined;
  private appEventSub: vscode.Disposable | undefined;
  private readonly sseClients = new Set<http.ServerResponse>();

  constructor(
    private readonly actions: DeviceActionService,
    private readonly bridge: BridgeClient
  ) {}

  get endpointUrl(): string {
    return `http://127.0.0.1:${this.boundPort}/mcp`;
  }

  async start(port: number): Promise<number> {
    this.stop();
    this.boundPort = port;

    return new Promise((resolve) => {
      const server = http.createServer((req, res) => {
        res.setHeader('Access-Control-Allow-Origin', '*');
        res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Authorization');
        res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');

        if (req.method === 'OPTIONS') {
          res.writeHead(204);
          res.end();
          return;
        }

        if (req.method === 'GET' && req.url === '/health') {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ok: true,
              service: 'droidbridge-vscode-mcp-proxy',
              deviceConnected: this.bridge.isConnected,
              device: this.bridge.connection?.name ?? null,
              sseClients: this.sseClients.size,
              bufferedEvents: this.bridge.appEvents.length
            })
          );
          return;
        }

        if (req.method === 'GET' && req.url === '/mcp/sse') {
          res.writeHead(200, {
            'Content-Type': 'text/event-stream',
            'Cache-Control': 'no-cache',
            Connection: 'keep-alive',
            'Access-Control-Allow-Origin': '*'
          });
          res.write(`event: endpoint\ndata: /mcp\n\n`);
          this.sseClients.add(res);
          req.on('close', () => {
            this.sseClients.delete(res);
          });
          return;
        }

        if (req.method === 'GET' && req.url?.startsWith('/api/events')) {
          const parsedUrl = new URL(req.url, `http://127.0.0.1:${this.boundPort}`);
          const sinceSeq = Number(parsedUrl.searchParams.get('since_seq') ?? '0') || 0;
          const category = parsedUrl.searchParams.get('category') ?? '';
          const filtered = this.bridge.appEvents.filter(
            (e) => e.seq > sinceSeq && (!category || e.category.toLowerCase() === category.toLowerCase())
          );
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ok: true,
              count: filtered.length,
              latest_seq: this.bridge.appEvents[this.bridge.appEvents.length - 1]?.seq ?? 0,
              events: filtered
            })
          );
          return;
        }

        if (req.method === 'POST' && req.url === '/mcp') {
          const chunks: Buffer[] = [];
          req.on('data', (c: Buffer) => chunks.push(c));
          req.on('end', async () => {
            try {
              const raw = Buffer.concat(chunks).toString('utf8');
              const resp = await this.handleJsonRpc(raw);
              res.writeHead(200, { 'Content-Type': 'application/json' });
              res.end(resp);
            } catch (err) {
              res.writeHead(500, { 'Content-Type': 'application/json' });
              res.end(
                JSON.stringify({
                  jsonrpc: '2.0',
                  id: null,
                  error: { code: -32000, message: err instanceof Error ? err.message : String(err) }
                })
              );
            }
          });
          return;
        }

        res.writeHead(404, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: 'Not found' }));
      });

      server.on('error', () => {
        server.listen(0, '127.0.0.1', () => {
          const addr = server.address();
          if (addr && typeof addr === 'object') {
            this.boundPort = addr.port;
          }
          this.registerVsCodeMcpProvider();
          resolve(this.boundPort);
        });
      });

      server.listen(port, '127.0.0.1', () => {
        const addr = server.address();
        if (addr && typeof addr === 'object') {
          this.boundPort = addr.port;
        }
        this.registerVsCodeMcpProvider();
        resolve(this.boundPort);
      });

      this.server = server;
      this.appEventSub = this.bridge.onAppEvent((evt) => {
        const payload = JSON.stringify({
          jsonrpc: '2.0',
          method: 'notifications/droidbridge/app_event',
          params: evt
        });
        for (const client of this.sseClients) {
          try {
            client.write(`event: app_event\ndata: ${payload}\n\n`);
          } catch {
            this.sseClients.delete(client);
          }
        }
      });
    });
  }

  private registerVsCodeMcpProvider(): void {
    this.providerDisposable?.dispose();
    const lmAny = vscode.lm as unknown as {
      registerMcpServerDefinitionProvider?: (
        id: string,
        provider: {
          provideMcpServerDefinitions: () => unknown[];
          resolveMcpServerDefinition?: (server: unknown) => unknown;
        }
      ) => vscode.Disposable;
    };
    const McpHttpDef = (vscode as unknown as {
      McpHttpServerDefinition?: new (label: string, uri: vscode.Uri, headers?: Record<string, string>) => unknown;
    }).McpHttpServerDefinition;

    if (lmAny?.registerMcpServerDefinitionProvider && McpHttpDef) {
      try {
        this.providerDisposable = lmAny.registerMcpServerDefinitionProvider('droidbridge.mcp', {
          provideMcpServerDefinitions: () => [
            new McpHttpDef('DroidBridge Mobile Bridge', vscode.Uri.parse(this.endpointUrl))
          ],
          resolveMcpServerDefinition: (srv) => srv
        });
      } catch {
        // Host IDE may not enable MCP definition provider API
      }
    }
  }

  private async handleJsonRpc(raw: string): Promise<string> {
    let req: { id?: unknown; method?: string; params?: Record<string, unknown> };
    try {
      req = JSON.parse(raw) as typeof req;
    } catch {
      return JSON.stringify({ jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } });
    }

    const id = req.id ?? null;
    const method = req.method ?? '';
    const params = req.params ?? {};

    if (method === 'initialize') {
      return JSON.stringify({
        jsonrpc: '2.0',
        id,
        result: {
          protocolVersion: '2024-11-05',
          capabilities: { tools: { listChanged: true }, resources: { listChanged: true } },
          serverInfo: { name: 'DroidBridge VS Code MCP Proxy', version: '1.1.0' }
        }
      });
    }

    if (method === 'notifications/initialized' || method === 'ping') {
      return JSON.stringify({ jsonrpc: '2.0', id, result: {} });
    }

    if (method === 'tools/list') {
      return JSON.stringify({ jsonrpc: '2.0', id, result: { tools: this.getToolsCatalog() } });
    }

    if (method === 'tools/call') {
      const name = String(params.name ?? '');
      const args = (params.arguments ?? {}) as Record<string, unknown>;
      return this.executeToolCall(id, name, args);
    }

    return this.bridge.forwardMcpJsonRpc(raw);
  }

  private async executeToolCall(
    id: unknown,
    name: string,
    args: Record<string, unknown>
  ): Promise<string> {
    if (name === 'droidbridge_list_devices') {
      const res = await this.actions.listDevices();
      return JSON.stringify({
        jsonrpc: '2.0',
        id,
        result: { content: [{ type: 'text', text: JSON.stringify(res, null, 2) }], isError: false }
      });
    }
    if (name === 'droidbridge_switch_device') {
      const res = await this.actions.switchDevice(String(args.target ?? ''));
      return JSON.stringify({
        jsonrpc: '2.0',
        id,
        result: { content: [{ type: 'text', text: JSON.stringify(res, null, 2) }], isError: res.ok === false }
      });
    }

    if (!this.bridge.isConnected) {
      return JSON.stringify({
        jsonrpc: '2.0',
        id,
        result: {
          content: [{ type: 'text', text: 'No Android device is currently connected to DroidBridge in VS Code.' }],
          isError: true
        }
      });
    }

    try {
      if (name === 'droidbridge_screenshot' || name === 'antigravity_screenshot') {
        const shot = await this.actions.captureScreenshot(
          typeof args.label === 'string' ? args.label : undefined
        );
        const content: Array<Record<string, unknown>> = [];
        if (shot.ok && shot.base64) {
          content.push({ type: 'image', data: shot.base64, mimeType: 'image/jpeg' });
        }
        content.push({
          type: 'text',
          text: JSON.stringify({ ok: shot.ok, filePath: shot.filePath, error: shot.error }, null, 2)
        });
        return JSON.stringify({ jsonrpc: '2.0', id, result: { content, isError: !shot.ok } });
      }

      if (name === 'droidbridge_debug_bundle') {
        const bundle = await this.actions.captureDebugBundle(
          typeof args.label === 'string' ? args.label : 'debug',
          typeof args.log_limit === 'number' ? args.log_limit : 80
        );
        const content: Array<Record<string, unknown>> = [];
        if (bundle.screenshotBase64) {
          content.push({ type: 'image', data: bundle.screenshotBase64, mimeType: 'image/jpeg' });
        }
        content.push({ type: 'text', text: JSON.stringify(bundle.summary, null, 2) });
        return JSON.stringify({ jsonrpc: '2.0', id, result: { content, isError: false } });
      }

      if (name === 'droidbridge_build_and_smoke_test') {
        const res = await this.actions.buildAndSmokeTest({
          gradleTask: typeof args.gradle_task === 'string' ? args.gradle_task : undefined,
          apkPath: typeof args.apk_path === 'string' ? args.apk_path : undefined,
          packageName: typeof args.package_name === 'string' ? args.package_name : undefined,
          expectText: typeof args.expect_text === 'string' ? args.expect_text : undefined,
          waitSec: typeof args.wait_sec === 'number' ? args.wait_sec : undefined
        });
        const content: Array<Record<string, unknown>> = [];
        if (res.screenshotBase64) {
          content.push({ type: 'image', data: res.screenshotBase64, mimeType: 'image/jpeg' });
        }
        content.push({ type: 'text', text: JSON.stringify(res.report, null, 2) });
        return JSON.stringify({ jsonrpc: '2.0', id, result: { content, isError: !res.passed } });
      }

      if (name === 'droidbridge_run_qa_scenario') {
        const execOut = await this.actions.runQaScenario({
          name: String(args.name ?? 'QA Scenario'),
          stop_on_failure: typeof args.stop_on_failure === 'boolean' ? args.stop_on_failure : true,
          default_timeout_ms: typeof args.default_timeout_ms === 'number' ? args.default_timeout_ms : 5000,
          capture_failure_bundle:
            typeof args.capture_failure_bundle === 'boolean' ? args.capture_failure_bundle : true,
          steps: Array.isArray(args.steps)
            ? (args.steps as Array<{
                label?: string;
                action: string;
                params?: Record<string, unknown>;
                continue_on_failure?: boolean;
              }>)
            : []
        });
        const content: Array<Record<string, unknown>> = [];
        if (execOut.failureScreenshotBase64) {
          content.push({ type: 'image', data: execOut.failureScreenshotBase64, mimeType: 'image/jpeg' });
        }
        content.push({ type: 'text', text: JSON.stringify(execOut.report, null, 2) });
        return JSON.stringify({ jsonrpc: '2.0', id, result: { content, isError: !execOut.report.passed } });
      }

      if (name === 'droidbridge_record_screen' || name === 'antigravity_record_screen') {
        const res = await this.actions.recordScreen(
          args.action === 'stop' ? 'stop' : 'start',
          typeof args.duration_sec === 'number' ? args.duration_sec : 20
        );
        return JSON.stringify({
          jsonrpc: '2.0',
          id,
          result: { content: [{ type: 'text', text: JSON.stringify(res, null, 2) }], isError: res.ok === false }
        });
      }

      const mapped = await this.dispatchNamedTool(name, args);
      if (mapped !== undefined) {
        return JSON.stringify({
          jsonrpc: '2.0',
          id,
          result: {
            content: [{ type: 'text', text: JSON.stringify(mapped, null, 2) }],
            isError: mapped.ok === false
          }
        });
      }

      return await this.bridge.forwardMcpJsonRpc(
        JSON.stringify({ jsonrpc: '2.0', id, method: 'tools/call', params: { name, arguments: args } })
      );
    } catch (err) {
      return JSON.stringify({
        jsonrpc: '2.0',
        id,
        result: {
          content: [{ type: 'text', text: err instanceof Error ? err.message : String(err) }],
          isError: true
        }
      });
    }
  }

  private async dispatchNamedTool(
    name: string,
    args: Record<string, unknown>
  ): Promise<Record<string, unknown> | undefined> {
    switch (name) {
      case 'droidbridge_device_status':
        return this.actions.getDeviceStatus();
      case 'droidbridge_inspect_ui':
        return this.actions.inspectUiTree(
          Number(args.max_nodes ?? 180),
          args.include_all_windows !== false,
          Boolean(args.include_non_interactive)
        );
      case 'droidbridge_audit_ui_layout':
        return this.actions.auditUiLayout(args.include_all_windows !== false);
      case 'droidbridge_get_app_state':
        return this.actions.getAppState();
      case 'droidbridge_get_app_events':
        return this.actions.getAppEvents(
          Number(args.since_seq ?? 0),
          typeof args.category === 'string' ? args.category : undefined,
          typeof args.package_name === 'string' ? args.package_name : undefined,
          Number(args.limit ?? 50)
        );
      case 'droidbridge_wait_for_app_event':
        return this.actions.waitForAppEvent({
          category: typeof args.category === 'string' ? args.category : undefined,
          query: typeof args.query === 'string' ? args.query : undefined,
          packageName: typeof args.package_name === 'string' ? args.package_name : undefined,
          sinceSeq: typeof args.since_seq === 'number' ? args.since_seq : undefined,
          timeoutMs: Number(args.timeout_ms ?? 5000)
        });
      case 'droidbridge_tap_text':
        return this.actions.tapByText(
          typeof args.query === 'string' ? args.query : undefined,
          typeof args.view_id === 'string' ? args.view_id : undefined,
          Boolean(args.exact),
          Number(args.timeout_ms ?? 3500)
        );
      case 'droidbridge_tap_node':
        return this.actions.tapNode({
          nodeId: typeof args.node_id === 'string' ? args.node_id : undefined,
          query: typeof args.query === 'string' ? args.query : undefined,
          viewId: typeof args.view_id === 'string' ? args.view_id : undefined,
          hint: typeof args.hint === 'string' ? args.hint : undefined,
          className: typeof args.class_name === 'string' ? args.class_name : undefined,
          exact: Boolean(args.exact),
          nth: Number(args.nth ?? 0),
          timeoutMs: Number(args.timeout_ms ?? 3500),
          includeDiff: args.include_diff !== false
        });
      case 'droidbridge_double_tap_element':
        return this.actions.doubleTapElement({
          nodeId: typeof args.node_id === 'string' ? args.node_id : undefined,
          query: typeof args.query === 'string' ? args.query : undefined,
          viewId: typeof args.view_id === 'string' ? args.view_id : undefined,
          exact: Boolean(args.exact),
          nth: Number(args.nth ?? 0),
          timeoutMs: Number(args.timeout_ms ?? 3500)
        });
      case 'droidbridge_long_press_element':
        return this.actions.longPressElement({
          nodeId: typeof args.node_id === 'string' ? args.node_id : undefined,
          query: typeof args.query === 'string' ? args.query : undefined,
          viewId: typeof args.view_id === 'string' ? args.view_id : undefined,
          exact: Boolean(args.exact),
          nth: Number(args.nth ?? 0),
          durationMs: Number(args.duration_ms ?? 700),
          timeoutMs: Number(args.timeout_ms ?? 3500)
        });
      case 'droidbridge_drag_and_drop':
        return this.actions.dragAndDrop({
          fromNodeId: typeof args.from_node_id === 'string' ? args.from_node_id : undefined,
          fromQuery: typeof args.from_query === 'string' ? args.from_query : undefined,
          toNodeId: typeof args.to_node_id === 'string' ? args.to_node_id : undefined,
          toQuery: typeof args.to_query === 'string' ? args.to_query : undefined,
          x1: typeof args.x1 === 'number' ? args.x1 : undefined,
          y1: typeof args.y1 === 'number' ? args.y1 : undefined,
          x2: typeof args.x2 === 'number' ? args.x2 : undefined,
          y2: typeof args.y2 === 'number' ? args.y2 : undefined,
          durationMs: Number(args.duration_ms ?? 550),
          normalized: args.normalized !== false
        });
      case 'droidbridge_type_into_field':
        return this.actions.typeIntoField({
          nodeId: typeof args.node_id === 'string' ? args.node_id : undefined,
          query: typeof args.query === 'string' ? args.query : undefined,
          viewId: typeof args.view_id === 'string' ? args.view_id : undefined,
          hint: typeof args.hint === 'string' ? args.hint : undefined,
          text: String(args.text ?? ''),
          clearFirst: args.clear_first !== false,
          submit: Boolean(args.submit),
          exact: Boolean(args.exact),
          timeoutMs: Number(args.timeout_ms ?? 3500)
        });
      case 'droidbridge_scroll_action':
        return this.actions.scrollAction({
          direction: (args.direction as 'down' | 'up' | 'left' | 'right') ?? 'down',
          nodeId: typeof args.node_id === 'string' ? args.node_id : undefined,
          distanceRatio: typeof args.distance_ratio === 'number' ? args.distance_ratio : 0.52,
          durationMs: Number(args.duration_ms ?? 320)
        });
      case 'droidbridge_wait_for_element':
        return this.actions.waitForElement(
          typeof args.query === 'string' ? args.query : undefined,
          typeof args.view_id === 'string' ? args.view_id : undefined,
          Boolean(args.exact),
          Number(args.timeout_ms ?? 5000)
        );
      case 'droidbridge_wait_for_idle':
        return this.actions.waitForIdle(Number(args.quiet_ms ?? 450), Number(args.timeout_ms ?? 5000));
      case 'droidbridge_wait_until_gone':
        return this.actions.waitUntilGone(
          typeof args.query === 'string' ? args.query : undefined,
          typeof args.view_id === 'string' ? args.view_id : undefined,
          Boolean(args.exact),
          Number(args.timeout_ms ?? 5000)
        );
      case 'droidbridge_assert_visible':
        return this.actions.assertVisible(
          typeof args.query === 'string' ? args.query : undefined,
          typeof args.view_id === 'string' ? args.view_id : undefined,
          Boolean(args.exact),
          Number(args.timeout_ms ?? 3000)
        );
      case 'droidbridge_assert_element_state':
        return this.actions.assertElementState({
          nodeId: typeof args.node_id === 'string' ? args.node_id : undefined,
          query: typeof args.query === 'string' ? args.query : undefined,
          viewId: typeof args.view_id === 'string' ? args.view_id : undefined,
          hint: typeof args.hint === 'string' ? args.hint : undefined,
          exact: Boolean(args.exact),
          expectedVisible: args.expected_visible !== false,
          expectedText: typeof args.expected_text === 'string' ? args.expected_text : undefined,
          expectedEnabled: typeof args.expected_enabled === 'boolean' ? args.expected_enabled : undefined,
          expectedChecked: typeof args.expected_checked === 'boolean' ? args.expected_checked : undefined,
          expectedSelected: typeof args.expected_selected === 'boolean' ? args.expected_selected : undefined,
          expectedFocused: typeof args.expected_focused === 'boolean' ? args.expected_focused : undefined,
          expectedError: typeof args.expected_error === 'string' ? args.expected_error : undefined,
          timeoutMs: Number(args.timeout_ms ?? 3500)
        });
      case 'droidbridge_scroll_to_text':
        return this.actions.scrollToText(
          String(args.query ?? ''),
          (args.direction as 'down' | 'up' | 'left' | 'right') ?? 'down',
          Number(args.max_swipes ?? 6)
        );
      case 'droidbridge_open_deep_link':
        return this.actions.openDeepLink(
          String(args.uri ?? ''),
          typeof args.package_name === 'string' ? args.package_name : undefined
        );
      case 'droidbridge_send_app_broadcast':
        return this.actions.sendAppBroadcast(
          String(args.action ?? ''),
          typeof args.package_name === 'string' ? args.package_name : undefined,
          args.extras && typeof args.extras === 'object' ? (args.extras as Record<string, unknown>) : undefined
        );
      case 'droidbridge_clipboard':
        return this.actions.clipboard(
          args.action === 'set' ? 'set' : 'get',
          typeof args.text === 'string' ? args.text : undefined
        );
      case 'droidbridge_tap':
        return this.actions.tap(Number(args.x ?? 0), Number(args.y ?? 0), args.normalized !== false, true);
      case 'droidbridge_swipe':
        return this.actions.swipe(
          Number(args.x1 ?? 0),
          Number(args.y1 ?? 0),
          Number(args.x2 ?? 0),
          Number(args.y2 ?? 0),
          Number(args.duration_ms ?? 280),
          args.normalized !== false,
          true
        );
      case 'droidbridge_long_press':
        return this.actions.longPress(
          Number(args.x ?? 0),
          Number(args.y ?? 0),
          Number(args.duration_ms ?? 600),
          args.normalized !== false,
          true
        );
      case 'droidbridge_type_text':
        return this.actions.typeText(String(args.text ?? ''), true);
      case 'droidbridge_press_key':
        return this.actions.pressKey(String(args.key ?? 'BACK'), true);
      case 'droidbridge_query_logs':
        return this.actions.queryLogs(
          typeof args.channel === 'string' ? args.channel : undefined,
          typeof args.level === 'string' ? args.level : undefined,
          typeof args.tag === 'string' ? args.tag : undefined,
          Number(args.limit ?? 100)
        );
      case 'droidbridge_get_crashes':
        return this.actions.getRecentCrashes();
      case 'droidbridge_get_perf':
        return this.actions.getPerfMetrics();
      case 'droidbridge_agent_log':
        return this.actions.logAgentStep(
          String(args.message ?? ''),
          String(args.level ?? 'I'),
          String(args.tag ?? 'MCPAgent')
        );
      case 'droidbridge_launch_app':
        return this.actions.launchApp(String(args.package_name ?? ''));
      case 'droidbridge_stop_app':
        return this.actions.stopApp(String(args.package_name ?? ''));
      case 'droidbridge_install_apk':
        return this.actions.installApk(
          String(args.apk_path ?? ''),
          typeof args.package_name === 'string' ? args.package_name : undefined,
          args.auto_launch !== false
        );
      case 'droidbridge_render_stage_ui':
        return this.actions.renderStageUi(args);
      case 'droidbridge_hot_reload':
        return this.actions.hotReload(
          String(args.framework ?? 'react_native'),
          typeof args.dev_server_url === 'string' ? args.dev_server_url : undefined
        );
      default:
        return undefined;
    }
  }

  private getToolsCatalog(): Array<Record<string, unknown>> {
    return [
      {
        name: 'droidbridge_list_devices',
        description: 'List all discovered USB & Wi-Fi Android devices and identify the active target.',
        inputSchema: { type: 'object', properties: {} }
      },
      {
        name: 'droidbridge_switch_device',
        description: 'Switch the active DroidBridge phone by USB serial or Wi-Fi host IP.',
        inputSchema: {
          type: 'object',
          properties: { target: { type: 'string', description: 'USB serial or Wi-Fi IP address' } },
          required: ['target']
        }
      },
      {
        name: 'droidbridge_device_status',
        description: 'Check connected Android hardware, OS version, orientation, battery, and readiness.',
        inputSchema: { type: 'object', properties: {} }
      },
      {
        name: 'droidbridge_inspect_ui',
        description: 'Inspect the live multi-window Android Accessibility UI tree with stable node_ids, dp bounds, placement metrics, IME state, and semantic flags.',
        inputSchema: {
          type: 'object',
          properties: {
            max_nodes: { type: 'integer' },
            include_all_windows: { type: 'boolean' },
            include_non_interactive: { type: 'boolean' }
          }
        }
      },
      {
        name: 'droidbridge_audit_ui_layout',
        description: 'Audit live UI placements for overlapping interactive controls, off-screen clipping, undersized (<48dp) touch targets, and missing accessibility labels.',
        inputSchema: { type: 'object', properties: { include_all_windows: { type: 'boolean' } } }
      },
      {
        name: 'droidbridge_get_app_state',
        description: 'Return foreground package, active window class, window stack, IME keyboard visibility/height, recent toasts, recent custom app hook events, and crash count.',
        inputSchema: { type: 'object', properties: {} }
      },
      {
        name: 'droidbridge_get_app_events',
        description: 'Retrieve sequenced real-time app behavior events (screen_changed, toast, dialog_opened, view_clicked, scrolled, text_changed, custom_app_event, crash) since a cursor seq.',
        inputSchema: {
          type: 'object',
          properties: {
            since_seq: { type: 'integer' },
            category: { type: 'string' },
            package_name: { type: 'string' },
            limit: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_wait_for_app_event',
        description: 'Wait for a matching real-time app behavior event (screen transition, toast, dialog, or custom app broadcast).',
        inputSchema: {
          type: 'object',
          properties: {
            category: { type: 'string' },
            query: { type: 'string' },
            package_name: { type: 'string' },
            since_seq: { type: 'integer' },
            timeout_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_tap_node',
        description: 'Tap a UI element by snapshot node_id (e.g. "n12") or selector (query, view_id, hint, class_name, nth) and return automatic state_diff.',
        inputSchema: {
          type: 'object',
          properties: {
            node_id: { type: 'string' },
            query: { type: 'string' },
            view_id: { type: 'string' },
            hint: { type: 'string' },
            class_name: { type: 'string' },
            exact: { type: 'boolean' },
            nth: { type: 'integer' },
            timeout_ms: { type: 'integer' },
            include_diff: { type: 'boolean' }
          }
        }
      },
      {
        name: 'droidbridge_double_tap_element',
        description: 'Double-tap a UI element by node_id or selector and return automatic state_diff.',
        inputSchema: {
          type: 'object',
          properties: {
            node_id: { type: 'string' },
            query: { type: 'string' },
            view_id: { type: 'string' },
            exact: { type: 'boolean' },
            nth: { type: 'integer' },
            timeout_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_long_press_element',
        description: 'Long-press a UI element by node_id or selector and return automatic state_diff.',
        inputSchema: {
          type: 'object',
          properties: {
            node_id: { type: 'string' },
            query: { type: 'string' },
            view_id: { type: 'string' },
            exact: { type: 'boolean' },
            nth: { type: 'integer' },
            duration_ms: { type: 'integer' },
            timeout_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_drag_and_drop',
        description: 'Drag from a source element/coordinates to a destination element/coordinates and return automatic state_diff.',
        inputSchema: {
          type: 'object',
          properties: {
            from_node_id: { type: 'string' },
            from_query: { type: 'string' },
            to_node_id: { type: 'string' },
            to_query: { type: 'string' },
            x1: { type: 'number' },
            y1: { type: 'number' },
            x2: { type: 'number' },
            y2: { type: 'number' },
            duration_ms: { type: 'integer' },
            normalized: { type: 'boolean' }
          }
        }
      },
      {
        name: 'droidbridge_type_into_field',
        description: 'Locate an editable field by node_id/query/view_id/hint, focus it, optionally clear existing text, type new text, optionally submit, and return state_diff.',
        inputSchema: {
          type: 'object',
          properties: {
            node_id: { type: 'string' },
            query: { type: 'string' },
            view_id: { type: 'string' },
            hint: { type: 'string' },
            text: { type: 'string' },
            clear_first: { type: 'boolean' },
            submit: { type: 'boolean' },
            exact: { type: 'boolean' },
            timeout_ms: { type: 'integer' }
          },
          required: ['text']
        }
      },
      {
        name: 'droidbridge_scroll_action',
        description: 'Scroll a specific container node_id or screen direction (down, up, left, right), reporting reached_end and state_diff.',
        inputSchema: {
          type: 'object',
          properties: {
            direction: { type: 'string', enum: ['down', 'up', 'left', 'right'] },
            node_id: { type: 'string' },
            distance_ratio: { type: 'number' },
            duration_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_wait_for_idle',
        description: 'Wait until UI animations and content mutations settle for a quiet period.',
        inputSchema: {
          type: 'object',
          properties: { quiet_ms: { type: 'integer' }, timeout_ms: { type: 'integer' } }
        }
      },
      {
        name: 'droidbridge_wait_until_gone',
        description: 'Wait until a loading spinner, dialog, or element disappears from screen.',
        inputSchema: {
          type: 'object',
          properties: {
            query: { type: 'string' },
            view_id: { type: 'string' },
            exact: { type: 'boolean' },
            timeout_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_assert_element_state',
        description: 'Assert an element visibility, text, enabled, checked, selected, focused, or error_text state.',
        inputSchema: {
          type: 'object',
          properties: {
            node_id: { type: 'string' },
            query: { type: 'string' },
            view_id: { type: 'string' },
            hint: { type: 'string' },
            exact: { type: 'boolean' },
            expected_visible: { type: 'boolean' },
            expected_text: { type: 'string' },
            expected_enabled: { type: 'boolean' },
            expected_checked: { type: 'boolean' },
            expected_selected: { type: 'boolean' },
            expected_focused: { type: 'boolean' },
            expected_error: { type: 'string' },
            timeout_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_open_deep_link',
        description: 'Open an Android deep link URI (ACTION_VIEW), optionally targeting a package, and return state_diff.',
        inputSchema: {
          type: 'object',
          properties: { uri: { type: 'string' }, package_name: { type: 'string' } },
          required: ['uri']
        }
      },
      {
        name: 'droidbridge_send_app_broadcast',
        description: 'Send a custom Android Intent broadcast with JSON extras to a target app under test.',
        inputSchema: {
          type: 'object',
          properties: {
            action: { type: 'string' },
            package_name: { type: 'string' },
            extras: { type: 'object' }
          },
          required: ['action']
        }
      },
      {
        name: 'droidbridge_run_qa_scenario',
        description: 'Execute a declarative multi-step QA scenario with assertions, layout audits, automatic failure bundles, and saved JSON report.',
        inputSchema: {
          type: 'object',
          properties: {
            name: { type: 'string' },
            stop_on_failure: { type: 'boolean' },
            default_timeout_ms: { type: 'integer' },
            capture_failure_bundle: { type: 'boolean' },
            steps: {
              type: 'array',
              items: {
                type: 'object',
                properties: {
                  label: { type: 'string' },
                  action: { type: 'string' },
                  params: { type: 'object' },
                  continue_on_failure: { type: 'boolean' }
                },
                required: ['action']
              }
            }
          },
          required: ['name', 'steps']
        }
      },
      {
        name: 'droidbridge_tap_text',
        description: 'Find a UI element by text, content description, or view_id and tap it automatically.',
        inputSchema: {
          type: 'object',
          properties: {
            query: { type: 'string' },
            view_id: { type: 'string' },
            exact: { type: 'boolean' },
            timeout_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_wait_for_element',
        description: 'Wait until a UI element matching query or view_id appears on screen.',
        inputSchema: {
          type: 'object',
          properties: {
            query: { type: 'string' },
            view_id: { type: 'string' },
            exact: { type: 'boolean' },
            timeout_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_assert_visible',
        description: 'Assert that a UI element matching query or view_id is visible on screen.',
        inputSchema: {
          type: 'object',
          properties: {
            query: { type: 'string' },
            view_id: { type: 'string' },
            exact: { type: 'boolean' },
            timeout_ms: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_scroll_to_text',
        description: 'Scroll the Android screen until matching text appears.',
        inputSchema: {
          type: 'object',
          properties: {
            query: { type: 'string' },
            direction: { type: 'string', enum: ['down', 'up', 'left', 'right'] },
            max_swipes: { type: 'integer' }
          },
          required: ['query']
        }
      },
      {
        name: 'droidbridge_clipboard',
        description: 'Read or write plain text on the connected Android device clipboard.',
        inputSchema: {
          type: 'object',
          properties: {
            action: { type: 'string', enum: ['get', 'set'] },
            text: { type: 'string' }
          },
          required: ['action']
        }
      },
      {
        name: 'droidbridge_debug_bundle',
        description: 'One-call failure & diagnostics snapshot: captures screenshot, UI tree, recent W/E Logcat, crash/ANR traces, and perf metrics.',
        inputSchema: {
          type: 'object',
          properties: {
            label: { type: 'string' },
            log_limit: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_build_and_smoke_test',
        description: 'Run Gradle build, install APK to active device, launch app, check crashes, optionally assert visible text, and capture screenshot.',
        inputSchema: {
          type: 'object',
          properties: {
            gradle_task: { type: 'string' },
            apk_path: { type: 'string' },
            package_name: { type: 'string' },
            expect_text: { type: 'string' },
            wait_sec: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_tap',
        description: 'Tap the Android screen at normalized (0..1) or pixel coordinates.',
        inputSchema: {
          type: 'object',
          properties: { x: { type: 'number' }, y: { type: 'number' }, normalized: { type: 'boolean' } },
          required: ['x', 'y']
        }
      },
      {
        name: 'droidbridge_swipe',
        description: 'Swipe from (x1, y1) to (x2, y2) on the Android screen.',
        inputSchema: {
          type: 'object',
          properties: {
            x1: { type: 'number' },
            y1: { type: 'number' },
            x2: { type: 'number' },
            y2: { type: 'number' },
            duration_ms: { type: 'integer' },
            normalized: { type: 'boolean' }
          },
          required: ['x1', 'y1', 'x2', 'y2']
        }
      },
      {
        name: 'droidbridge_long_press',
        description: 'Long press at (x, y) on the Android screen.',
        inputSchema: {
          type: 'object',
          properties: {
            x: { type: 'number' },
            y: { type: 'number' },
            duration_ms: { type: 'integer' },
            normalized: { type: 'boolean' }
          },
          required: ['x', 'y']
        }
      },
      {
        name: 'droidbridge_type_text',
        description: 'Type text into the currently focused Android input field.',
        inputSchema: { type: 'object', properties: { text: { type: 'string' } }, required: ['text'] }
      },
      {
        name: 'droidbridge_press_key',
        description: 'Press BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, or ENTER.',
        inputSchema: { type: 'object', properties: { key: { type: 'string' } }, required: ['key'] }
      },
      {
        name: 'droidbridge_screenshot',
        description: 'Capture a screenshot from the Android device, save it to .droidbridge/captures/, and return it.',
        inputSchema: { type: 'object', properties: { label: { type: 'string' } } }
      },
      {
        name: 'droidbridge_record_screen',
        description: 'Start or stop MP4 screen recording; on stop, downloads the MP4 file into .droidbridge/captures/.',
        inputSchema: {
          type: 'object',
          properties: { action: { type: 'string', enum: ['start', 'stop'] }, duration_sec: { type: 'integer' } },
          required: ['action']
        }
      },
      {
        name: 'droidbridge_query_logs',
        description: 'Query filtered Logcat, backend, crash, perf, or agent logs.',
        inputSchema: {
          type: 'object',
          properties: {
            channel: { type: 'string' },
            level: { type: 'string' },
            tag: { type: 'string' },
            limit: { type: 'integer' }
          }
        }
      },
      {
        name: 'droidbridge_get_crashes',
        description: 'Fetch recent uncaught exceptions, native crashes, and ANR traces.',
        inputSchema: { type: 'object', properties: {} }
      },
      {
        name: 'droidbridge_get_perf',
        description: 'Fetch live RAM, JVM heap, CPU load, and dropped frame metrics.',
        inputSchema: { type: 'object', properties: {} }
      },
      {
        name: 'droidbridge_agent_log',
        description: 'Log an automated testing/debugging step into DroidBridge telemetry.',
        inputSchema: {
          type: 'object',
          properties: { message: { type: 'string' }, level: { type: 'string' }, tag: { type: 'string' } },
          required: ['message']
        }
      },
      {
        name: 'droidbridge_launch_app',
        description: 'Launch an app package on the phone.',
        inputSchema: { type: 'object', properties: { package_name: { type: 'string' } }, required: ['package_name'] }
      },
      {
        name: 'droidbridge_stop_app',
        description: 'Stop background processes or open force-stop for a package.',
        inputSchema: { type: 'object', properties: { package_name: { type: 'string' } }, required: ['package_name'] }
      },
      {
        name: 'droidbridge_install_apk',
        description: 'Stream a local APK file to the phone via DBPK chunked transfer.',
        inputSchema: {
          type: 'object',
          properties: {
            apk_path: { type: 'string' },
            package_name: { type: 'string' },
            auto_launch: { type: 'boolean' }
          },
          required: ['apk_path']
        }
      },
      {
        name: 'droidbridge_render_stage_ui',
        description: 'Push declarative Material 3 JSON UI to Live Stage.',
        inputSchema: {
          type: 'object',
          properties: {
            title: { type: 'string' },
            tree: { type: 'object' },
            state: { type: 'object' },
            theme: { type: 'object' },
            focus_stage: { type: 'boolean' }
          },
          required: ['tree']
        }
      },
      {
        name: 'droidbridge_hot_reload',
        description: 'Trigger Metro, Flutter, or Live Stage hot reload.',
        inputSchema: {
          type: 'object',
          properties: { framework: { type: 'string' }, dev_server_url: { type: 'string' } },
          required: ['framework']
        }
      }
    ];
  }

  stop(): void {
    this.appEventSub?.dispose();
    this.appEventSub = undefined;
    for (const client of this.sseClients) {
      try {
        client.end();
      } catch {
        // ignore
      }
    }
    this.sseClients.clear();
    this.providerDisposable?.dispose();
    this.providerDisposable = undefined;
    if (this.server) {
      this.server.close();
      this.server = undefined;
    }
  }

  dispose(): void {
    this.stop();
  }
}
