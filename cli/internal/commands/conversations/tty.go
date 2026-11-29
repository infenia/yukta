// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

package conversations

import (
	"io"
	"os"

	"golang.org/x/term"
)

// The glue to a real terminal. The tests run it on a pseudo-terminal (tty_test.go).

// stdio joins a terminal's input and output into the one value term.NewTerminal reads and writes.
type stdio struct {
	io.Reader
	io.Writer
}

// openTerminal puts the terminal in raw mode and returns a prompt that draws agent output above the
// line being typed, and the function that sets the terminal back.
func openTerminal(in, out *os.File) (*term.Terminal, func(), error) {
	state, err := term.MakeRaw(int(in.Fd()))
	if err != nil {
		return nil, nil, err
	}
	restore := func() { _ = term.Restore(int(in.Fd()), state) }
	return term.NewTerminal(stdio{in, out}, "> "), restore, nil
}

// lineSource is where the lines of the person come from: the terminal prompt when attach is
// interactive and there is a real terminal, else the plain input.
func (a *attacher) lineSource(in io.Reader, out io.Writer) (lineSource, func()) {
	plain := newLines(in)
	if !a.interactive {
		return plain, func() {}
	}
	return a.useTerminal(in, out, plain)
}

// useTerminal switches attach to the person's own terminal: a prompt with line editing that agent
// output is drawn above. Without a real terminal it changes nothing.
func (a *attacher) useTerminal(in io.Reader, out io.Writer, plain lineSource) (lineSource, func()) {
	inFile, inOK := in.(*os.File)
	outFile, outOK := out.(*os.File)
	if !inOK || !outOK {
		return plain, func() {}
	}
	prompt, restore, err := openTerminal(inFile, outFile)
	if err != nil {
		return plain, func() {}
	}
	a.out = prompt
	return prompt, restore
}
