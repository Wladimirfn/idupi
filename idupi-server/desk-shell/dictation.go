package main

// Pure pieces of desktop dictation (WP-07B): the local recognizer script, its
// encoded form and the stdout line parser. No Win32 call lives here, so the
// rules are tested on any platform.

import (
	"encoding/base64"
	"strings"
	"unicode/utf16"
)

// dictationMaxChars bounds one recognized phrase before it reaches the panel.
const dictationMaxChars = 2000

// dictationScript runs the offline Windows recognizer (System.Speech) with the
// installed Spanish culture. It writes only to stdout: no file, no network, no
// audio saved anywhere. Lines are "P <partial>", "F <final>" or "E <reason>".
func dictationScript() string {
	return `Add-Type -AssemblyName System.Speech
$engine = $null
try {
  $culture = [System.Globalization.CultureInfo]::GetCultureInfo("es-ES")
  $engine = New-Object System.Speech.Recognition.SpeechRecognitionEngine($culture)
} catch {
  $engine = New-Object System.Speech.Recognition.SpeechRecognitionEngine
}
$engine.LoadGrammar((New-Object System.Speech.Recognition.DictationGrammar))
$engine.SetInputToDefaultAudioDevice()
$engine.add_SpeechHypothesized({ param($s, $e) [Console]::Out.WriteLine("P " + $e.Result.Text); [Console]::Out.Flush() })
$engine.add_SpeechRecognized({ param($s, $e) [Console]::Out.WriteLine("F " + $e.Result.Text); [Console]::Out.Flush() })
try {
  $engine.RecognizeAsync([System.Speech.Recognition.RecognizeMode]::Multiple)
} catch {
  [Console]::Out.WriteLine("E " + $_.Exception.GetType().Name)
  [Console]::Out.Flush()
  exit 1
}
while ($true) { Start-Sleep -Milliseconds 200 }`
}

// encodedDictationScript is UTF-16LE base64, the only quoting-safe form for
// powershell.exe -EncodedCommand.
func encodedDictationScript() string {
	units := utf16.Encode([]rune(dictationScript()))
	buf := make([]byte, 0, len(units)*2)
	for _, unit := range units {
		buf = append(buf, byte(unit), byte(unit>>8))
	}
	return base64.StdEncoding.EncodeToString(buf)
}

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
