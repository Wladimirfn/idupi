#!/usr/bin/env python3
"""Generate IDUPI's original water-drop notification sound.

The sound is a soft "plip": a sine with a fast upward pitch glide, a gentle
decaying second partial and a tiny second droplet. It is deliberately calm and
transparent (IDUPI's water identity), not a beep.

Output: app/src/main/res/raw/idupi_water_drop.wav
Format: 44.1 kHz, mono, 16-bit PCM, about 0.54 s, peak normalized to -6 dBFS.

Reproduce with:
    python tools/generate_idupi_water_drop.py
"""

from __future__ import annotations

import math
import struct
import wave
from pathlib import Path

SAMPLE_RATE = 44_100
DURATION_SECONDS = 0.54
PEAK_DBFS = -6.0
OUTPUT = Path(__file__).resolve().parents[1] / "app/src/main/res/raw/idupi_water_drop.wav"


def droplet(
    t: float,
    start: float,
    base_hz: float,
    rise_hz: float,
    glide_tau: float,
    decay: float,
    gain: float,
) -> float:
    """One droplet: rising sine plus a soft partial, both exponentially damped."""
    x = t - start
    if x < 0.0 or x > DURATION_SECONDS:
        return 0.0
    # Phase of a sine whose frequency rises as f0 + rise * (1 - e^(-x/tau)).
    phase = 2.0 * math.pi * (
        base_hz * x + rise_hz * (x - glide_tau * (1.0 - math.exp(-x / glide_tau)))
    )
    attack = min(1.0, x / 0.003)
    body = attack * math.exp(-x / decay)
    partial = 0.18 * math.exp(-x / (decay * 0.55)) * math.sin(phase * 2.03)
    return gain * body * (math.sin(phase) + partial)


def sample_at(t: float) -> float:
    value = 0.0
    value += droplet(t, 0.0, 480.0, 660.0, 0.045, 0.16, 0.90)
    value += droplet(t, 0.17, 760.0, 490.0, 0.040, 0.11, 0.30)
    # A quiet low resonance gives the drop a little body without turning it into a tone.
    if t >= 0.0:
        value += 0.05 * math.exp(-t / 0.20) * math.sin(2.0 * math.pi * 220.0 * t)
    # Global fade-in/out avoids clicks at the WAV boundaries.
    if t < 0.002:
        value *= t / 0.002
    remaining = DURATION_SECONDS - t
    if remaining < 0.06:
        value *= max(0.0, remaining / 0.06)
    return value


def main() -> None:
    count = int(SAMPLE_RATE * DURATION_SECONDS)
    samples = [sample_at(index / SAMPLE_RATE) for index in range(count)]
    peak = max(abs(value) for value in samples) or 1.0
    target = 10.0 ** (PEAK_DBFS / 20.0)
    scale = target / peak

    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(OUTPUT), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(SAMPLE_RATE)
        frames = bytearray()
        for value in samples:
            pcm = int(round(max(-1.0, min(1.0, value * scale)) * 32767.0))
            frames += struct.pack("<h", pcm)
        wav.writeframes(bytes(frames))

    peak_db = 20.0 * math.log10(target)
    print(f"wrote {OUTPUT}")
    print(f"duration={count / SAMPLE_RATE:.3f}s sampleRate={SAMPLE_RATE} channels=1 bits=16")
    print(f"peak={target:.4f} ({peak_db:.1f} dBFS)")


if __name__ == "__main__":
    main()
