#!/usr/bin/env python3
"""Local speech-to-text helper for IDUPI Desk.

Captures the default microphone, segments speech with WebRTC VAD, and
transcribes with faster-whisper (CUDA when available, CPU fallback). It writes
only short protocol lines to stdout, one per line and flushed:

    R                 recognizer ready
    P <partial text>  interim hypothesis for the current phrase
    F <final text>    finished phrase
    E <reason>        fatal error

The shell owns the lifecycle. It may write "pause" or "resume" on stdin to
ignore audio while the answer is being prepared or spoken (avoids echo).
"""

import collections
import os
import queue
import sys
import threading
import time


def emit(line):
    text = " ".join(str(line).replace("\r", " ").replace("\n", " ").split())
    if not text:
        return
    sys.stdout.write(text + "\n")
    sys.stdout.flush()


def setup_cuda_dlls():
    """Add pip-installed cuBLAS/cuDNN directories before importing ctranslate2."""
    try:
        import site

        roots = []
        try:
            roots.extend(site.getsitepackages())
        except Exception:
            pass
        try:
            user_site = site.getusersitepackages()
            if user_site:
                roots.append(user_site)
        except Exception:
            pass
        for root in roots:
            base = os.path.join(root, "nvidia")
            if not os.path.isdir(base):
                continue
            for sub in ("cublas/bin", "cudnn/bin", "cuda_nvrtc/bin"):
                path = os.path.join(base, sub)
                if not os.path.isdir(path):
                    continue
                try:
                    os.add_dll_directory(path)
                except Exception:
                    pass
                os.environ["PATH"] = path + os.pathsep + os.environ.get("PATH", "")
    except Exception:
        pass


def main():
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        sys.stdin.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass
    os.environ.setdefault("HF_HUB_DISABLE_SYMLINKS_WARNING", "1")
    os.environ.setdefault("HF_HUB_DISABLE_TELEMETRY", "1")
    os.environ.setdefault("TOKENIZERS_PARALLELISM", "false")

    setup_cuda_dlls()

    try:
        import numpy as np
        import sounddevice as sd
        import webrtcvad
        from faster_whisper import WhisperModel
    except Exception as exc:
        emit("E import: %s: %s" % (type(exc).__name__, exc))
        return 1

    paused = threading.Event()

    def read_commands():
        try:
            for line in sys.stdin:
                command = line.strip().lower()
                if command == "pause":
                    paused.set()
                elif command == "resume":
                    paused.clear()
        except Exception:
            return

    threading.Thread(target=read_commands, daemon=True).start()

    sample_rate = 16000
    frame_ms = 30
    frame_samples = sample_rate * frame_ms // 1000
    audio_queue = queue.Queue()

    def audio_callback(indata, frames, _time, _status):
        if frames <= 0:
            return
        if indata.ndim > 1:
            audio_queue.put(indata[:, 0].copy())
        else:
            audio_queue.put(indata.copy())

    test_wav = os.environ.get("IDUPI_STT_TEST_WAV", "").strip()
    stream = None
    if not test_wav:
        try:
            stream = sd.InputStream(
                samplerate=sample_rate,
                channels=1,
                dtype="float32",
                blocksize=frame_samples,
                callback=audio_callback,
            )
            stream.start()
        except Exception as exc:
            emit("E mic: %s: %s" % (type(exc).__name__, exc))
            return 1

    model = None
    requested = os.environ.get("IDUPI_STT_MODEL", "large-v3-turbo").strip() or "large-v3-turbo"
    force_cpu = os.environ.get("IDUPI_STT_DEVICE", "").strip().lower() == "cpu"
    if not force_cpu:
        try:
            model = WhisperModel(requested, device="cuda", compute_type="float16")
        except Exception:
            model = None
    if model is None:
        fallback = os.environ.get("IDUPI_STT_CPU_MODEL", "small").strip() or "small"
        try:
            model = WhisperModel(
                fallback,
                device="cpu",
                compute_type="int8",
                cpu_threads=max(1, min(8, os.cpu_count() or 4)),
            )
        except Exception as exc:
            if stream is not None:
                try:
                    stream.stop()
                except Exception:
                    pass
            emit("E model: %s: %s" % (type(exc).__name__, exc))
            return 1

    # Warm the encoder so the first real phrase does not pay the first-call cost.
    try:
        warm = np.zeros(sample_rate, dtype=np.float32)
        warm_segments, _ = model.transcribe(
            warm,
            language="es",
            task="transcribe",
            beam_size=1,
            vad_filter=False,
            condition_on_previous_text=False,
        )
        for _ in warm_segments:
            pass
    except Exception:
        pass

    vad = webrtcvad.Vad(2)
    end_silence_ms = int(os.environ.get("IDUPI_STT_SILENCE_MS", "650") or "650")
    partial_interval = float(os.environ.get("IDUPI_STT_PARTIAL_S", "0.9") or "0.9")
    max_segment_ms = 25000

    pending = np.zeros(0, dtype=np.float32)
    preroll = collections.deque(maxlen=10)  # 300 ms before the first voiced frame
    in_speech = False
    segment = []
    silence_ms = 0
    voiced_ms = 0
    segment_started = 0.0
    last_partial_at = 0.0
    last_partial_text = ""

    def is_speech(frame):
        try:
            pcm = np.clip(frame * 32768.0, -32768, 32767).astype(np.int16).tobytes()
            return vad.is_speech(pcm, sample_rate)
        except Exception:
            return float(np.sqrt(np.mean(frame * frame))) > 0.01

    def transcribe(audio, beam):
        segments, _info = model.transcribe(
            audio,
            language="es",
            task="transcribe",
            beam_size=beam,
            vad_filter=False,
            condition_on_previous_text=False,
            temperature=0.0,
            without_timestamps=True,
        )
        parts = []
        for seg in segments:
            text = (seg.text or "").strip()
            if text:
                parts.append(text)
        return " ".join(parts).strip()

    debug = bool(os.environ.get("IDUPI_STT_DEBUG"))

    def log(message):
        if debug:
            try:
                sys.stderr.write("[stt] " + message + "\n")
                sys.stderr.flush()
            except Exception:
                pass

    def reset_segment():
        nonlocal pending, in_speech, segment, silence_ms, voiced_ms, last_partial_at, last_partial_text
        in_speech = False
        segment = []
        silence_ms = 0
        voiced_ms = 0
        last_partial_at = 0.0
        last_partial_text = ""
        preroll.clear()

    emit("R")

    if test_wav:
        try:
            import wave

            with wave.open(test_wav, "rb") as handle:
                wav_rate = handle.getframerate()
                wav_channels = handle.getnchannels()
                raw = handle.readframes(handle.getnframes())
            wav_audio = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
            if wav_channels > 1:
                wav_audio = wav_audio.reshape(-1, wav_channels).mean(axis=1)
            if wav_rate != sample_rate:
                target = int(len(wav_audio) * sample_rate / wav_rate)
                wav_audio = np.interp(
                    np.linspace(0, len(wav_audio) - 1, target),
                    np.arange(len(wav_audio)),
                    wav_audio,
                ).astype(np.float32)
            wav_audio = np.concatenate([
                np.zeros(int(sample_rate * 0.3), dtype=np.float32),
                wav_audio,
                np.zeros(int(sample_rate * 1.5), dtype=np.float32),
            ])

            if debug:
                sys.stderr.write("[stt] feed audio samples=%d seconds=%.2f rate=%d\n" % (
                    wav_audio.size, wav_audio.size / float(sample_rate), wav_rate))
                sys.stderr.flush()

            feed_started = time.monotonic()

            def feed_wav():
                position = 0
                while position < wav_audio.size:
                    audio_queue.put(wav_audio[position: position + frame_samples].copy())
                    position += frame_samples
                    time.sleep(frame_ms / 1000.0)
                if debug:
                    sys.stderr.write("[stt] feed done at %.2f\n" % (time.monotonic() - feed_started))
                    sys.stderr.flush()

            threading.Thread(target=feed_wav, daemon=True).start()
        except Exception as exc:
            emit("E wav: %s: %s" % (type(exc).__name__, exc))
            return 1

    while True:
        try:
            chunk = audio_queue.get(timeout=0.05)
        except queue.Empty:
            continue
        if paused.is_set():
            while True:
                try:
                    audio_queue.get_nowait()
                except queue.Empty:
                    break
            pending = np.zeros(0, dtype=np.float32)
            reset_segment()
            continue

        pending = np.concatenate([pending, chunk]) if pending.size else chunk
        while pending.size >= frame_samples:
            if paused.is_set():
                pending = np.zeros(0, dtype=np.float32)
                reset_segment()
                break
            frame = pending[:frame_samples]
            pending = pending[frame_samples:]
            speech = is_speech(frame)
            now = time.monotonic()
            if not in_speech:
                preroll.append(frame)
                if speech:
                    log("speech start")
                    in_speech = True
                    segment = list(preroll)
                    preroll.clear()
                    silence_ms = 0
                    voiced_ms = frame_ms
                    segment_started = now
                    last_partial_at = now
                    last_partial_text = ""
                continue

            segment.append(frame)
            if speech:
                silence_ms = 0
                voiced_ms += frame_ms
            else:
                silence_ms += frame_ms

            if (now - last_partial_at >= partial_interval and now - segment_started >= 0.6
                    and voiced_ms >= 420):
                audio = np.concatenate(segment)
                log("partial start samples=%d at %.2f" % (audio.size, time.monotonic() - feed_started if test_wav else 0.0))
                try:
                    text = transcribe(audio, 3)
                except Exception:
                    text = ""
                if text and text != last_partial_text and not paused.is_set():
                    last_partial_text = text
                    emit("P " + text)
                log("partial took %.2fs" % (time.monotonic() - now))
                last_partial_at = time.monotonic()
                log("continuing in_speech=%s silence=%d voiced=%d pending=%d qsize=%d" % (
                    in_speech, silence_ms, voiced_ms, pending.size, audio_queue.qsize()))

            if silence_ms >= end_silence_ms or (now - segment_started) * 1000 >= max_segment_ms:
                log("final start silence=%d voiced=%d" % (silence_ms, voiced_ms))
                audio = np.concatenate(segment)
                trim = max(0, int((silence_ms - 150) * sample_rate / 1000))
                if 0 < trim < audio.size:
                    audio = audio[: audio.size - trim]
                if voiced_ms >= 240 and audio.size >= int(sample_rate * 0.25):
                    try:
                        text = transcribe(audio, 5)
                    except Exception as exc:
                        emit("E transcribe: %s: %s" % (type(exc).__name__, exc))
                        return 1
                    log("final done %.2fs" % (time.monotonic() - now))
                    if text and not paused.is_set():
                        emit("F " + text)
                reset_segment()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(0)
    except Exception as exc:
        emit("E fatal: %s: %s" % (type(exc).__name__, exc))
        sys.exit(1)
