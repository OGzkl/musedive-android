"""Prepare the pinned Chinese speech model before building the Android app."""
import hashlib
from pathlib import Path
from urllib.request import urlopen

URL = "https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip"
SHA256 = "3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba"
target = Path(__file__).resolve().parents[1] / "app/src/main/assets/vosk-cn.zip"
if target.exists():
    data = target.read_bytes()
else:
    with urlopen(URL, timeout=120) as response:
        data = response.read(43898755)
if hashlib.sha256(data).hexdigest() != SHA256:
    raise SystemExit("Unexpected Vosk model SHA-256. Check the archive before building.")
if not target.exists():
    target.write_bytes(data)
print("Verified", target)
