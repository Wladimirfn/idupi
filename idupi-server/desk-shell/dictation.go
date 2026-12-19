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
// installed Spanish culture. The event loop lives in C#: PowerShell scriptblock
// handlers never run while the pipeline sleeps, so the old add_* version
// produced no partials or finals. It writes only to stdout: no file, no
// network, no audio saved anywhere. Lines are "R" (ready), "P <partial>",
// "F <final>" or "E <reason>".
func dictationScript() string {
	return `$ErrorActionPreference = "Stop"
$source = @'
using System;
using System.Globalization;
using System.Speech.Recognition;
using System.Threading;

public static class IDUPIDictation {
    static readonly object Gate = new object();
    static void Emit(string line) {
        lock (Gate) {
            Console.WriteLine(line);
            Console.Out.Flush();
        }
    }
    static string OneLine(string value) {
        if (value == null) return "";
        return value.Replace('\r', ' ').Replace('\n', ' ').Trim();
    }
    public static int Run() {
        try {
            SpeechRecognitionEngine engine;
            try {
                engine = new SpeechRecognitionEngine(new CultureInfo("es-ES"));
            } catch {
                engine = new SpeechRecognitionEngine();
            }
            engine.LoadGrammar(new DictationGrammar());
            engine.SetInputToDefaultAudioDevice();
            engine.InitialSilenceTimeout = TimeSpan.FromSeconds(15);
            engine.BabbleTimeout = TimeSpan.FromSeconds(15);
            engine.EndSilenceTimeout = TimeSpan.FromMilliseconds(650);
            engine.EndSilenceTimeoutAmbiguous = TimeSpan.FromMilliseconds(850);
            engine.SpeechHypothesized += (s, e) => {
                try {
                    if (e.Result != null && !string.IsNullOrEmpty(e.Result.Text)) Emit("P " + OneLine(e.Result.Text));
                } catch { }
            };
            engine.SpeechRecognized += (s, e) => {
                try {
                    if (e.Result != null && !string.IsNullOrEmpty(e.Result.Text)) Emit("F " + OneLine(e.Result.Text));
                } catch { }
            };
            engine.RecognizeCompleted += (s, e) => {
                string reason = e.Error != null ? e.Error.GetType().Name : (e.Cancelled ? "cancelled" : "stopped");
                Emit("E " + reason);
            };
            engine.RecognizeAsync(RecognizeMode.Multiple);
            Emit("R");
            Thread.Sleep(Timeout.Infinite);
            return 0;
        } catch (Exception ex) {
            Emit("E " + ex.GetType().Name + ": " + OneLine(ex.Message));
            return 1;
        }
    }
}
'@
Add-Type -TypeDefinition $source -ReferencedAssemblies System.Speech
exit ([IDUPIDictation]::Run())`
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
