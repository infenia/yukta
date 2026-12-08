// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.event;

import com.infenia.yukta.model.execution.NodeControlState;

/**
 * An operator changed the control state of a node.
 *
 * @param executionId the execution identifier
 * @param nodeId the node
 * @param state the new control state
 */
public record NodeControlStateEvent(String executionId, String nodeId, NodeControlState state)
    implements TrackerEvent {}
