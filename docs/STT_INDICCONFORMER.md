# IndicConformer: the speech to text files and how they get on the phone

The app recognises nine Indian languages with AI4Bharat's IndicConformer-600M (INT8) through
sherpa-onnx. English uses Whisper tiny.en from the APK assets.

| Languages | Decoder | Why |
|---|---|---|
| hi gu mr ml ta te or bn | RNN-T | fewer wrong words than CTC on the same 50 clips each, measured on a desktop |
| kn | CTC | RNN-T was slightly worse there |

Both decoders share one 652 MB weights file. RNN-T adds about 21 MB.

## Inside the app

The files are packed in the APK under `assets/speech-files/`, with `files.txt` naming every file, its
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
- Files that an older version got through adb are checked and kept if they are the same.
- The phone needs room for the APK and for the unpacked files.

Uninstalling the app, or clearing its data, removes the unpacked files. The next start unpacks them again.
No laptop is needed for that any more.

## Building with the files

They are not in git. Collect them once, then name the folder when building:

```
python tools/stage_speech_files.py --out <folder> --part indicconformer=<folder with the model files>
gradlew.bat assembleDebug -PspeechFiles=<folder>
```

`speechFiles=<folder>` can also stand in `~/.gradle/gradle.properties`. Without it the app builds and
runs, but shows "Speech recognition for this language isn't installed on this phone" for Indian languages.

## Rules

- `modelType = "nemo_transducer"` is required for RNN-T.
- The weights stay in `shared/` below the graphs: ONNX Runtime refuses paths that leave the model folder.
- Load by file path, never from APK assets (no memory spike).
- Release the old recognizer before creating the next one; two live sessions need about 1.3 GB.
- Two threads. Four were slower on the RMX3392.
- sherpa-onnx ends the process when a file is missing, so the code checks before it loads.

## Licence

IndicConformer-600M: MIT, AI4Bharat.
