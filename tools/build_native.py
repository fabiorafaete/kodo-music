"""Build the native libraries for the three Android architectures and put them in the app.

    python tools/build_native.py            the commit of native.lock, from GitHub (what a release uses)
    python tools/build_native.py --local    the folder ../videourl_rust, as it is (development)
    python tools/build_native.py --voice    only libkodovoice.so, from the folder voice of this repository

libvideourl.so comes from its own repository and libkodovoice.so, the assistant, from this one.

Needs Rust with the Android targets, cargo-ndk and ANDROID_NDK_HOME. The app loads old downloaded rules only while its
version does not change, so raise "version" in config/rules.json of videourl whenever the rules change.
"""
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
LIBS = ROOT / "app/src/main/jniLibs"
JAVA = ROOT / "app/src/main/java/com/youtubelite/app"
VIDEO = ("videourl", JAVA / "nativebridge/NativeBridge.kt")
VOICE = ("kodovoice", JAVA / "voice/VoiceBridge.kt")
ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")
MIN_SDK = "30"


def run(*command: str, cwd: pathlib.Path) -> None:
    subprocess.run(command, cwd=cwd, check=True)


def locked() -> dict[str, str]:
    lines = (ROOT / "native.lock").read_text(encoding="utf-8").splitlines()
    return dict(line.split("=", 1) for line in lines if line and not line.startswith("#"))


def checkout(folder: pathlib.Path) -> pathlib.Path:
    lock = locked()
    run("git", "init", "-q", cwd=folder)
    run("git", "fetch", "-q", "--depth", "1", lock["repository"], lock["commit"], cwd=folder)
    run("git", "checkout", "-q", "FETCH_HEAD", cwd=folder)
    return folder


def missing_functions(library: pathlib.Path, bridge: pathlib.Path) -> list[str]:
    """Functions the app declares and the library does not have: they would only fail on the phone."""
    data = library.read_bytes()
    names = re.findall(r"external fun (\w+)", bridge.read_text(encoding="utf-8"))
    owner = f"Java_com_youtubelite_app_{bridge.parent.name}_{bridge.stem}"
    return [n for n in names if f"{owner}_{n}\0".encode() not in data]


def build(source: pathlib.Path, out: pathlib.Path, name: str, bridge: pathlib.Path) -> None:
    # Error messages of Rust have the path of the source: leave the folders of this computer out of the app.
    cargo = os.environ.get("CARGO_HOME") or str(pathlib.Path.home() / ".cargo")
    os.environ["RUSTFLAGS"] = f"--remap-path-prefix={cargo}=cargo --remap-path-prefix={source}={name}"
    targets = [part for abi in ABIS for part in ("-t", abi)]
    run("cargo", "ndk", *targets, "-P", MIN_SDK, "-o", str(out), "build", "--release", "--lib", cwd=source)
    for abi in ABIS:
        library = out / abi / f"lib{name}.so"
        missing = missing_functions(library, bridge)
        if missing:
            sys.exit(f"{abi}: the library does not have {', '.join(missing)}")
    for abi in ABIS:
        (LIBS / abi).mkdir(parents=True, exist_ok=True)
        shutil.copyfile(out / abi / f"lib{name}.so", LIBS / abi / f"lib{name}.so")
        print(f"{name} {abi}: {(LIBS / abi / f'lib{name}.so').stat().st_size} bytes")


def main() -> int:
    if sys.argv[1:] not in ([], ["--local"], ["--voice"]):
        print(__doc__)
        return 2
    if not os.environ.get("ANDROID_NDK_HOME"):
        sys.exit("ANDROID_NDK_HOME is not set")
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as temp:
        folder = pathlib.Path(temp)
        build(ROOT / "voice", folder / "voice", *VOICE)
        if sys.argv[1:] == ["--voice"]:
            return 0
        if sys.argv[1:]:
            source = ROOT.parent / "videourl_rust"
        else:
            (folder / "source").mkdir()
            source = checkout(folder / "source")
        build(source, folder / "libs", *VIDEO)
    return 0


if __name__ == "__main__":
    sys.exit(main())
