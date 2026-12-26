"""Collects the speech files into one folder that the app build packs into the APK.

    python tools/stage_speech_files.py --out <folder> --part indicconformer=<folder> --direct voices=<folder> --direct .=<folder>

Each part is copied to <out>/speech-files/<name>/ and listed in <out>/speech-files/files.txt as
"size sha256 path". The app unpacks exactly that list on its first start and checks every file.
What comes with --direct is copied to <out>/<name>/ and is read straight out of the app: the voices
(hi/model.onnx, hi/tokens.txt, ..., vocos.onnx), and in "." silero_vad.onnx and the two Whisper files.
Then build with  -PspeechFiles=<out>
"""
import argparse, hashlib, pathlib, shutil, sys

def main():
    a = argparse.ArgumentParser()
    a.add_argument("--out", required=True)
    a.add_argument("--part", action="append", required=True, help="name=folder")
    a.add_argument("--direct", action="append", default=[], help="name=folder")
    a.add_argument("--skip", action="append", default=[], help="file name pattern to leave out")
    args = a.parse_args()
    root = pathlib.Path(args.out) / "speech-files"
    lines, wanted, total = [], set(), 0
    for part in args.part:
        name, folder = part.split("=", 1)
        source = pathlib.Path(folder)
        files = sorted(p for p in source.rglob("*") if p.is_file() and not any(p.match(s) for s in args.skip))
        if not files:
            sys.exit(f"nothing in {source}")
        for p in files:
            path = f"{name}/{p.relative_to(source).as_posix()}"
            to = root / path
            to.parent.mkdir(parents=True, exist_ok=True)
            digest = hashlib.sha256(p.read_bytes()).hexdigest()
            if not to.is_file() or to.stat().st_size != p.stat().st_size or hashlib.sha256(to.read_bytes()).hexdigest() != digest:
                shutil.copyfile(p, to)
            lines.append(f"{p.stat().st_size} {digest} {path}")
            wanted.add(to)
            total += p.stat().st_size
    (root / "files.txt").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    left = [p for p in root.rglob("*") if p.is_file() and p not in wanted and p.name != "files.txt"]
    for p in left:
        print("not in the list, still in the folder:", p)
    for part in args.direct:
        name, folder = part.split("=", 1)
        for p in sorted(p for p in pathlib.Path(folder).rglob("*") if p.is_file()):
            to = pathlib.Path(args.out) / name / p.relative_to(folder)
            to.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(p, to)
    print(f"{len(lines)} files, {total / 1e6:.0f} MB in {root}")
    return 1 if left else 0

if __name__ == "__main__":
    sys.exit(main())
