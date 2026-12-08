// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package client

import (
	"encoding/json"
	"fmt"
	"net/url"
	"strings"
)

// separator joins a query parameter to a path that may already carry a query.
func separator(path string) string {
	if strings.Contains(path, "?") {
		return "&"
	}
	return "?"
}

// page is one page of a list endpoint; NextCursor is empty on the last.
type page struct {
	Items      []json.RawMessage `json:"items"`
	NextCursor string            `json:"nextCursor"`
}

// getPage GETs one page of a list endpoint.
func (c *Client) getPage(path string) (page, error) {
	var response struct {
		Data page `json:"data"`
	}
	req, err := c.newRequest("GET", path)
	if err != nil {
		return page{}, err
	}
	body, err := c.doRequest(req)
	if err != nil {
		return page{}, err
	}
	if err := json.Unmarshal(body, &response); err != nil {
		return page{}, fmt.Errorf("failed to unmarshal response: %w", err)
	}
	return response.Data, nil
}

// getItems returns the items of one page of a list endpoint as they are.
func (c *Client) getItems(path string) (any, error) {
	data, err := c.getData(path)
	if list, ok := data.(map[string]any); ok {
		return list["items"], err
	}
	return data, err
}

// maxPages stops a server that keeps announcing a next page.
const maxPages = 10000

// getPages GETs a list endpoint and follows nextCursor until the last page, so a list is never
// silently cut at the server's page size. It returns the items in order.
func (c *Client) getPages(path string) ([]json.RawMessage, error) {
	var items []json.RawMessage
	cursor := ""
	for n := 0; n < maxPages; n++ {
		pagePath := path
		if cursor != "" {
			pagePath += separator(path) + "cursor=" + url.QueryEscape(cursor)
		}
		got, err := c.getPage(pagePath)
		if err != nil {
			return nil, err
		}
		items = append(items, got.Items...)
		if got.NextCursor == "" {
			return items, nil
		}
		if got.NextCursor == cursor {
			return nil, fmt.Errorf("%s: server repeats cursor %q", path, cursor)
		}
		cursor = got.NextCursor
	}
	return nil, fmt.Errorf("%s: more than %d pages", path, maxPages)
}

// getAll is getPages decoded into a slice of T.
func getAll[T any](c *Client, path string) ([]T, error) {
	raw, err := c.getPages(path)
	if err != nil {
		return nil, err
	}
	return decode[T](raw)
}

// getSome is one page decoded into a slice of T, and the cursor of the next.
func getSome[T any](c *Client, path string) ([]T, string, error) {
	got, err := c.getPage(path)
	if err != nil {
		return nil, "", err
	}
	out, err := decode[T](got.Items)
	return out, got.NextCursor, err
}

func decode[T any](raw []json.RawMessage) ([]T, error) {
	out := make([]T, 0, len(raw))
	for _, r := range raw {
		var v T
		if err := json.Unmarshal(r, &v); err != nil {
			return nil, fmt.Errorf("failed to unmarshal response: %w", err)
		}
		out = append(out, v)
	}
	return out, nil
}
