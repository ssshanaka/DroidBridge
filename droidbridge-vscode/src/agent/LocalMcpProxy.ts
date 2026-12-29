import * as http from 'node:http';
import * as vscode from 'vscode';
import { BridgeClient } from '../bridge/BridgeClient';
import { DeviceActionService } from './DeviceActionService';

export class LocalMcpProxy implements vscode.Disposable {
  private server: http.Server | undefined;
  private boundPort = 8776;
  private providerDisposable: vscode.Disposable | undefined;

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
              device: this.bridge.connection?.name ?? null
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
        return this.actions.inspectUiTree(Number(args.max_nodes ?? 140));
      case 'droidbridge_tap_text':
        return this.actions.tapByText(
          typeof args.query === 'string' ? args.query : undefined,
          typeof args.view_id === 'string' ? args.view_id : undefined,
          Boolean(args.exact),
          Number(args.timeout_ms ?? 3500)
        );
      case 'droidbridge_wait_for_element':
        return this.actions.waitForElement(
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
      case 'droidbridge_scroll_to_text':
        return this.actions.scrollToText(
          String(args.query ?? ''),
          (args.direction as 'down' | 'up' | 'left' | 'right') ?? 'down',
          Number(args.max_swipes ?? 6)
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
        description: 'Inspect the active Android Accessibility UI tree with text, view IDs, flags, and normalized 0..1 tap coordinates.',
        inputSchema: { type: 'object', properties: { max_nodes: { type: 'integer' } } }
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
