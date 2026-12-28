"""Makes app/src/main/res/raw/sos_alarm.ogg, the alarm of a first responder's phone. Our own work, from nothing but sine waves.

python docs/sounds/sos_alarm.py out.wav && ffmpeg -i out.wav -c:a libvorbis -q:a 5 app/src/main/res/raw/sos_alarm.ogg

Three rising calls, then a quick high-low-high-low, then a breath. A phone's small loudspeaker is loudest between
700 and 3000 Hz, so the sound lives there. It is played in a loop.
"""
import math, struct, sys, wave

RATE = 44100
samples, phase = [], 0.0


def tone(seconds, start_hz, end_hz, loud=1.0):
    global phase
    n = int(seconds * RATE)
    for i in range(n):
        x = i / n
        phase += 2 * math.pi * start_hz * (end_hz / start_hz) ** x / RATE
        wave_ = math.sin(phase) + 0.45 * math.sin(2 * phase) + 0.25 * math.sin(3 * phase)
        edge = min(1.0, i / (0.012 * RATE), (n - i) / (0.02 * RATE))  # no clicks
        samples.append(math.tanh(1.5 * wave_) * edge * loud)


def pause(seconds):
    samples.extend([0.0] * int(seconds * RATE))


for _ in range(3):
    tone(0.50, 720, 1480)
    pause(0.10)
for _ in range(3):
    tone(0.17, 1480, 1480)
    tone(0.17, 1110, 1110)
pause(0.75)

peak = max(map(abs, samples))
with wave.open(sys.argv[1], "wb") as out:
    out.setnchannels(1), out.setsampwidth(2), out.setframerate(RATE)
    out.writeframes(b"".join(struct.pack("<h", int(s / peak * 0.89 * 32767)) for s in samples))
