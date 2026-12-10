// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

/** The commands a supervisor may send, in the groups people think in. */
export const COMMAND_GROUPS: {
  label: string;
  icon: string;
  commands: string[];
}[] = [
  {
    label: 'Pause and resume',
    icon: 'pause',
    commands: ['run.pause', 'run.resume', 'node.pause', 'node.resume'],
  },
  {
    label: 'Stop',
    icon: 'stop',
    commands: ['run.stop', 'node.stop'],
  },
  {
    label: 'Skip and step',
    icon: 'skip_next',
    commands: [
      'node.skip',
      'node.step',
      'node.stepMode.enable',
      'node.stepMode.disable',
      'node.breakpoint',
    ],
  },
  {
    label: 'Signal nodes',
    icon: 'send',
    commands: ['node.signal'],
  },
  {
    label: 'Restart and recover',
    icon: 'replay',
    commands: ['run.restart', 'run.restartFromNode', 'run.recover'],
  },
  {
    label: 'Start runs',
    icon: 'play_arrow',
    commands: ['run.start', 'run.priority'],
  },
  {
    label: 'Change limits',
    icon: 'low_priority',
    commands: ['server.setLimits', 'server.drain'],
  },
  {
    label: 'Answer input requests',
    icon: 'person',
    commands: ['input.answer', 'input.escalate'],
  },
];

/** The op of each command name used before ops (`PauseWorkflowCommand` and `PauseWorkflow`). */
const LEGACY: Record<string, string> = {
  PauseWorkflow: 'run.pause',
  ResumeWorkflow: 'run.resume',
  PauseNode: 'node.pause',
  ResumeNode: 'node.resume',
  StopWorkflow: 'run.stop',
  StopNode: 'node.stop',
  SkipNode: 'node.skip',
  StepNode: 'node.step',
  EnableStepMode: 'node.stepMode.enable',
  DisableStepMode: 'node.stepMode.disable',
  SetBreakpoint: 'node.breakpoint',
  Restart: 'run.restart',
  RestartFromNode: 'run.restartFromNode',
  Recover: 'run.recover',
  StartWorkflow: 'run.start',
  SetPriority: 'run.priority',
  SetLimits: 'server.setLimits',
  Drain: 'server.drain',
  AnswerInput: 'input.answer',
  EscalateInput: 'input.escalate',
  AgentMessage: 'agent.message',
  AgentInterrupt: 'agent.interrupt',
  AgentEnd: 'agent.end',
};

/**
 * The op of a command name: an op is kept, an older Java name (still found in saved settings and
 * the audit) becomes its op.
 */
export const toOp = (name: string): string =>
  LEGACY[name.replace(/Command$/, '')] ?? name;

/** How much of a group a list allows. */
export type Reach = 'all' | 'some' | 'none';

const reach = (allowed: (command: string) => boolean, commands: string[]) => {
  const count = commands.filter(allowed).length;
  return count === commands.length ? 'all' : count === 0 ? 'none' : 'some';
};

/** Whether a command list names a command; `*` names them all. */
const listed = (list: string[], command: string) =>
  list.includes('*') || list.includes(command);

const listOf = (value: unknown): string[] | null =>
  Array.isArray(value) ? value.map((v) => toOp(String(v))) : null;

/** One row of the allowed operations table. */
export interface OperationRow {
  label: string;
  icon: string;
  send: Reach;
  onItsOwn: Reach;
  people: Reach;
}

/**
 * What a supervisor may do, by group: `allowedCommands` (absent: the engine's default, and a
 * default of `*` is every command), `initiative` (a subset it may send on its own) and
 * `operatorAccess` (what people may still send through it).
 */
export function operationRows(
  settings: Record<string, unknown>,
  engineDefault: string[]
): OperationRow[] {
  const allowed =
    'allowedCommands' in settings
      ? listOf(settings.allowedCommands)
      : engineDefault.map(toOp);
  const mayCommand = (command: string) =>
    allowed === null || listed(allowed, command);
  const initiative = listOf(settings.initiative) ?? [];
  const people = listOf(settings.operatorAccess) ?? [];
  return COMMAND_GROUPS.map(({ label, icon, commands }) => ({
    label,
    icon,
    send: reach(mayCommand, commands),
    onItsOwn: reach((c) => mayCommand(c) && listed(initiative, c), commands),
    people: reach((c) => listed(people, c), commands),
  }));
}
