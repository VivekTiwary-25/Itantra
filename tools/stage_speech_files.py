"""Collects the speech files into one folder that the app build packs into the APK.

    python tools/stage_speech_files.py --out <folder> --part indicconformer=<folder> --direct voices=<folder> --direct .=<folder> --in-app 4bit.bin

Each part is copied to <out>/speech-files/<name>/ and listed in <out>/speech-files/files.txt as
"size sha256 path". The app unpacks exactly that list on its first start and checks every file.
Files that match --in-app are listed in in-app.txt instead: they stay inside the app and are read there.
What comes with --direct is copied to <out>/<name>/ and is read straight out of the app: the voices
(hi/model.onnx, hi/tokens.txt, ..., vocos.onnx), and in "." silero_vad.onnx.
Then build with  -PspeechFiles=<out>
"""
import argparse, hashlib, pathlib, shutil, sys

def main():
    a = argparse.ArgumentParser()
    a.add_argument("--out", required=True)
    a.add_argument("--part", action="append", required=True, help="name=folder")
    a.add_argument("--direct", action="append", default=[], help="name=folder")
    a.add_argument("--skip", action="append", default=[], help="file name pattern to leave out")
    a.add_argument("--in-app", action="append", default=[], help="file name pattern of big weights that are not unpacked")
    args = a.parse_args()
    root = pathlib.Path(args.out) / "speech-files"
    lines, inside, wanted, total = [], [], set(), 0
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
            (inside if any(p.match(s) for s in args.in_app) else lines).append(f"{p.stat().st_size} {digest} {path}")
            wanted.add(to)
            total += p.stat().st_size
    (root / "files.txt").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    (root / "in-app.txt").write_text("".join(l + "\n" for l in inside), encoding="utf-8", newline="\n")
    left = [p for p in root.rglob("*") if p.is_file() and p not in wanted and p.name not in ("files.txt", "in-app.txt")]
    for p in left:
        print("not in the list, still in the folder:", p)
    for part in args.direct:
        name, folder = part.split("=", 1)
        for p in sorted(p for p in pathlib.Path(folder).rglob("*") if p.is_file()):
            to = pathlib.Path(args.out) / name / p.relative_to(folder)
            to.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(p, to)
    print(f"{len(lines)} files to unpack, {len(inside)} read inside the app, {total / 1e6:.0f} MB in {root}")
    return 1 if left else 0

if __name__ == "__main__":
    sys.exit(main())
