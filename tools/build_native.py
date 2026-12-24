"""Build libvideourl.so for the three Android architectures and put it in the app.

    python tools/build_native.py            the commit of native.lock, from GitHub (what a release uses)
    python tools/build_native.py --local    the folder ../videourl_rust, as it is (development)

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
BRIDGE = ROOT / "app/src/main/java/com/youtubelite/app/nativebridge/NativeBridge.kt"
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


def missing_functions(library: pathlib.Path) -> list[str]:
    """Functions the app declares and the library does not have: they would only fail on the phone."""
    data = library.read_bytes()
    names = re.findall(r"external fun (\w+)", BRIDGE.read_text(encoding="utf-8"))
    return [n for n in names if f"Java_com_youtubelite_app_nativebridge_NativeBridge_{n}\0".encode() not in data]


def build(source: pathlib.Path, out: pathlib.Path) -> None:
    # Error messages of Rust have the path of the source: leave the folders of this computer out of the app.
    cargo = os.environ.get("CARGO_HOME") or str(pathlib.Path.home() / ".cargo")
    os.environ["RUSTFLAGS"] = f"--remap-path-prefix={cargo}=cargo --remap-path-prefix={source}=videourl"
    targets = [part for abi in ABIS for part in ("-t", abi)]
    run("cargo", "ndk", *targets, "-P", MIN_SDK, "-o", str(out), "build", "--release", cwd=source)
    for abi in ABIS:
        library = out / abi / "libvideourl.so"
        missing = missing_functions(library)
        if missing:
            sys.exit(f"{abi}: the library does not have {', '.join(missing)}")
    for abi in ABIS:
        (LIBS / abi).mkdir(parents=True, exist_ok=True)
        shutil.copyfile(out / abi / "libvideourl.so", LIBS / abi / "libvideourl.so")
        print(f"{abi}: {(LIBS / abi / 'libvideourl.so').stat().st_size} bytes")


def main() -> int:
    if sys.argv[1:] not in ([], ["--local"]):
        print(__doc__)
        return 2
    if not os.environ.get("ANDROID_NDK_HOME"):
        sys.exit("ANDROID_NDK_HOME is not set")
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as temp:
        folder = pathlib.Path(temp)
        if sys.argv[1:]:
            source = ROOT.parent / "videourl_rust"
        else:
            (folder / "source").mkdir()
            source = checkout(folder / "source")
        build(source, folder / "libs")
    return 0


if __name__ == "__main__":
    sys.exit(main())
