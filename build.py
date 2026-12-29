"""Builds clean.apk without Gradle: aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner.

Third-party files (LaMa and the text detector as ONNX, the ONNX Runtime AAR) are fetched into
third_party/ on the first run and checked against their SHA-256. The models are stored
uncompressed in assets/ so the app can memory-map them.
Keep app.keystore (it is not in git): updates must be signed with the same key.
"""
import hashlib
import urllib.request
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

VERSION_CODE, VERSION_NAME = 4, "1.3"

ROOT = Path(__file__).resolve().parent
SDK = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk"
BT = SDK / "build-tools" / "34.0.0"
ANDROID_JAR = SDK / "platforms" / "android-34" / "android.jar"
JDK = Path(os.environ["JAVA_HOME"]) / "bin"
TP = ROOT / "third_party"
AAR = TP / "onnxruntime-android-1.32.0.aar"
MODEL = TP / "lama_fp32.onnx"
DET = TP / "det" / "ch_PP-OCRv4_det_infer.onnx"
# Real-ESRGAN general x4v3 exported by tools/export_sr.py (BSD-3-Clause), small enough for git
SR = ROOT / "models" / "sr-general-x4v3.onnx"
FETCH = {
    # big-lama exported to ONNX by Carve (Apache-2.0)
    MODEL: ("https://huggingface.co/Carve/LaMa-ONNX/resolve/main/lama_fp32.onnx",
            "1faef5301d78db7dda502fe59966957ec4b79dd64e16f03ed96913c7a4eb68d6"),
    # ONNX Runtime for Android (MIT)
    AAR: ("https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/"
          "onnxruntime-android-1.32.0.aar",
          "8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628"),
    # PaddleOCR PP-OCRv4 mobile text detector, ONNX by RapidOCR (Apache-2.0)
    DET: ("https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx",
          "d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9"),
}
OUT = ROOT / "out"
# the phone build is arm64 only; "python build.py x86_64" makes a test build for the emulator
ABI = sys.argv[1] if len(sys.argv) > 1 else "arm64-v8a"


def run(*args):
    args = [str(a) for a in args]
    print(">", " ".join(Path(args[0]).name if i == 0 else a for i, a in enumerate(args))[:200])
    subprocess.run(args, check=True)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fetch():
    for path, (url, digest) in FETCH.items():
        if path.exists():
            continue
        path.parent.mkdir(parents=True, exist_ok=True)
        print(f"> downloading {path.name}")
        tmp = path.with_suffix(path.suffix + ".part")
        urllib.request.urlretrieve(url, tmp)
        if sha256(tmp) != digest:
            tmp.unlink()
            sys.exit(f"{path.name}: checksum mismatch")
        tmp.rename(path)


def main():
    fetch()
    shutil.rmtree(OUT, ignore_errors=True)
    for d in ("classes", "gen", "ort", "assets", "dex"):
        (OUT / d).mkdir(parents=True)

    with zipfile.ZipFile(AAR) as z:
        z.extract("classes.jar", OUT / "ort")
        libs = [n for n in z.namelist() if n.startswith(f"jni/{ABI}/") and n.endswith(".so")]
        for n in libs:
            z.extract(n, OUT / "ort")
    ort_jar = OUT / "ort" / "classes.jar"

    for src, name in ((MODEL, "lama.onnx"), (DET, "det.onnx"), (SR, "sr.onnx")):
        try:
            os.link(src, OUT / "assets" / name)
        except OSError:
            shutil.copy(src, OUT / "assets" / name)

    run(BT / "aapt2.exe", "compile", "--dir", ROOT / "res", "-o", OUT / "res.zip")
    run(BT / "aapt2.exe", "link", "-o", OUT / "base.apk", "-I", ANDROID_JAR,
        "--manifest", ROOT / "AndroidManifest.xml", "--java", OUT / "gen",
        "-A", OUT / "assets", "-0", "onnx",
        "--min-sdk-version", "29", "--target-sdk-version", "34",
        "--version-code", VERSION_CODE, "--version-name", VERSION_NAME, OUT / "res.zip")

    sources = [str(p) for p in (ROOT / "src").rglob("*.java")] + [str(p) for p in (OUT / "gen").rglob("*.java")]
    run(JDK / "javac.exe", "-encoding", "utf-8", "-source", "8", "-target", "8", "-Xlint:-options",
        "-classpath", f"{ANDROID_JAR}{os.pathsep}{ort_jar}", "-d", OUT / "classes", *sources)
    classes = [str(p) for p in (OUT / "classes").rglob("*.class")]
    run(BT / "d8.bat", "--release", "--lib", ANDROID_JAR, "--min-api", "29",
        "--output", OUT / "dex", ort_jar, *classes)

    # final zip: aapt2 output as is (the model stays STORED), plus dex and native libs
    unsigned = OUT / "unsigned.apk"
    with zipfile.ZipFile(OUT / "base.apk") as zin, zipfile.ZipFile(unsigned, "w") as zout:
        for info in zin.infolist():
            zout.writestr(info, zin.read(info), compress_type=info.compress_type)
        for dex in sorted((OUT / "dex").glob("classes*.dex")):
            zout.write(dex, dex.name, compress_type=zipfile.ZIP_DEFLATED)
        for so in sorted((OUT / "ort" / "jni" / ABI).glob("*.so")):
            zout.write(so, f"lib/{ABI}/{so.name}", compress_type=zipfile.ZIP_DEFLATED)
    run(BT / "zipalign.exe", "-f", "-p", "4", unsigned, OUT / "aligned.apk")

    ks = ROOT / "app.keystore"
    if not ks.exists():
        run(JDK / "keytool.exe", "-genkeypair", "-keystore", ks, "-storepass", "android", "-keypass", "android",
            "-alias", "k", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=clean")
    apk = ROOT / ("clean.apk" if ABI == "arm64-v8a" else f"out/clean-{ABI}.apk")
    run(BT / "apksigner.bat", "sign", "--ks", ks, "--ks-pass", "pass:android", "--key-pass", "pass:android",
        "--out", apk, OUT / "aligned.apk")
    apk.with_name(apk.name + ".idsig").unlink(missing_ok=True)
    run(BT / "apksigner.bat", "verify", apk)
    print(f"built: {apk} ({apk.stat().st_size / 1e6:.0f} MB)")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as e:
        sys.exit(f"step failed: {e.cmd[0]}")
