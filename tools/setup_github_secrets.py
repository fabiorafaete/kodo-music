"""Send the signing key to the GitHub repository, as encrypted secrets that only its Actions can read.

    python tools/setup_github_secrets.py owner/repository

Run it once, after creating the repository. Uses the GitHub CLI (gh), already signed in, and reads keystore.properties.
Nothing is shown on the screen.
"""
import base64
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent


def main() -> int:
    if len(sys.argv) != 2 or "/" not in sys.argv[1]:
        print(__doc__)
        return 2
    lines = (ROOT / "keystore.properties").read_text(encoding="utf-8").splitlines()
    key = dict(line.strip().split("=", 1) for line in lines if "=" in line and not line.startswith("#"))
    secrets = {
        "KEYSTORE_BASE64": base64.b64encode((ROOT / key["storeFile"]).read_bytes()).decode(),
        "KEYSTORE_PASSWORD": key["storePassword"],
        "KEY_ALIAS": key["keyAlias"],
        "KEY_PASSWORD": key["keyPassword"],
    }
    for name, value in secrets.items():
        # By the standard input: an argument would be visible to other programs.
        subprocess.run(["gh", "secret", "set", name, "--repo", sys.argv[1]], input=value, text=True, check=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
