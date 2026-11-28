// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package conversations

import (
	"context"
	"errors"
	"io"
	"strings"
	"testing"
)

func TestScannerLinesReadsLinesAndSaysWhenItIsOver(t *testing.T) {
	lines := newLines(strings.NewReader("one\ntwo"))
	for _, want := range []string{"one", "two"} {
		if got, err := lines.ReadLine(); err != nil || got != want {
			t.Errorf("got %q, %v", got, err)
		}
	}
	if _, err := lines.ReadLine(); !errors.Is(err, io.EOF) {
		t.Errorf("err = %v", err)
	}
	bad := newLines(errReader{})
	if _, err := bad.ReadLine(); err == nil || errors.Is(err, io.EOF) {
		t.Errorf("a read error must show: %v", err)
	}
}

type errReader struct{}

func (errReader) Read([]byte) (int, error) { return 0, errors.New("broken") }

func TestAttachStopsReadingWhenTheInputEnds(t *testing.T) {
	s := &server{t: t, done: func() bool { return true }}
	s.streams = []string{sse(1, "conversation", conv1)}
	a := &attacher{c: s.client(), out: io.Discard, interactive: true, byID: map[string]*agentView{}}

	if err := a.run(context.Background(), "e1", newLines(strings.NewReader(""))); err != nil {
		t.Fatal(err)
	}
}
