//go:build windows

package main

import (
	"bufio"
	"encoding/json"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sync"
	"syscall"
)

// dictationProcess is the one local recognizer child. It is killed by Detener,
// by a new turn and by the panic stop; no audio is ever written to disk.
type dictationProcess struct {
	cmd        *exec.Cmd
	stopped    bool
	continuous bool

	stdinMu sync.Mutex
	stdin   io.WriteCloser

	errMu   sync.Mutex
	errTail []byte
}

func (p *dictationProcess) appendStderr(chunk []byte) {
	p.errMu.Lock()
	defer p.errMu.Unlock()
	p.errTail = append(p.errTail, chunk...)
	if len(p.errTail) > 2048 {
		p.errTail = p.errTail[len(p.errTail)-2048:]
	}
}

func (p *dictationProcess) stderrText() string {
	p.errMu.Lock()
	defer p.errMu.Unlock()
	return string(p.errTail)
}

func (p *dictationProcess) command(line string) {
	p.stdinMu.Lock()
	defer p.stdinMu.Unlock()
	if p.stdin == nil {
		return
	}
	_, _ = io.WriteString(p.stdin, line+"\n")
}

// dictationHelperPath writes the embedded Python helper into the shell data
// directory so the recognizer does not depend on the process working dir.
func (a *app) dictationHelperPath() (string, error) {
	dir := a.cfg.DataDir
	if dir == "" {
		dir = os.TempDir()
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "", err
	}
	path := filepath.Join(dir, "idupi-stt.py")
	if err := os.WriteFile(path, []byte(dictationHelperSource), 0o644); err != nil {
		return "", err
	}
	return path, nil
}

func pythonCommand() (string, []string) {
	for _, name := range []string{"python", "python3"} {
		if path, err := exec.LookPath(name); err == nil {
			return path, nil
		}
	}
	if path, err := exec.LookPath("py"); err == nil {
		return path, []string{"-3"}
	}
	return "", nil
}

// startDictation launches the local recognizer. In continuous mode (Live) the
// child stays alive across finals so the microphone never restarts between
// turns; the owner's stop still kills it.
func (a *app) startDictation(continuous bool) {
	a.dictationMu.Lock()
	if a.dictation != nil {
		if continuous {
			a.dictation.continuous = true
		}
		a.dictationMu.Unlock()
		return
	}
	python, args := pythonCommand()
	if python == "" {
		a.dictationMu.Unlock()
		a.evalDictation("error", "no encontré Python para el dictado")
		return
	}
	script, err := a.dictationHelperPath()
	if err != nil {
		a.dictationMu.Unlock()
		a.evalDictation("error", "no pude preparar el dictado")
		return
	}
	args = append(args, "-u", script)
	cmd := exec.Command(python, args...)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	cmd.Env = append(os.Environ(), "PYTHONIOENCODING=utf-8", "PYTHONUNBUFFERED=1")
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		a.dictationMu.Unlock()
		a.evalDictation("error", "no pude iniciar el dictado")
		return
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		a.dictationMu.Unlock()
		a.evalDictation("error", "no pude iniciar el dictado")
		return
	}
	stdin, err := cmd.StdinPipe()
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
	proc := &dictationProcess{cmd: cmd, continuous: continuous, stdin: stdin}
	a.dictation = proc
	a.dictationMu.Unlock()
	a.logf("dictado: escuchando continuo=%t", continuous)
	go a.readDictation(proc, stdout, stderr)
}

// readDictation forwards partials and finals to the panel. A one-shot
// dictation ends on its first final; continuous mode keeps reading until the
// owner stops it or the recognizer fails.
func (a *app) readDictation(proc *dictationProcess, stdout, stderr io.ReadCloser) {
	var errWG sync.WaitGroup
	errWG.Add(1)
	go func() {
		defer errWG.Done()
		buf := make([]byte, 512)
		for {
			n, err := stderr.Read(buf)
			if n > 0 {
				proc.appendStderr(buf[:n])
			}
			if err != nil {
				return
			}
		}
	}()

	scanner := bufio.NewScanner(stdout)
	scanner.Buffer(make([]byte, 0, 4096), 64*1024)
	reportedError := false
	for scanner.Scan() {
		kind, text, ok := parseDictationLine(scanner.Text())
		if !ok {
			continue
		}
		if kind == "error" {
			reportedError = true
			a.dictationMu.Lock()
			proc.stopped = true
			a.dictationMu.Unlock()
			if proc.cmd.Process != nil {
				_ = proc.cmd.Process.Kill()
			}
			a.evalDictation("error", text)
			break
		}
		a.evalDictation(kind, text)
		if kind == "final" {
			a.dictationMu.Lock()
			continuous := proc.continuous
			a.dictationMu.Unlock()
			if !continuous {
				a.dictationMu.Lock()
				proc.stopped = true
				a.dictationMu.Unlock()
				if proc.cmd.Process != nil {
					_ = proc.cmd.Process.Kill()
				}
				break
			}
		}
	}

	a.dictationMu.Lock()
	stopped := proc.stopped
	continuous := proc.continuous
	a.dictationMu.Unlock()
	if !stopped && !reportedError && proc.cmd.Process != nil {
		_ = proc.cmd.Process.Kill()
	}
	_ = proc.cmd.Wait()
	errWG.Wait()
	a.dictationMu.Lock()
	if a.dictation == proc {
		a.dictation = nil
	}
	a.dictationMu.Unlock()
	if !stopped && !reportedError {
		reason := dictationErrorReason(proc.stderrText())
		if reason == "" {
			reason = "el dictado se detuvo"
		}
		a.evalDictation("error", reason)
		a.logf("dictado: error continuo=%t", continuous)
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

// pauseDictation tells the recognizer to ignore audio while the answer is
// prepared or spoken, so it cannot transcribe its own voice from the speakers.
func (a *app) pauseDictation() {
	a.dictationMu.Lock()
	proc := a.dictation
	a.dictationMu.Unlock()
	if proc != nil {
		proc.command("pause")
	}
}

func (a *app) resumeDictation() {
	a.dictationMu.Lock()
	proc := a.dictation
	a.dictationMu.Unlock()
	if proc != nil {
		proc.command("resume")
	}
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
