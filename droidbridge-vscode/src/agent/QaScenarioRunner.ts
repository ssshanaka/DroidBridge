import * as fs from 'node:fs/promises';
import * as os from 'node:os';
import * as path from 'node:path';
import * as vscode from 'vscode';
import {
  QaScenarioReport,
  QaScenarioRequest,
  QaScenarioStep,
  QaScenarioStepResult
} from '../types';
import type { DeviceActionService } from './DeviceActionService';

export interface QaScenarioExecutionOutput {
  report: QaScenarioReport;
  failureScreenshotBase64?: string;
}

function getReportsDir(): string {
  const wsFolder = vscode.workspace.workspaceFolders?.[0]?.uri.fsPath;
  if (wsFolder) {
    return path.join(wsFolder, '.droidbridge', 'qa-reports');
  }
  return path.join(os.tmpdir(), 'droidbridge-qa-reports');
}

function safeSlug(input: string): string {
  return (
    input
      .toLowerCase()
      .replace(/[^a-z0-9]+/g, '_')
      .replace(/^_+|_+$/g, '')
      .slice(0, 40) || 'qa_scenario'
  );
}

export async function executeQaScenario(
  actions: DeviceActionService,
  deviceName: string,
  request: QaScenarioRequest,
  onStepProgress?: (stepIndex: number, totalSteps: number, label: string) => void
): Promise<QaScenarioExecutionOutput> {
  const startedAtMs = Date.now();
  const startedAtIso = new Date(startedAtMs).toISOString();
  const stopOnFailure = request.stop_on_failure ?? true;
  const defaultTimeoutMs = request.default_timeout_ms ?? 5000;
  const captureFailureBundle = request.capture_failure_bundle ?? true;
  const steps = Array.isArray(request.steps) ? request.steps : [];

  const results: QaScenarioStepResult[] = [];
  let failureScreenshotBase64: string | undefined;

  for (let i = 0; i < steps.length; i++) {
    const step = steps[i];
    const label = step.label || `${step.action} (#${i + 1})`;
    onStepProgress?.(i + 1, steps.length, label);

    const stepStart = Date.now();
    let passed = false;
    let error: string | undefined;
    let output: Record<string, unknown> | undefined;
    let stateDiff: Record<string, unknown> | undefined;
    let failureArtifactPath: string | undefined;

    try {
      const res = await dispatchStep(actions, step, defaultTimeoutMs);
      output = res;
      if (res.state_diff && typeof res.state_diff === 'object') {
        stateDiff = res.state_diff as Record<string, unknown>;
      }
      const explicitPassed = typeof res.passed === 'boolean' ? res.passed : undefined;
      const explicitOk = typeof res.ok === 'boolean' ? res.ok : true;
      passed = explicitPassed !== undefined ? explicitPassed : explicitOk;
      if (!passed) {
        error = String(res.error ?? `Step "${label}" returned ok=false`);
      }
    } catch (err) {
      passed = false;
      error = err instanceof Error ? err.message : String(err);
    }

    if (!passed && captureFailureBundle) {
      try {
        const bundle = await actions.captureDebugBundle(`qa_fail_step${i + 1}_${safeSlug(label)}`);
        failureArtifactPath = bundle.bundlePath;
        if (!failureScreenshotBase64 && bundle.screenshotBase64) {
          failureScreenshotBase64 = bundle.screenshotBase64;
        }
      } catch {
        // best-effort failure diagnostics
      }
    }

    const durationMs = Date.now() - stepStart;
    results.push({
      index: i + 1,
      label,
      action: step.action,
      passed,
      duration_ms: durationMs,
      summary: passed ? `PASS (${durationMs}ms)` : `FAIL: ${error ?? 'unknown error'}`,
      error,
      state_diff: stateDiff,
      output,
      failure_artifact_path: failureArtifactPath
    });

    if (!passed && stopOnFailure && !step.continue_on_failure) {
      break;
    }
  }

  const passedSteps = results.filter((r) => r.passed).length;
  const failedSteps = results.filter((r) => !r.passed).length;
  const allPassed = failedSteps === 0 && results.length === steps.length;
  const totalDuration = Date.now() - startedAtMs;

  const reportsDir = getReportsDir();
  await fs.mkdir(reportsDir, { recursive: true });
  const reportPath = path.join(reportsDir, `${safeSlug(request.name)}_${Date.now()}.json`);

  const report: QaScenarioReport = {
    ok: true,
    scenario_name: request.name || 'QA Scenario',
    passed: allPassed,
    device: deviceName,
    started_at: startedAtIso,
    duration_ms: totalDuration,
    total_steps: steps.length,
    passed_steps: passedSteps,
    failed_steps: failedSteps,
    report_path: reportPath,
    steps: results
  };

  await fs.writeFile(reportPath, JSON.stringify(report, null, 2), 'utf8');
  return { report, failureScreenshotBase64 };
}

async function dispatchStep(
  actions: DeviceActionService,
  step: QaScenarioStep,
  defaultTimeoutMs: number
): Promise<Record<string, unknown>> {
  const p = (step.params ?? {}) as Record<string, unknown>;
  const action = String(step.action ?? '').trim().toLowerCase();

  switch (action) {
    case 'launch_app':
      return actions.launchApp(String(p.package_name ?? ''));
    case 'stop_app':
      return actions.stopApp(String(p.package_name ?? ''));
    case 'open_deep_link':
      return actions.openDeepLink(String(p.uri ?? ''), optStr(p.package_name));
    case 'tap':
      return actions.tap(Number(p.x ?? 0), Number(p.y ?? 0), Boolean(p.normalized ?? true));
    case 'tap_text':
      return actions.tapByText(
        optStr(p.query),
        optStr(p.view_id),
        Boolean(p.exact ?? false),
        Number(p.timeout_ms ?? defaultTimeoutMs)
      );
    case 'tap_node':
      return actions.tapNode({
        nodeId: optStr(p.node_id),
        query: optStr(p.query),
        viewId: optStr(p.view_id),
        hint: optStr(p.hint),
        className: optStr(p.class_name),
        exact: Boolean(p.exact ?? false),
        nth: Number(p.nth ?? 0),
        timeoutMs: Number(p.timeout_ms ?? defaultTimeoutMs)
      });
    case 'double_tap':
    case 'double_tap_element':
      return actions.doubleTapElement({
        nodeId: optStr(p.node_id),
        query: optStr(p.query),
        viewId: optStr(p.view_id),
        exact: Boolean(p.exact ?? false),
        nth: Number(p.nth ?? 0),
        timeoutMs: Number(p.timeout_ms ?? defaultTimeoutMs)
      });
    case 'long_press':
    case 'long_press_element':
      return actions.longPressElement({
        nodeId: optStr(p.node_id),
        query: optStr(p.query),
        viewId: optStr(p.view_id),
        exact: Boolean(p.exact ?? false),
        nth: Number(p.nth ?? 0),
        durationMs: Number(p.duration_ms ?? 700),
        timeoutMs: Number(p.timeout_ms ?? defaultTimeoutMs)
      });
    case 'drag_and_drop':
      return actions.dragAndDrop({
        fromNodeId: optStr(p.from_node_id),
        fromQuery: optStr(p.from_query),
        toNodeId: optStr(p.to_node_id),
        toQuery: optStr(p.to_query),
        x1: typeof p.x1 === 'number' ? p.x1 : undefined,
        y1: typeof p.y1 === 'number' ? p.y1 : undefined,
        x2: typeof p.x2 === 'number' ? p.x2 : undefined,
        y2: typeof p.y2 === 'number' ? p.y2 : undefined,
        durationMs: Number(p.duration_ms ?? 550),
        normalized: Boolean(p.normalized ?? true)
      });
    case 'type_into_field':
      return actions.typeIntoField({
        nodeId: optStr(p.node_id),
        query: optStr(p.query),
        viewId: optStr(p.view_id),
        hint: optStr(p.hint),
        text: String(p.text ?? ''),
        clearFirst: p.clear_first === undefined ? true : Boolean(p.clear_first),
        submit: Boolean(p.submit ?? false),
        exact: Boolean(p.exact ?? false),
        timeoutMs: Number(p.timeout_ms ?? defaultTimeoutMs)
      });
    case 'input_text':
      return actions.typeText(String(p.text ?? ''), true);
    case 'press_key':
      return actions.pressKey(String(p.key ?? 'BACK'));
    case 'scroll':
    case 'scroll_action':
      return actions.scrollAction({
        direction: asScrollDir(p.direction),
        nodeId: optStr(p.node_id),
        distanceRatio: typeof p.distance_ratio === 'number' ? p.distance_ratio : 0.52,
        durationMs: Number(p.duration_ms ?? 320)
      });
    case 'scroll_to_text':
      return actions.scrollToText(
        String(p.query ?? ''),
        asScrollDir(p.direction),
        Number(p.max_swipes ?? 6)
      );
    case 'wait':
    case 'sleep': {
      const ms = Math.min(15000, Math.max(50, Number(p.ms ?? p.duration_ms ?? 500)));
      await new Promise((r) => setTimeout(r, ms));
      return { ok: true, waited_ms: ms };
    }
    case 'wait_for_element':
      return actions.waitForElement(
        optStr(p.query),
        optStr(p.view_id),
        Boolean(p.exact ?? false),
        Number(p.timeout_ms ?? defaultTimeoutMs)
      );
    case 'wait_for_idle':
      return actions.waitForIdle(Number(p.quiet_ms ?? 450), Number(p.timeout_ms ?? defaultTimeoutMs));
    case 'wait_until_gone':
      return actions.waitUntilGone(
        optStr(p.query),
        optStr(p.view_id),
        Boolean(p.exact ?? false),
        Number(p.timeout_ms ?? defaultTimeoutMs)
      );
    case 'wait_for_app_event':
      return actions.waitForAppEvent({
        category: optStr(p.category),
        query: optStr(p.query),
        packageName: optStr(p.package_name),
        sinceSeq: typeof p.since_seq === 'number' ? p.since_seq : undefined,
        timeoutMs: Number(p.timeout_ms ?? defaultTimeoutMs)
      });
    case 'assert_visible':
      return actions.assertVisible(
        optStr(p.query),
        optStr(p.view_id),
        Boolean(p.exact ?? false),
        Number(p.timeout_ms ?? defaultTimeoutMs)
      );
    case 'assert_not_visible':
      return actions.assertElementState({
        nodeId: optStr(p.node_id),
        query: optStr(p.query),
        viewId: optStr(p.view_id),
        hint: optStr(p.hint),
        exact: Boolean(p.exact ?? false),
        expectedVisible: false,
        timeoutMs: Number(p.timeout_ms ?? defaultTimeoutMs)
      });
    case 'assert_element_state':
      return actions.assertElementState({
        nodeId: optStr(p.node_id),
        query: optStr(p.query),
        viewId: optStr(p.view_id),
        hint: optStr(p.hint),
        exact: Boolean(p.exact ?? false),
        expectedVisible: p.expected_visible === undefined ? true : Boolean(p.expected_visible),
        expectedText: optStr(p.expected_text),
        expectedEnabled: typeof p.expected_enabled === 'boolean' ? p.expected_enabled : undefined,
        expectedChecked: typeof p.expected_checked === 'boolean' ? p.expected_checked : undefined,
        expectedSelected: typeof p.expected_selected === 'boolean' ? p.expected_selected : undefined,
        expectedFocused: typeof p.expected_focused === 'boolean' ? p.expected_focused : undefined,
        expectedError: optStr(p.expected_error),
        timeoutMs: Number(p.timeout_ms ?? defaultTimeoutMs)
      });
    case 'audit_ui_layout': {
      const audit = await actions.auditUiLayout(p.include_all_windows === undefined ? true : Boolean(p.include_all_windows));
      const minScore = typeof p.min_score === 'number' ? p.min_score : 0;
      const score = Number(audit.score ?? 100);
      const passed = Boolean(audit.passed) && score >= minScore;
      return {
        ...audit,
        passed,
        error: passed ? undefined : `Layout audit score ${score} failed (min_score=${minScore}, issues=${audit.issue_count ?? 0})`
      };
    }
    case 'assert_no_crashes': {
      const res = await actions.getRecentCrashes();
      const count = Number(res.count ?? 0);
      return {
        ok: count === 0,
        passed: count === 0,
        crash_count: count,
        error: count === 0 ? undefined : `Detected ${count} crash(es)`
      };
    }
    case 'send_app_broadcast':
      return actions.sendAppBroadcast(
        String(p.action ?? ''),
        optStr(p.package_name),
        p.extras && typeof p.extras === 'object' ? (p.extras as Record<string, unknown>) : undefined
      );
    case 'screenshot': {
      const shot = await actions.captureScreenshot(optStr(p.label) ?? 'qa_step');
      return { ok: shot.ok, file_path: shot.filePath ?? null };
    }
    case 'inspect_ui':
      return actions.inspectUiTree(
        Number(p.max_nodes ?? 180),
        p.include_all_windows === undefined ? true : Boolean(p.include_all_windows),
        Boolean(p.include_non_interactive ?? false)
      );
    default:
      return { ok: false, passed: false, error: `Unsupported QA scenario action: ${action}` };
  }
}

function optStr(v: unknown): string | undefined {
  return typeof v === 'string' && v.trim().length > 0 ? v : undefined;
}

function asScrollDir(v: unknown): 'down' | 'up' | 'left' | 'right' {
  const s = String(v ?? 'down').toLowerCase();
  if (s === 'up' || s === 'left' || s === 'right') return s;
  return 'down';
}
