package main

import (
	"encoding/base64"
	"strings"
	"testing"
	"unicode/utf16"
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

func TestDictationScriptIsOfflineAndWritesNoFiles(t *testing.T) {
	script := dictationScript()
	for _, want := range []string{
		"System.Speech",
		"DictationGrammar",
		"SetInputToDefaultAudioDevice",
		"RecognizeAsync",
		"es-ES",
	} {
		if !strings.Contains(script, want) {
			t.Errorf("script is missing %q", want)
		}
	}
	for _, forbidden := range []string{"Out-File", "Set-Content", "Invoke-WebRequest", "Start-Process"} {
		if strings.Contains(script, forbidden) {
			t.Errorf("script must not contain %q", forbidden)
		}
	}
}

func TestEncodedDictationScriptIsUTF16LE(t *testing.T) {
	raw, err := base64.StdEncoding.DecodeString(encodedDictationScript())
	if err != nil {
		t.Fatal(err)
	}
	if len(raw)%2 != 0 {
		t.Fatalf("odd byte length %d", len(raw))
	}
	units := make([]uint16, 0, len(raw)/2)
	for index := 0; index+1 < len(raw); index += 2 {
		units = append(units, uint16(raw[index])|uint16(raw[index+1])<<8)
	}
	if got := string(utf16.Decode(units)); got != dictationScript() {
		t.Fatal("encoded script does not round trip")
	}
}
