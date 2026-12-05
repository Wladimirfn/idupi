package main

import (
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// logger appends short operational lines (kinds, counts, timings, redacted
// URLs) to the shell log. It never receives prompts, file names, notification
// text or the bearer token, and it rotates itself at 1 MB.
type logger struct {
	mu   sync.Mutex
	file *os.File
}

const logMaxBytes = 1 << 20

func newLogger(path string) *logger {
	l := &logger{}
	if path == "" {
		return l
	}
	_ = os.MkdirAll(filepath.Dir(path), 0o755)
	if info, err := os.Stat(path); err == nil && info.Size() > logMaxBytes {
		_ = os.Rename(path, path+".1")
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o644)
	if err == nil {
		l.file = f
	}
	return l
}

func (l *logger) printf(format string, args ...any) {
	if l == nil {
		return
	}
	line := fmt.Sprintf("%s %s\n", time.Now().Format("2006-01-02 15:04:05"), fmt.Sprintf(format, args...))
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.file != nil {
		_, _ = l.file.WriteString(line)
	}
}

func (l *logger) close() {
	if l == nil {
		return
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.file != nil {
		_ = l.file.Close()
		l.file = nil
	}
}
