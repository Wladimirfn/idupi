package main

import (
	"errors"
	"fmt"
	"net"
	"os"
	"strings"
)

// errKind turns an error into a short, privacy-safe label. Raw error text from
// the OS embeds absolute paths and user names, so the logger must not print it.
// The shell's own protocol errors (which carry only status codes) are kept
// because they are what an operator needs to debug the connection.
func errKind(err error) string {
	if err == nil {
		return "sin error"
	}
	msg := err.Error()
	for _, prefix := range []string{"desk stream:", "attachments:", "desk signals:"} {
		if strings.HasPrefix(msg, prefix) {
			return msg
		}
	}
	switch {
	case errors.Is(err, os.ErrNotExist):
		return "no existe"
	case errors.Is(err, os.ErrPermission):
		return "sin permiso"
	}
	var netErr net.Error
	if errors.As(err, &netErr) {
		return "red"
	}
	var pathErr *os.PathError
	if errors.As(err, &pathErr) {
		return "sistema de archivos"
	}
	return fmt.Sprintf("%T", err)
}
