package main

import (
	"strings"
	"testing"
)

func TestParseDictationLine(t *testing.T) {
	cases := []struct {
		line string
		kind string
		text string
		ok   bool
	}{
		{"P abre", "partial", "abre", true},
		{"F abre Brave.", "final", "abre Brave.", true},
		{"E TimeoutException", "error", "TimeoutException", true},
		{"  F  hola  mundo  ", "final", "hola mundo", true},
		{"R", "", "", false},
		{"X nada", "", "", false},
		{"P", "", "", false},
		{"F   ", "", "", false},
		{"", "", "", false},
	}
	for _, tc := range cases {
		kind, text, ok := parseDictationLine(tc.line)
		if kind != tc.kind || text != tc.text || ok != tc.ok {
			t.Errorf("parseDictationLine(%q) = (%q,%q,%v), want (%q,%q,%v)",
				tc.line, kind, text, ok, tc.kind, tc.text, tc.ok)
		}
	}
}

func TestCleanDictationTextCapsAndStripsControls(t *testing.T) {
	if got := cleanDictationText("a\x00b\nc\td"); got != "ab c d" {
		t.Fatalf("clean = %q", got)
	}
	long := strings.Repeat("x", dictationMaxChars+10)
	if got := cleanDictationText(long); len(got) != dictationMaxChars {
		t.Fatalf("length = %d, want %d", len(got), dictationMaxChars)
	}
}

func TestDictationErrorReasonTakesLastPlainLine(t *testing.T) {
	raw := "#< CLIXML\r\n<Objs Version=\"1.1\">\r\nException calling \"Run\"\r\n   line two  \r\n\r\n"
	if got := dictationErrorReason(raw); got != "line two" {
		t.Fatalf("reason = %q", got)
	}
	if got := dictationErrorReason("#< CLIXML\n<Objs></Objs>\n"); got != "" {
		t.Fatalf("clixml-only reason = %q", got)
	}
	long := strings.Repeat("y", 300)
	if got := dictationErrorReason(long); len([]rune(got)) != 200 {
		t.Fatalf("long reason length = %d", len([]rune(got)))
	}
}

func TestDictationHelperUsesLocalWhisperProtocol(t *testing.T) {
	source := dictationHelperSource
	for _, want := range []string{
		"faster_whisper",
		"WhisperModel",
		"webrtcvad",
		"sounddevice",
		`language="es"`,
		`emit("P "`,
		`emit("F "`,
		`emit("E `,
		`emit("R")`,
		"pause",
		"resume",
	} {
		if !strings.Contains(source, want) {
			t.Errorf("helper is missing %q", want)
		}
	}
	for _, forbidden := range []string{"Out-File", "Set-Content", "Invoke-WebRequest", "Start-Process"} {
		if strings.Contains(source, forbidden) {
			t.Errorf("helper must not contain %q", forbidden)
		}
	}
}
