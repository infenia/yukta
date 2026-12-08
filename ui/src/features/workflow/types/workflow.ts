// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

export type PluginCategory = 'TRIGGER' | 'PROCESSOR' | 'TERMINAL';

export interface UiDesign {
  color: string;
  icon: string;
  label: string;
  width: number;
  height: number;
}

export interface WorkflowGraphNode {
  nodeId: string;
  type: string;
  category: PluginCategory | null;
  description: string | null;
  uiDesign: UiDesign | null;
  outputPorts: string[];
  /** The stage the node declares; without one, it groups by node-ID prefix. */
  group?: string | null;
  /** For a SUB_WORKFLOW node, the workflow it runs. */
  subWorkflowId?: string | null;
  /** The palette color the node declares, for display. */
  color?: string | null;
  /** How many problems validation found with the node (the editor draws them on it). */
  issues?: { errors: number; warnings: number };
}

export interface WorkflowGraphEdge {
  source: string;
  target: string;
  sourcePort: string | null;
}

export interface WorkflowGraph {
  workflowId: string;
  description: string;
  nodes: WorkflowGraphNode[];
  edges: WorkflowGraphEdge[];
  topologicalOrder: string[];
  /** The palette color of each group that has one, by group name. */
  groupColors?: Record<string, string>;
}

export interface ExecutionSummary {
  executionId: string;
  workflowId: string;
  status: string;
  startTime: string | null;
  endTime: string | null;
}

export interface TaskProgress {
  nodeId: string;
  module: string;
  status: string;
  startTime: string | null;
  endTime: string | null;
  metadata?: Record<string, unknown>;
  /** The active breakpoint: the node pauses when `field` equals `equals`. */
  breakpoint?: { field: string; equals: string } | null;
  /** What an operator last did to the node (e.g. PAUSED), separate from its status. */
  controlState?: string | null;
}

export interface WorkflowProgress {
  executionId: string;
  sessionId: string;
  workflowId: string;
  status: string;
  tasks: TaskProgress[];
  startTime: string | null;
  endTime: string | null;
  /** Latest operator control state (e.g. PAUSED), separate from the lifecycle status. */
  controlState?: string | null;
  /** The run that started this one as a sub-workflow, if any. */
  parentExecutionId?: string | null;
}

export interface LogEntry {
  executionId: string;
  pluginId: string;
  pluginName: string;
  stream: string | null;
  message: string;
  level: string | null;
  timestamp: string;
}

/** One event of an execution's result stream (what reaches its terminal nodes). */
export interface ResultEvent {
  kind: 'RESULT' | 'NODE_END' | 'EXECUTION_END';
  nodeId: string | null;
  sequence: number;
  payload: unknown;
  status: string | null;
  truncated: boolean;
  timestamp: string;
}

/** Node rendering status derived from a raw backend task status. */
export type NodeUiStatus =
  'completed' | 'running' | 'pending' | 'failed' | 'paused' | 'skipped';

/** Coarse execution status bucket derived from a raw backend execution status. */
export type ExecStatusCategory =
  | 'running'
  | 'success'
  | 'failure'
  | 'stopped'
  | 'paused'
  | 'pending'
  | 'unknown';
