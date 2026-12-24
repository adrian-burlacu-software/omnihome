import type {
  ToolApproval,
  ToolCardState,
  ToolDecision,
  ToolStatus,
} from './types.ts';

const VALID_FINAL_STATUSES = new Set<ToolStatus>(['ok', 'error', 'denied', 'stopped']);
const VALID_APPROVALS = new Set<ToolApproval>([
  'approve',
  'auto',
  'deny',
  'timeout',
  'policy',
  'stopped',
]);

export function normalizeFinalToolStatus(raw: unknown): 'ok' | 'error' | 'denied' | 'stopped' {
  const s = typeof raw === 'string' ? raw.trim().toLowerCase() : '';
  if (s === 'ok' || s === 'error' || s === 'denied' || s === 'stopped') {
    return s;
  }
  return 'error';
}

export function normalizeToolApproval(raw: unknown): ToolApproval | undefined {
  if (typeof raw !== 'string') return undefined;
  const s = raw.trim().toLowerCase() as ToolApproval;
  return VALID_APPROVALS.has(s) ? s : undefined;
}

export function normalizeToolStatus(raw: unknown): ToolStatus {
  const s = typeof raw === 'string' ? raw.trim().toLowerCase() : '';
  if (s === 'pending' || s === 'running' || VALID_FINAL_STATUSES.has(s as ToolStatus)) {
    return s as ToolStatus;
  }
  if (s === 'approved') {
    return 'running';
  }
  return 'error';
}

export interface ToolRequestInput {
  id: string;
  command: string;
  cwd?: string;
  why?: string;
  autoRun?: boolean;
  expiresAt?: number;
  root?: boolean;
  step?: number;
  protocolViolation?: string;
}

export interface ToolResultInput {
  id: string;
  command?: string;
  cwd?: string;
  why?: string;
  status: 'ok' | 'error' | 'denied' | 'stopped';
  exitCode: number | null;
  output: string;
  approval?: ToolApproval;
  root?: boolean;
  protocolViolation?: string;
}

/**
 * Creates a ToolCardState when a `tool_request` (or v1 `command_request`) arrives.
 * Auto-run requests start in `running`; interactive requests start in `pending`.
 * A root request never starts in `running`: it always waits for an explicit approval.
 */
export function createToolCardFromRequest(req: ToolRequestInput): ToolCardState {
  const root = req.root === true;
  const isAuto = Boolean(req.autoRun) && !root;
  return {
    id: req.id,
    command: req.command,
    cwd: req.cwd,
    why: req.why,
    status: isAuto ? 'running' : 'pending',
    exitCode: null,
    output: '',
    approval: isAuto ? 'auto' : undefined,
    root,
    expiresAt: req.expiresAt,
    protocolViolation: req.protocolViolation,
    deciding: false,
    autoRun: isAuto,
    step: req.step,
  };
}

/**
 * Marks a pending tool card as submitting a user decision.
 */
export function markToolDecisionPending(card: ToolCardState): ToolCardState {
  if (card.status !== 'pending') return card;
  return {
    ...card,
    deciding: true,
    decisionError: undefined,
  };
}

/**
 * Applies an accepted `POST /api/agent/decision` response (`approve`, `deny`, or `auto`).
 */
export function applyToolDecisionAccepted(
  card: ToolCardState,
  decision: ToolDecision,
): ToolCardState {
  if (card.status !== 'pending' && !card.deciding) return card;
  if (decision === 'approve') {
    return {
      ...card,
      status: 'running',
      approval: 'approve',
      deciding: false,
      decisionError: undefined,
    };
  }
  if (decision === 'auto') {
    return {
      ...card,
      status: 'running',
      approval: 'auto',
      autoRun: true,
      deciding: false,
      decisionError: undefined,
    };
  }
  return {
    ...card,
    status: 'denied',
    approval: 'deny',
    deciding: false,
    decisionError: undefined,
  };
}

/**
 * Applies a failed `POST /api/agent/decision` response (e.g. 404 expired, 409 already decided).
 */
export function applyToolDecisionFailed(
  card: ToolCardState,
  errorMessage: string,
  httpStatus?: number,
): ToolCardState {
  const expired = httpStatus === 404 || httpStatus === 409;
  return {
    ...card,
    deciding: false,
    decisionError: errorMessage,
    decisionExpired: expired,
  };
}

/**
 * Applies a `tool_status` (or v1 `command_status`) update transitioning `pending` -> `running`.
 */
export function applyToolRunningStatus(
  card: ToolCardState,
  approval?: ToolApproval,
): ToolCardState {
  if (VALID_FINAL_STATUSES.has(card.status)) return card;
  return {
    ...card,
    status: 'running',
    approval: approval ?? card.approval,
    autoRun: approval === 'auto' ? true : card.autoRun,
    deciding: false,
    decisionError: undefined,
  };
}

/**
 * Applies a `tool_result` (or v1 `command_result`) event, updating an existing card or
 * creating one if the proxy skipped `tool_request` (for example policy-blocked commands).
 */
export function applyToolResult(
  existing: ToolCardState | undefined,
  res: ToolResultInput,
): ToolCardState {
  return {
    id: res.id,
    command: res.command ?? existing?.command ?? '',
    cwd: res.cwd ?? existing?.cwd,
    why: res.why ?? existing?.why,
    status: normalizeFinalToolStatus(res.status),
    exitCode: typeof res.exitCode === 'number' ? res.exitCode : null,
    output: res.output ?? '',
    approval: res.approval ?? existing?.approval,
    root: res.root ?? existing?.root,
    protocolViolation: res.protocolViolation ?? existing?.protocolViolation,
    deciding: false,
    decisionError: undefined,
    decisionExpired: false,
    autoRun: res.approval === 'auto' ? true : existing?.autoRun,
    step: existing?.step,
    ts: existing?.ts,
  };
}

export function formatToolStatusLabel(card: ToolCardState): string {
  switch (card.status) {
    case 'pending':
      return 'Pending approval';
    case 'running':
      return 'Running';
    case 'ok':
      return card.exitCode === 0 || card.exitCode === null ? 'OK' : `OK (${card.exitCode})`;
    case 'error':
      return card.exitCode !== null ? `Error (exit ${card.exitCode})` : 'Error';
    case 'denied':
      return card.approval === 'policy' ? 'Blocked by policy' : 'Denied';
    case 'stopped':
      return card.approval === 'timeout' ? 'Timed out' : 'Stopped';
  }
}

export function formatApprovalLabel(approval?: ToolApproval): string | null {
  switch (approval) {
    case 'approve':
      return 'Approved';
    case 'auto':
      return 'Auto-run';
    case 'deny':
      return 'Denied';
    case 'policy':
      return 'Policy';
    case 'timeout':
      return 'Timeout';
    case 'stopped':
      return 'Stopped';
    default:
      return null;
  }
}

export function formatOutputSummary(output: string): string {
  if (!output) return 'No output';
  const lines = output.replace(/\r\n/g, '\n').split('\n');
  const trimmedLines = lines[lines.length - 1] === '' ? lines.slice(0, -1) : lines;
  const lineCount = trimmedLines.length;
  const bytes = new TextEncoder().encode(output).length;
  const sizeLabel = bytes >= 1024 ? `${(bytes / 1024).toFixed(1)} KB` : `${bytes} B`;
  return `${lineCount} ${lineCount === 1 ? 'line' : 'lines'} · ${sizeLabel}`;
}
