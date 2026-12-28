# The speech files and how they get on the phone

## Speech to text

The app recognises nine Indian languages with AI4Bharat's IndicConformer-600M (INT8) through
sherpa-onnx. English uses NVIDIA's Parakeet TDT 0.6B v2 with its encoder in 4 bits (part `parakeet-en-600m`).

| Languages | Decoder | Why |
|---|---|---|
| hi gu mr ml ta te or bn | RNN-T | fewer wrong words than CTC on the same 50 clips each, measured on a desktop |
| kn | CTC | RNN-T was slightly worse there |

Both decoders share one 652 MB weights file. RNN-T adds about 21 MB.

### The English model

`tools/shrink_parakeet.py` makes it, block size 128, 343 MB. It writes the 48 convolutions of width 1 as matrix products,
cuts the position table to 80 seconds of sound, and stores every matrix in 4 bits. `speech.LongSound` cuts longer
recordings into pieces: beyond the table the engine hears nothing.

| File | From huggingface.co/csukuangfj/... | SHA-256 |
|---|---|---|
| `encoder.onnx` | `sherpa-onnx-nemo-parakeet-tdt-0.6b-v2` | `f414d4eb694941aa1e02d667cea247c1bf9e51ebf0955714e84013f860a44174` |
| `encoder.weights` | the same | `4dab7362d4874d85965045b1e41b2d61dd2cc0fb25671a7f6b3dc47bf120cc41` |
| `decoder.int8.onnx` | the same with `-int8` | `4d097bae3bac5c96018d5293ba39f1b657296102b142affda40378f38b020f41` |
| `joiner.int8.onnx` | the same with `-int8` | `77a29f3e5ac7d37074e0af465391b80f314015d5b97f0f90c6c7767f1d56f428` |
| `tokens.txt` | the same with `-int8` | `ec182b70dd42113aff6c5372c75cac58c952443eb22322f57bbd7f53977d497d` |
| `bpe.vocab` | the same with `-int8`, for the name hints | `23286427234a08393da0a6511bbccaf8edab3dc77378279d8b129137a235dbbb` |

## Voices

All ten languages use Indic Tiny TTS (Matcha, 24 kHz) with one shared Vocos vocoder, 217 MB together. They need
sherpa-onnx 2.0.4 or newer; 1.13.7 ends the process on them. The app reads them straight out of the APK:

```
assets/voices/<lang>/model.onnx, tokens.txt     assets/voices/vocos.onnx
```

- The voices read characters, not raw text. `speechtext.SpeechTextCleaner` turns numbers, times, amounts, phone numbers
  and Latin words into words of the language, and cuts long messages into sentences.
- They differ a lot in loudness, so every sentence is raised to the same peak (`Loudness`).
- Loading takes seconds. The app starts it when a message arrives or a live session is offered, and keeps two voices loaded.
- `SpeechRoundTripInstrumentedTest` lets every voice say a sentence and checks that the app's own recognition understands it.

## Inside the app

The recognition files are packed in the APK under `assets/speech-files/`, with `files.txt` naming every file, its
size and its SHA-256. On the first start `speech.SpeechFiles` unpacks them into the app's private
folder, because ONNX Runtime can read such big weights only from a real path:

```
files/indicconformer/
  shared/encoder.weights.bin
  rnnt-encoder.onnx  rnnt-decoder.int8.onnx  <lang>-joiner.int8.onnx
  kn.onnx
  languages/<lang>/tokens.txt
```

- Home shows the percentage. Typing and SOS work meanwhile.
- A copy that is cut off is done again. An update copies only files that changed.
- A model that is replaced gets a new folder. The old one works until the new one is complete, and is then deleted.
- Files that an older version got through adb are checked and kept if they are the same.
- The phone needs room for the APK and for the unpacked files.

Uninstalling the app, or clearing its data, removes the unpacked files. The next start unpacks them again.
No laptop is needed for that any more.

## Building with the files

They are not in git. Collect them once, then name the folder when building:

```
python tools/stage_speech_files.py --out <folder> --part indicconformer=<folder with the model files> \
    --part parakeet-en-600m=<output of shrink_parakeet.py> \
    --direct voices=<folder with the voices> --direct .=<folder with silero_vad.onnx>
gradlew.bat assembleDebug -PspeechFiles=<folder>
```

`speechFiles=<folder>` can also stand in `~/.gradle/gradle.properties`. Without it the app builds and
runs, but shows "Speech recognition for this language isn't installed on this phone".

## Rules

- `modelType = "nemo_transducer"` is required for RNN-T.
- The weights stay in `shared/` below the graphs: ONNX Runtime refuses paths that leave the model folder.
- Load by file path, never from APK assets (no memory spike).
- Release the old recognizer before creating the next one; two live sessions need about 1.3 GB.
- Two threads. Four were slower on the RMX3392.
- sherpa-onnx ends the process when a file is missing, so the code checks before it loads.

## Licence

IndicConformer-600M: MIT, AI4Bharat. Parakeet TDT 0.6B v2: CC BY 4.0, NVIDIA. Voices: CC BY 4.0, Sulabh Katiyar. All credits are in `app/src/main/assets/licences`.
