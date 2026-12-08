// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package session

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"com.infenia.yukta/go-cli/internal/client"
)

func TestDataCommandsHitExpectedPaths(t *testing.T) {
	var path string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		path = r.URL.EscapedPath()
		if strings.HasSuffix(path, "/graph") {
			_, _ = w.Write([]byte(`{"data":{"ok":true}}`))
			return
		}
		_, _ = w.Write([]byte(`{"data":{"items":[{"ok":true}]}}`)) // the list endpoints are paged arrays
	}))
	defer srv.Close()
	c := client.NewClient(srv.URL)

	tests := []struct {
		args []string
		want string
	}{
		{[]string{"summaries"}, "/api/v1/sessions/summaries"},
		{[]string{"workflow", "graph", "s1", "w/1"}, "/api/v1/sessions/s1/workflows/w%2F1/graph"},
		{[]string{"workflow", "executions", "s1", "w1"}, "/api/v1/sessions/s1/workflows/w1/executions"},
	}
	for _, tt := range tests {
		path = ""
		cmd := SessionCmd(c)
		cmd.SetArgs(tt.args)
		if err := cmd.Execute(); err != nil {
			t.Fatalf("%v: %v", tt.args, err)
		}
		if path != tt.want {
			t.Errorf("%v: got path %q, want %q", tt.args, path, tt.want)
		}
	}
}

func TestDataCmd_propagatesError(t *testing.T) {
	cmd := dataCmd("x", "x", 0, func([]string) (any, error) { return nil, errors.New("boom") })
	if err := cmd.RunE(cmd, nil); err == nil {
		t.Fatal("expected error")
	}
}
