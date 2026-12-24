"""Check the version and gather the files of a release.

    python tools/release.py check [tag]     the version is valid, has notes and matches the tag
    python tools/release.py pack <folder>   checks the signed APK and writes the release files in a new folder

A release has KodoMusic.apk, for people and for the updater, and SHA256SUMS. See docs/updates.md.
"""
import hashlib
import os
import pathlib
import re
import shutil
import subprocess
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
APK = ROOT / "app/build/outputs/apk/release/app-release.apk"
APK_NAME = "KodoMusic.apk"          # installed versions look for this name


def properties() -> dict[str, str]:
    lines = (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
    return dict(line.strip().split("=", 1) for line in lines if "=" in line and not line.startswith("#"))


def version() -> str:
    return properties()["appVersion"]


def notes_file() -> pathlib.Path:
    """A test version uses what is not published yet."""
    return ROOT / f"release-notes/pt-BR/{'unreleased' if '-' in version() else version()}.md"


def problems(tag: str = "") -> list[str]:
    current = version()
    if not re.fullmatch(r"\d+\.\d{1,2}\.\d{1,2}(-alpha\.\d{1,2})?", current):
        return [f'appVersion is "{current}": use 1.0.0 or 1.0.0-alpha.1']
    found = []
    if tag and tag != f"v{current}":
        found.append(f'the tag is "{tag}", expected "v{current}"')
    notes = notes_file()
    place = notes.relative_to(ROOT).as_posix()
    if not notes.is_file():
        return found + [f"{place} is missing: write the notes of this version"]
    lines = notes.read_text(encoding="utf-8").splitlines()
    if not any(line.startswith("- ") for line in lines):
        found.append(f"{place} has no changes")
    if "-" not in current and not re.fullmatch(rf"## \[{re.escape(current)}\] - \d{{4}}-\d\d-\d\d", lines[0]):
        found.append(f'{place} must start with "## [{current}] - year-month-day"')
    changelog = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    if "-" not in current and f"## [{current}] - " not in changelog:
        found.append(f"CHANGELOG.md has no version {current}")
    return found


def build_tool(name: str) -> str:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") \
        or os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk")
    ending = {"apksigner": ".bat", "aapt": ".exe"}[name] if os.name == "nt" else ""
    found = sorted(pathlib.Path(sdk, "build-tools").glob(f"*/{name}{ending}"))
    if not found:
        sys.exit(f"{name} not found in {sdk}")
    return str(found[-1])


def output(*command: str) -> str:
    return subprocess.run(command, capture_output=True, text=True, encoding="utf-8", check=True).stdout


def apk_problems() -> list[str]:
    if not APK.is_file():
        return ["the signed APK is missing: run gradlew assembleRelease with the signing key"]
    found = []
    # Another key would leave every installed copy without updates, for good.
    signers = re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", output(build_tool("apksigner"), "verify", "--print-certs", str(APK)))
    if signers != [properties()["signingCertificateSha256"]]:
        found.append("the APK was not signed with the key of the app")
    badge = output(build_tool("aapt"), "dump", "badging", str(APK))
    name = re.search(r"versionName='([^']+)'", badge).group(1)
    if name != version():
        found.append(f'the APK is version "{name}", expected "{version()}"')
    packed = set(re.findall(r"'([^']+)'", re.search(r"^native-code: (.+)$", badge, re.M).group(1))) if "native-code" in badge else set()
    if packed != {"arm64-v8a", "armeabi-v7a", "x86_64"}:
        found.append("the APK does not have the native library of every architecture: run tools/build_native.py")
    if "application-debuggable" in badge or "testOnly" in badge:
        found.append("the APK can be debugged: publish only the release build")
    with zipfile.ZipFile(APK) as files:
        found += [f"{name} has the path of a folder of a person" for name in files.namelist()
                  if has_personal_path(files.read(name))]
    return found


def has_personal_path(data: bytes) -> bool:
    return re.search(rb"[A-Z]:[/\\]Users[/\\]\w|/Users/\w+/|/home/\w+/", data) is not None


def pack(out: pathlib.Path) -> list[str]:
    found = apk_problems()
    if found:
        return found
    if out.exists():
        return [f"{out} already exists"]
    out.mkdir(parents=True)
    shutil.copyfile(APK, out / APK_NAME)
    digest = hashlib.sha256(APK.read_bytes()).hexdigest()
    (out / "SHA256SUMS").write_text(f"# KodoMusic {version()}\n{digest}  {APK_NAME}\n", encoding="utf-8", newline="\n")
    (out / "release-notes.md").write_text(notes_file().read_text(encoding="utf-8"), encoding="utf-8", newline="\n")
    print(f"Kodo Music {version()}: {APK_NAME} and SHA256SUMS in {out}")
    return []


def main() -> int:
    args = sys.argv[1:]
    if args[:1] == ["check"] and len(args) <= 2:
        found = problems(args[1] if len(args) == 2 else "")
    elif args[:1] == ["pack"] and len(args) == 2:
        found = problems() or pack(pathlib.Path(args[1]).resolve())
    else:
        print(__doc__)
        return 2
    for problem in found:
        print(problem)
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
