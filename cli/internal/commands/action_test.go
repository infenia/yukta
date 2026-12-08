// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package commands

import (
	"errors"
	"strings"
	"testing"

	"com.infenia.yukta/go-cli/internal/client"
	"com.infenia.yukta/go-cli/internal/testutil"
)

func TestAction(t *testing.T) {
	spec := ActionSpec[string]{
		Use: "x <a>", Short: "s",
		Run: func(args []string) (string, error) {
			if args[0] == "bad" {
				return "", errors.New("boom")
			}
			return "resp-" + args[0], nil
		},
		Msg: func(resp string, args []string) string { return "done " + resp },
	}
	defer SetTestOutputFormat("table")

	run := func(format, arg string) (string, error) {
		SetTestOutputFormat(format)
		cmd := Action(spec)
		var err error
		out := testutil.Capture(t, func() { err = cmd.RunE(cmd, []string{arg}) })
		return out, err
	}

	if out, err := run("table", "a"); err != nil || strings.TrimSpace(out) != "done resp-a" {
		t.Errorf("table: %q %v", out, err)
	}
	if out, err := run("json", "a"); err != nil || strings.TrimSpace(out) != `"resp-a"` {
		t.Errorf("json: %q %v", out, err)
	}
	if _, err := run("table", "bad"); err == nil {
		t.Error("expected error from Run")
	}
}

func TestActionSaysWhatHeldCommandWaitsFor(t *testing.T) {
	defer SetTestOutputFormat("table")
	SetTestOutputFormat("table")
	for id, want := range map[string]string{"": "paused", "r1": "waits for approval in input request r1"} {
		cmd := Action(ActionSpec[client.WorkflowStartResponse]{
			Run: func([]string) (client.WorkflowStartResponse, error) {
				return client.WorkflowStartResponse{ApprovalRequestID: id}, nil
			},
			Msg: func(client.WorkflowStartResponse, []string) string { return "paused" },
		})
		out := testutil.Capture(t, func() { _ = cmd.RunE(cmd, nil) })
		if !strings.Contains(out, want) {
			t.Errorf("%q: %q", id, out)
		}
	}
}
