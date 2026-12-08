#!/usr/bin/env python3
"""Build IDUPI's water-drop notification sound from a real recording.

Source: "Drop - Water", Freesound sound 533146, released under Creative
Commons 0 (public domain dedication, no attribution required).
    https://freesound.org/s/533146/
Chosen by the owner on 2026-12-05 from 12 CC0 candidates.

Processing (ffmpeg): leading silence trimmed at -50 dB, cut to 1.2 s, 100 ms
fade-out, downmixed to mono, resampled to 44.1 kHz, peak normalized to
-6 dBFS, written as 16-bit PCM.

Output: app/src/main/res/raw/idupi_water_drop.wav

Reproduce with (ffmpeg on PATH):
    python tools/build_idupi_water_drop.py
"""

from __future__ import annotations

import re
import subprocess
import tempfile
import urllib.request
from pathlib import Path

SOURCE_URL = "https://cdn.freesound.org/previews/533/533146_7566729-hq.mp3"
PEAK_DBFS = -6.0
OUTPUT = Path(__file__).resolve().parents[1] / "app/src/main/res/raw/idupi_water_drop.wav"
SHAPE = "silenceremove=start_periods=1:start_threshold=-50dB,atrim=0:1.2,afade=t=out:st=1.1:d=0.1"


def measured_peak_db(source: Path) -> float:
    result = subprocess.run(
        ["ffmpeg", "-hide_banner", "-i", str(source), "-af", f"{SHAPE},volumedetect", "-f", "null", "-"],
        capture_output=True,
        text=True,
        check=True,
    )
    match = re.search(r"max_volume: (-?[\d.]+) dB", result.stderr)
    if match is None:
        raise RuntimeError("ffmpeg did not report max_volume")
    return float(match.group(1))


def main() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        source = Path(tmp) / "source.mp3"
        request = urllib.request.Request(SOURCE_URL, headers={"User-Agent": "Mozilla/5.0"})
        with urllib.request.urlopen(request, timeout=30) as response:
            source.write_bytes(response.read())
        gain = PEAK_DBFS - measured_peak_db(source)
        subprocess.run(
            [
                "ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", str(source),
                "-af", f"{SHAPE},volume={gain:.2f}dB,aresample=44100",
                "-ac", "1", "-ar", "44100", "-c:a", "pcm_s16le", "-map_metadata", "-1",
                "-fflags", "+bitexact", "-flags:a", "+bitexact", str(OUTPUT),
            ],
            check=True,
        )
    print(f"wrote {OUTPUT}")


if __name__ == "__main__":
    main()
