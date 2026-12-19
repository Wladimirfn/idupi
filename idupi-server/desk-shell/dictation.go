package main

// Pure pieces of desktop dictation (WP-07B): the local recognizer script, its
// encoded form and the stdout line parser. No Win32 call lives here, so the
// rules are tested on any platform.

import (
	_ "embed"
	"strings"
)

// dictationMaxChars bounds one recognized phrase before it reaches the panel.
const dictationMaxChars = 2000

// dictationHelperSource is the Python STT helper (faster-whisper + WebRTC VAD)
// embedded into the shell and written to the data directory at startup. It
// writes only protocol lines to stdout: R, P <partial>, F <final>, E <reason>.
//
//go:embed stt/stt_helper.py
var dictationHelperSource string

// parseDictationLine reads one recognizer line. Unknown or empty lines are
// ignored instead of reaching the panel.
func parseDictationLine(line string) (kind, text string, ok bool) {
	line = strings.TrimSpace(line)
	if len(line) < 3 {
		return "", "", false
	}
	switch line[0] {
	case 'P':
		kind = "partial"
	case 'F':
		kind = "final"
	case 'E':
		kind = "error"
	default:
		return "", "", false
	}
	text = cleanDictationText(line[1:])
	if text == "" {
		return "", "", false
	}
	return kind, text, true
}

// dictationErrorReason extracts the last non-empty stderr line (a PowerShell
// error or recognizer failure) as a short readable reason for the panel.
func dictationErrorReason(raw string) string {
	raw = strings.ReplaceAll(raw, "\r\n", "\n")
	lines := strings.Split(raw, "\n")
	for index := len(lines) - 1; index >= 0; index-- {
		line := strings.TrimSpace(lines[index])
		if marker := `<S S="Error">`; strings.Contains(line, marker) {
			rest := line[strings.Index(line, marker)+len(marker):]
			if end := strings.Index(rest, "</S>"); end >= 0 {
				rest = rest[:end]
			}
			line = rest
		}
		line = strings.NewReplacer("&lt;", "<", "&gt;", ">", "&amp;", "&", "&quot;", `"`, "&#39;", "'").Replace(line)
		line = cleanDictationText(line)
		if line == "" || strings.HasPrefix(line, "#< CLIXML") || strings.HasPrefix(line, "<Objs") {
			continue
		}
		runes := []rune(line)
		if len(runes) > 200 {
			line = string(runes[:200])
		}
		return line
	}
	return ""
}

// cleanDictationText drops control characters and caps the length.
func cleanDictationText(raw string) string {
	text := strings.Map(func(r rune) rune {
		if r == '\n' || r == '\t' {
			return ' '
		}
		if r < 0x20 || r == 0x7f {
			return -1
		}
		return r
	}, raw)
	text = strings.Join(strings.Fields(text), " ")
	if len(text) > dictationMaxChars {
		text = text[:dictationMaxChars]
	}
	return text
}
