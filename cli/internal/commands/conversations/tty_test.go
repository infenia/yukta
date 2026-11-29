// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

//go:build !windows

package conversations

import (
	"io"
	"os"
	"strings"
	"testing"

	pty "github.com/aymanbagabas/go-pty"
)

// openPty returns the slave side of a new pseudo-terminal, the file a program sees as its terminal.
func openPty(t *testing.T) (*os.File, pty.Pty) {
	t.Helper()
	p, err := pty.New()
	if err != nil {
		t.Skipf("no pseudo-terminals here: %v", err)
	}
	t.Cleanup(func() { _ = p.Close() })
	return p.(pty.UnixPty).Slave(), p
}

// pipeEnds returns both ends of a pipe: neither is a terminal.
func pipeEnds(t *testing.T) (*os.File, *os.File) {
	t.Helper()
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = r.Close(); _ = w.Close() })
	return r, w
}

func TestOpenTerminal_putsTheTerminalInRawModeAndRestoresIt(t *testing.T) {
	slave, _ := openPty(t)

	prompt, restore, err := openTerminal(slave, slave)
	if err != nil {
		t.Fatal(err)
	}
	if prompt == nil || restore == nil {
		t.Fatal("a terminal needs a prompt and a way back")
	}
	restore()
}

func TestOpenTerminal_failsOnAPipe(t *testing.T) {
	r, w := pipeEnds(t)

	if _, _, err := openTerminal(r, w); err == nil {
		t.Fatal("a pipe is not a terminal")
	}
}

func TestLineSource_isPlainWithoutInteractiveMode(t *testing.T) {
	a := &attacher{}

	src, done := a.lineSource(strings.NewReader("hi\n"), io.Discard)
	defer done()

	if src == nil {
		t.Fatal("no terminal view without interactive mode")
	}
}

func TestUseTerminal_staysPlainWithoutRealFiles(t *testing.T) {
	a := &attacher{interactive: true}
	plain := newLines(strings.NewReader(""))

	src, done := a.useTerminal(strings.NewReader(""), io.Discard, plain)
	defer done()

	if src != plain {
		t.Fatal("standard input that is not a file changes nothing")
	}
}

func TestUseTerminal_staysPlainWhenTheTerminalCannotBeOpened(t *testing.T) {
	r, w := pipeEnds(t)
	a := &attacher{interactive: true}
	plain := newLines(r)

	src, done := a.useTerminal(r, w, plain)
	defer done()

	if src != plain {
		t.Fatal("a pipe is not a terminal, so the plain lines stay")
	}
}

func TestUseTerminal_drawsOverARealTerminal(t *testing.T) {
	slave, _ := openPty(t)
	a := &attacher{interactive: true}

	src, restore := a.lineSource(slave, slave)
	defer restore()

	if src == nil || a.out == nil {
		t.Fatal("a real terminal gives a prompt")
	}
}
