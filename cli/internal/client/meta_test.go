// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package client

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestARefusedCallNamesAVersionMismatch(t *testing.T) {
	const meta = `{"data":{"serverVersion":"2.0.0","apiVersion":1,"minClientVersion":"1.5.0"}}`
	for name, tc := range map[string]struct {
		version, body string
		status, meta  int
		want          string
	}{
		"old server":      {"1.0.0", "", 404, 404, "the server has no /api/v1"},
		"old client":      {"1.0.0", meta, 400, 200, "server 2.0.0 needs yukta-cli 1.5.0 or later, this is 1.0.0"},
		"fits":            {"1.5.0", meta, 405, 200, ""},
		"dev build":       {"dev", meta, 404, 200, ""},
		"no JSON":         {"1.0.0", "<html>", 404, 200, ""},
		"meta fails":      {"1.0.0", meta, 404, 500, ""},
		"not its meaning": {"1.0.0", meta, 409, 200, ""},
	} {
		t.Run(name, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.URL.Path == metaPath {
					w.WriteHeader(tc.meta)
					_, _ = w.Write([]byte(tc.body))
					return
				}
				w.WriteHeader(tc.status)
				_, _ = w.Write([]byte("no"))
			}))
			defer srv.Close()
			c := NewClient(srv.URL)
			c.Version = tc.version
			_, err := c.GetSessions()
			if err == nil || !strings.HasSuffix(err.Error(), "no") && tc.want == "" || !strings.Contains(err.Error(), tc.want) {
				t.Errorf("got %v, want %q", err, tc.want)
			}
		})
	}
}

func TestMismatchStaysSilentWhenTheServerCannotBeAsked(t *testing.T) {
	req := httptest.NewRequest("GET", "/", nil)
	for _, base := range []string{"http://127.0.0.1:1", "http://bad host"} {
		if got := NewClient(base).mismatch(req, 404); got != "" {
			t.Errorf("%s: %q", base, got)
		}
	}
}

func TestOlder(t *testing.T) {
	order := []string{"0.1.0-alpha.5", "0.1.0-alpha.6", "0.1.0-alpha.10", "0.1.0-beta", "0.1.0-beta.1", "0.1.0", "0.2.0", "0.10.0"}
	for i, a := range order {
		for j, b := range order {
			if older(a, b) != (i < j) {
				t.Errorf("older(%s, %s) = %v", a, b, older(a, b))
			}
		}
	}
}
