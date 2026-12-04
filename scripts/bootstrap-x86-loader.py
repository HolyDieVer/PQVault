"""Prepare signed Arch x86_64 runtime libraries for QEMU AAPT2 on an ARM host."""
from pathlib import Path
import subprocess
import urllib.error
import urllib.parse
import urllib.request

root = Path(__file__).resolve().parent.parent
downloads = root / ".tools/downloads"
runtime = root / ".tools/x86_64"
downloads.mkdir(parents=True, exist_ok=True)
runtime.mkdir(parents=True, exist_ok=True)

packages = [
    ("glibc", "glibc-2.44+r78+gfcfb867c58ab-1-x86_64.pkg.tar.zst"),
    ("libgcc", "libgcc-16.2.1+r23+gd564253eb6c8-1-x86_64.pkg.tar.zst"),
]

for name, filename in packages:
    package = downloads / filename
    signature = downloads / (filename + ".sig")
    for suffix, destination in [("", package), (".sig", signature)]:
        if not destination.exists():
            encoded = urllib.parse.quote(filename + suffix)
            urls = ["https://geo.mirror.pkgbuild.com/core/os/x86_64/" + encoded,
                    f"https://archive.archlinux.org/packages/{name[0]}/{name}/" + encoded]
            for index, url in enumerate(urls):
                try:
                    urllib.request.urlretrieve(url, destination)
                    break
                except urllib.error.HTTPError as error:
                    if error.code != 404 or index == len(urls) - 1:
                        raise
    subprocess.run(["pacman-key", "--verify", str(signature), str(package)], check=True)
    subprocess.run(["bsdtar", "-xf", str(package), "-C", str(runtime)], check=True)

subprocess.run(["bash", str(root / "scripts/aapt2-arm-host.sh"), "version"], check=True)
