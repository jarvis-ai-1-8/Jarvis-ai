#!/usr/bin/env python3
"""
Local Zero-API-Key Chatterbox TTS Bridge for Skydive Android v3.0.

Uses the MIT-licensed `resemble-ai/chatterbox` package (`Chatterbox-Nano` for fast English
or `Chatterbox-Multilingual V3` for Hindi + 23 languages) and exposes an OpenAI-compatible
`POST /v1/audio/speech` endpoint on port 8880 — ZERO API key required!

Quick start on Mac (Apple Silicon MPS) / Linux / Windows:
    pip install chatterbox-tts
    python3 server/chatterbox_tts_server.py --mode nano --port 8880
    # Or Hindi + English multilingual:
    python3 server/chatterbox_tts_server.py --mode multilingual --port 8880

Then connect phone over USB:
    adb reverse tcp:8880 tcp:8880
and choose "Local Neural Voice (Chatterbox)" in Skydive Settings (URL: http://127.0.0.1:8880).
(Or point Skydive to http://<your-mac-ip>:8880 on the same Wi-Fi network.)
"""

import argparse
import io
import json
import os
import threading
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

# Official MIT Chatterbox demo reference clips referenced in `multilingual_app.py` / `gradio_tts_turbo_app.py`
VOICE_PRESETS = {
    "en_f1": "https://storage.googleapis.com/chatterbox-demo-samples/mtl_prompts/en_f1.flac",
    "hi_f1": "https://storage.googleapis.com/chatterbox-demo-samples/mtl_prompts/hi_f1.flac",
    "podcast_f": "https://storage.googleapis.com/chatterbox-demo-samples/prompts/female_random_podcast.wav",
}

CACHE_DIR = Path.home() / ".cache" / "skydive-chatterbox-voices"
MODEL_LOCK = threading.Lock()
MODEL = None
MODE = "nano"
SAMPLE_RATE = 24000


def detect_device() -> str:
    import torch

    if torch.cuda.is_available():
        return "cuda"
    if getattr(torch.backends, "mps", None) and torch.backends.mps.is_available():
        return "mps"
    return "cpu"


def ensure_voice_clip(voice_id: str) -> str | None:
    if voice_id in ("", "default"):
        return None
    url = VOICE_PRESETS.get(voice_id)
    if not url:
        return None
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    ext = Path(url).suffix or ".wav"
    local_path = CACHE_DIR / f"{voice_id}{ext}"
    if not local_path.exists():
        print(f"[Chatterbox] Caching voice reference '{voice_id}'...")
        with urllib.request.urlopen(url, timeout=30) as resp:
            local_path.write_bytes(resp.read())
    return str(local_path)


def load_model(mode: str):
    global MODEL, SAMPLE_RATE, MODE
    MODE = mode
    device = detect_device()
    print(f"[Chatterbox] Loading mode={mode} on device={device} (first download may take 1-2 min)...")
    if mode == "nano":
        from chatterbox.tts_turbo import ChatterboxTurboTTS
        MODEL = ChatterboxTurboTTS.from_pretrained(device=device, nano=True)
    elif mode == "turbo":
        from chatterbox.tts_turbo import ChatterboxTurboTTS
        MODEL = ChatterboxTurboTTS.from_pretrained(device=device)
    else:
        from chatterbox.mtl_tts import ChatterboxMultilingualTTS
        MODEL = ChatterboxMultilingualTTS.from_pretrained(device=device, t3_model="v3")
    SAMPLE_RATE = getattr(MODEL, "sr", 24000)
    print(f"[Chatterbox] Ready (sr={SAMPLE_RATE} Hz)!")


def synthesize_wav_bytes(text: str, voice_id: str, language: str) -> bytes:
    import torchaudio as ta

    ref_path = ensure_voice_clip(voice_id)
    with MODEL_LOCK:
        if MODE in ("nano", "turbo"):
            wav = MODEL.generate(text, audio_prompt_path=ref_path) if ref_path else MODEL.generate(text)
        else:
            lang = (language or "en").lower()[:2]
            if lang not in ("hi", "en", "ar", "da", "de", "el", "es", "fi", "fr", "he", "it", "ja", "ko", "ms", "nl", "no", "pl", "pt", "ru", "sv", "sw", "tr", "zh"):
                lang = "en"
            wav = MODEL.generate(text, language_id=lang, audio_prompt_path=ref_path) if ref_path else MODEL.generate(text, language_id=lang)
    buf = io.BytesIO()
    ta.save(buf, wav.cpu(), SAMPLE_RATE, format="wav")
    return buf.getvalue()


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/health"):
            body = json.dumps({"ok": True, "engine": "chatterbox", "mode": MODE, "voices": list(VOICE_PRESETS.keys())}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        self.send_response(404)
        self.end_headers()

    def do_POST(self):
        if not self.path.startswith("/v1/audio/speech"):
            self.send_response(404)
            self.end_headers()
            return
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(min(length, 65536))
        try:
            req = json.loads(raw.decode("utf-8"))
            text = str(req.get("input", "")).strip()
            voice = str(req.get("voice", "en_f1")).strip()
            language = str(req.get("language", "en")).strip()
            if not text:
                raise ValueError("Missing input text")
            if len(text) > 2000:
                raise ValueError("Input text too long (max 2000 chars)")
            wav_bytes = synthesize_wav_bytes(text, voice, language)
            self.send_response(200)
            self.send_header("Content-Type", "audio/wav")
            self.send_header("Content-Length", str(len(wav_bytes)))
            self.end_headers()
            self.wfile.write(wav_bytes)
        except Exception as exc:
            err = json.dumps({"error": str(exc)}).encode()
            self.send_response(500)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(err)))
            self.end_headers()
            self.wfile.write(err)

    def log_message(self, format, *args):
        print(f"[Chatterbox] {format % args}")


def main():
    parser = argparse.ArgumentParser(description="Skydive zero-API-key Chatterbox TTS server")
    parser.add_argument("--mode", choices=["nano", "turbo", "multilingual"], default="nano")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8880)
    args = parser.parse_args()

    os.environ.setdefault("PYTORCH_ENABLE_MPS_FALLBACK", "1")
    load_model(args.mode)
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    print(f"[Chatterbox] Serving http://{args.host}:{args.port}/v1/audio/speech")
    server.serve_forever()


if __name__ == "__main__":
    main()
