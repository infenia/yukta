// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package client

import (
	"bytes"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestDeprecatedEndpoint_warnsOncePerPath(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/api/v1/plugins" {
			w.Header().Set("Deprecation", "@1796515200")
			w.Header().Set("Sunset", "Sat, 5 Jun 2027 00:00:00 GMT")
			w.Header().Add("Link", `</docs>; rel="deprecation", </api/v2/new>; rel="successor-version"`)
		}
		_, _ = w.Write([]byte(`{}`))
	}))
	defer server.Close()

	var out bytes.Buffer
	c := NewClient(server.URL)
	c.Warnings = &out
	for _, path := range []string{"/api/v1/plugins", "/api/v1/plugins", "/api/v1/sessions"} {
		req, _ := c.newRequest("GET", path)
		if _, err := c.doRequest(req); err != nil {
			t.Fatal(err)
		}
	}

	want := "warning: GET /api/v1/plugins is deprecated, removed after Sat, 5 Jun 2027 00:00:00 GMT;" +
		" the server names /api/v2/new as its successor; upgrade yukta-cli\n"
	if out.String() != want {
		t.Fatalf("got %q, want %q", out.String(), want)
	}
}

func TestDeprecatedEndpoint_withoutSunsetOrSuccessor_stillWarns(t *testing.T) {
	var out bytes.Buffer
	c := &Client{Warnings: &out}
	req := httptest.NewRequest("POST", "http://x/api/bare", nil)
	c.warnDeprecated(&http.Response{Header: http.Header{"Deprecation": {"@1"}}, Request: req})

	if got := out.String(); got != "warning: POST /api/bare is deprecated; upgrade yukta-cli\n" {
		t.Fatalf("got %q", got)
	}
}

func TestDeprecatedEndpoint_edgeCases(t *testing.T) {
	// no request to name: nothing to say
	(&Client{}).warnDeprecated(&http.Response{Header: http.Header{"Deprecation": {"@1"}}})
	// no writer set: goes to stderr without failing
	req := httptest.NewRequest("GET", "http://x/api/stderr-only", nil)
	(&Client{}).warnDeprecated(&http.Response{Header: http.Header{"Deprecation": {"@1"}}, Request: req})

	if got := successor([]string{`</a>; rel="deprecation"`, "no-params"}); got != "" {
		t.Fatalf("successor = %q, want none", got)
	}
	if got := successor([]string{`<x>; rel="deprecation"`, ` </b> ; rel="successor-version"`}); !strings.HasSuffix(got, "/b") {
		t.Fatalf("successor = %q", got)
	}
}
