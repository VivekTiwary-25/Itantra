# iTantra

**When every signal fades, your voice still travels.**

Smart India Hackathon 2026 · Problem statement **SIH26173** · Team **chmod 777**, The National Institute of Engineering, Mysuru · Team ID 148903

iTantra is an offline Android app for talking when the network is gone. You speak; the phone turns your speech into
text on the device; the text is sealed and hops from phone to phone over Bluetooth Low Energy; the receiving phone
reads it aloud. No cell towers, no internet, no SIM, no extra hardware.

```
Speak → speech-to-text (on the phone) → seal → phone-to-phone over Bluetooth LE → verify & open → text-to-speech
```

Sending words instead of audio is what makes this work on a weak local link: a short spoken sentence is about 76 KB
of raw audio, but travels as a single sealed message of about 1.2 KB (measured below).

## What it does

**Messages to people you know**
- One scan adds both people. Someone nearby can also be added with a tap, and is then marked "Not verified".
- Hold to talk, dictate, or type. After 5 seconds of silence a dictated message sends itself; touching the text stops that.
- Sealed for the contact's phone (HPKE) and signed by the sender (Ed25519), using Google Tink. Every connection is
  encrypted (Noise XX). Phones that carry a message cannot read it.
- Messages wait and move with people (store-carry-forward) for up to 24 hours. A signed receipt comes back, so the
  sender sees "Delivered".
- Live session: both join, and what is said plays aloud at once, like a walkie-talkie or like a phone call.
- For each person: vibrate, chime, read aloud, or ring like an alarm (at set hours, or when a message sounds serious).

**SOS to anyone nearby**
- Hold the button for 5 seconds. Nearby phones are asked in small groups, first responders and the nearest ones first.
  An SOS never hops, and no reason has to be given.
- The first person to accept gets a chat. Both phones show the same 6-digit code, so the two can recognise each other.
- If the helper does not come, goes silent or gives up, others are asked again.
- Everyone chooses: no SOS, one ordinary notification, or a repeating alarm as a first responder.

**Blocking** holds after the other person reinstalls. It does not hold after a factory reset or against a changed app.

## Languages

English + 9 Indic languages: Hindi, Gujarati, Marathi, Kannada, Malayalam, Tamil, Telugu, Odia, Bengali.

| | Model | Runs on |
|---|---|---|
| Speech → text, Indic | AI4Bharat IndicConformer 600M: one shared INT8 encoder (652 MB), RNN-T decoding, CTC for Kannada | phone, via sherpa-onnx |
| Speech → text, English | Parakeet TDT 110M (INT8) | phone, via sherpa-onnx |
| Text → speech, all ten | Indic Tiny TTS, 19 MB per language (converted to ONNX) | phone, via sherpa-onnx |

Numbers, times, amounts, phone numbers and Latin words are spoken in the language of the message.

## What we measured

**Speech to text** (word error rate, Google FLEURS test set, 50 clips per language, on a desktop, sherpa-onnx 2.0.4)

| Hindi | Gujarati | Marathi | Tamil | Telugu | Odia | Bengali | Kannada | Malayalam |
|---|---|---|---|---|---|---|---|---|
| 10.8 % | 18.7 % | 18.1 % | 30.3 % | 20.1 % | 23.3 % | 14.2 % | 16.1 % | 21.0 % |

English: 14.4 %, measured on a phone in September.

**Earlier phone measurements** (Realme 9 Pro+, Android 14, 7.7 GB RAM, September, with CTC decoding and other voices):
10 s of speech became text in about 1.3 s, with a peak of about 0.97 GB memory. The present models have not been
measured on a phone yet. Tables, methods and raw logs: [`docs/sih-metrics/RESULTS.md`](docs/sih-metrics/RESULTS.md).

**Size**
- One sealed message: 1,195 bytes, 60–90× smaller than the raw audio of the same sentence.
- The app with all speech files is about 1.1 GB, and needs about 0.7 GB more after its first start.

## Where things are

| Path | What it is |
|---|---|
| `app/src/main/java/com/chmod777/itantra/ui/app/` | Screens |
| `app/src/main/java/com/chmod777/itantra/rules/` | Every number and timing rule, in plain Kotlin |
| `app/src/main/java/com/chmod777/itantra/people/` | Adding and blocking people, the app pass |
| `app/src/main/java/com/chmod777/itantra/service/` | Background service, notifications, sounds |
| `app/src/main/java/speech/`, `TtsHelper.kt`, `speechtext/` | Speech to text, voices, reading numbers aloud |
| `app/src/main/java/com/chmod777/itantra/crypto/` | Sealing, signing, Noise sessions |
| `app/src/main/java/com/chmod777/itantra/transport/` | Bluetooth LE links, framing, relay policy |
| `app/src/main/java/com/chmod777/itantra/dtn/`, `protocol/` | Store-carry-forward and message formats |
| `app/src/main/java/com/chmod777/itantra/sos/` | SOS: who is asked, helpers, chat |
| `docs/networking/` | Protocol spec, implementation notes, physical test plan |
| `docs/sih-metrics/` | Measurements and decision logs |

## Build and run

1. Open the project in Android Studio and let Gradle sync.
2. Collect the speech files once and build with them, as described in [`docs/SPEECH_FILES.md`](docs/SPEECH_FILES.md).
   Without them the app builds and runs, but cannot listen or speak.
3. Install the one APK on a real Android phone (arm64-v8a). Nothing has to be copied to the phone afterwards.
   Bluetooth tests need two or more phones; `tools/phone_test.sh` tries two or three of them with one command.

`setup-models.ps1`, `setup-phone.ps1` and `install-test-phone.ps1` belong to the older way, with files copied over USB.

## Third-party models and licenses

Everything others made is listed in the app under Settings, Licences, with the full texts
([`app/src/main/assets/licences`](app/src/main/assets/licences)): AI4Bharat IndicConformer (MIT), NVIDIA Parakeet (CC-BY-4.0),
Indic Tiny TTS voices by Sulabh Katiyar (CC BY 4.0), sherpa-onnx (Apache 2.0), Google Tink (Apache 2.0) and more.
Vendored code is listed in [`tools/THIRD_PARTY.md`](tools/THIRD_PARTY.md).

## For the team

Lane rules, branch workflow and model-handling rules are in [`docs/TEAM_WORKFLOW.md`](docs/TEAM_WORKFLOW.md).
