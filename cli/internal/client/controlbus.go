// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package client

import (
	"encoding/json"
	"fmt"
	"net/url"
)

// SendCommand sends a command to a specific node in a workflow.
// The command payload is provided as raw JSON bytes.
// The response is a generic map since Message<?> is dynamically typed on the Java side.
// executionID may be empty when the session has one live run of the workflow.
func (c *Client) SendCommand(sessionID, workflowID, executionID, nodeID string, commandPayloadJSON []byte) (map[string]interface{}, error) {
	if sessionID == "" {
		return nil, fmt.Errorf("sessionID cannot be empty")
	}
	if workflowID == "" {
		return nil, fmt.Errorf("workflowID cannot be empty")
	}
	if nodeID == "" {
		return nil, fmt.Errorf("nodeID cannot be empty")
	}
	if len(commandPayloadJSON) == 0 {
		return nil, fmt.Errorf("commandPayloadJSON cannot be empty")
	}

	path := apiPath("/api/v1/sessions/%s/workflows/%s/nodes/%s/commands", sessionID, workflowID, nodeID)
	if executionID != "" {
		path += "?executionId=" + url.QueryEscape(executionID)
	}
	req, err := c.newRequestWithBody("POST", path, commandPayloadJSON)
	if err != nil {
		return nil, err
	}

	body, err := c.doRequest(req)
	if err != nil {
		return nil, err
	}

	// Parse the response: {"data": {...}}
	var response struct {
		Data map[string]interface{} `json:"data"`
	}

	if err := json.Unmarshal(body, &response); err != nil {
		return nil, fmt.Errorf("failed to unmarshal response: %w", err)
	}

	return response.Data, nil
}
