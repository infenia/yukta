// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package client

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
)

// metaPath answers with the versions of the server, without a key.
const metaPath = "/api/v1/meta"

// mismatch explains a refused call by the versions of the two sides, or returns "". It asks the
// server only after an answer that a wrong version can cause, so a call that works costs nothing.
func (c *Client) mismatch(req *http.Request, status int) string {
	switch status {
	case http.StatusBadRequest, http.StatusNotFound, http.StatusMethodNotAllowed:
	default:
		return ""
	}
	ask, err := http.NewRequestWithContext(req.Context(), http.MethodGet, strings.TrimRight(c.BaseURL, "/")+metaPath, nil)
	if err != nil {
		return ""
	}
	resp, err := c.HTTPClient.Do(ask)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	var meta struct {
		Data struct {
			ServerVersion    string `json:"serverVersion"`
			MinClientVersion string `json:"minClientVersion"`
		} `json:"data"`
	}
	body, _ := io.ReadAll(resp.Body) // a cut body does not decode
	if resp.StatusCode == http.StatusNotFound {
		return "the server has no /api/v1: use the yukta-cli of the server's release"
	}
	if resp.StatusCode != http.StatusOK || json.Unmarshal(body, &meta) != nil {
		return ""
	}
	if c.Version == "" || c.Version == "dev" || !older(c.Version, meta.Data.MinClientVersion) {
		return ""
	}
	return fmt.Sprintf("server %s needs yukta-cli %s or later, this is %s", meta.Data.ServerVersion, meta.Data.MinClientVersion, c.Version)
}

// older tells whether release a comes before b, both like 1.2.3 or 0.1.0-alpha.6. A part that is
// missing in a "-alpha.6" tail means the release itself, which comes after its pre-releases.
func older(a, b string) bool {
	coreA, preA, _ := strings.Cut(a, "-")
	coreB, preB, _ := strings.Cut(b, "-")
	if coreA != coreB {
		return lessParts(coreA, coreB)
	}
	if preA == "" || preB == "" {
		return preA != "" && preB == ""
	}
	return lessParts(preA, preB)
}

// lessParts compares dotted parts in turn: numbers by value, anything else as text.
func lessParts(a, b string) bool {
	pa, pb := strings.Split(a, "."), strings.Split(b, ".")
	for i := 0; i < len(pa) && i < len(pb); i++ {
		if pa[i] == pb[i] {
			continue
		}
		na, errA := strconv.Atoi(pa[i])
		nb, errB := strconv.Atoi(pb[i])
		if errA == nil && errB == nil {
			return na < nb
		}
		return pa[i] < pb[i]
	}
	return len(pa) < len(pb)
}
