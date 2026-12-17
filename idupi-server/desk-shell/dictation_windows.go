//go:build windows

package main

import (
	"bufio"
	"encoding/json"
	"io"
	"os/exec"
	"syscall"
)

// dictationProcess is the one recognizer child. It is killed by Detener, by a
// new turn and by the panic stop; no audio is ever written to disk.
type dictationProcess struct {
	cmd     *exec.Cmd
	stopped bool
}

func (a *app) startDictation() {
	a.dictationMu.Lock()
	if a.dictation != nil {
		a.dictationMu.Unlock()
		return
	}
	cmd := exec.Command(
		"powershell.exe",
		"-NoProfile",
		"-NonInteractive",
		"-ExecutionPolicy", "Bypass",
		"-EncodedCommand", encodedDictationScript(),
	)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		a.dictationMu.Unlock()
		a.evalDictation("error", "no pude iniciar el dictado")
		return
	}
	if err := cmd.Start(); err != nil {
		a.dictationMu.Unlock()
		a.evalDictation("error", "no pude iniciar el dictado")
		return
	}
	proc := &dictationProcess{cmd: cmd}
	a.dictation = proc
	a.dictationMu.Unlock()
	a.logf("dictado: escuchando")
	go a.readDictation(proc, stdout)
}

// readDictation forwards partials and the first final to the panel, then ends
// the recognizer so one press is one phrase.
func (a *app) readDictation(proc *dictationProcess, stdout io.ReadCloser) {
	scanner := bufio.NewScanner(stdout)
	scanner.Buffer(make([]byte, 0, 4096), 64*1024)
	for scanner.Scan() {
		kind, text, ok := parseDictationLine(scanner.Text())
		if !ok {
			continue
		}
		a.evalDictation(kind, text)
		if kind == "final" {
			a.dictationMu.Lock()
			proc.stopped = true
			a.dictationMu.Unlock()
			if proc.cmd.Process != nil {
				_ = proc.cmd.Process.Kill()
			}
			break
		}
	}
	_ = proc.cmd.Wait()
	a.dictationMu.Lock()
	stopped := proc.stopped
	if a.dictation == proc {
		a.dictation = nil
	}
	a.dictationMu.Unlock()
	if !stopped {
		a.evalDictation("error", "el dictado se detuvo")
	}
	a.logf("dictado: terminado")
}

// stopDictation is safe to call repeatedly and from any thread.
func (a *app) stopDictation() {
	a.dictationMu.Lock()
	proc := a.dictation
	if proc != nil {
		proc.stopped = true
	}
	a.dictationMu.Unlock()
	if proc != nil && proc.cmd.Process != nil {
		_ = proc.cmd.Process.Kill()
	}
	a.evalDictation("stopped", "")
}

// evalDictation pushes one state line into the page. The payload is a JSON
// object literal, never owner text interpolated into code.
func (a *app) evalDictation(kind, text string) {
	if a.panel == nil {
		return
	}
	payload, err := json.Marshal(map[string]string{"kind": kind, "text": text})
	if err != nil {
		return
	}
	a.panel.evalDictation(string(payload))
}
