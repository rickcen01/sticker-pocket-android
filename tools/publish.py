"""Package a signed Android update and push the committed release to both project mirrors."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

PROJECT = Path(__file__).resolve().parent.parent
DIST = PROJECT / "dist"
APK = "StickerPocket.apk"
MANIFEST = "android-update.json"
PACKAGE = "com.stickerpocket.app"
SIGNER = "0caf806b63a0efd7ce4f883c46077af4a4ff6d32d2bce5ffc882fe89282aa204"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def run(*args, cwd=PROJECT):
    return subprocess.run(args, cwd=cwd, check=True, stdout=subprocess.PIPE,
                          encoding="utf-8", errors="replace").stdout.strip()


def write_manifest(path, data):
    with tempfile.NamedTemporaryFile("w", encoding="utf-8", dir=path.parent, delete=False) as out:
        json.dump(data, out, indent=2, ensure_ascii=False)
        out.write("\n")
    os.replace(out.name, path)


def android_tools():
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    if not sdk:
        raise ValueError("请设置 ANDROID_HOME。")
    versions = [p for p in (Path(sdk) / "build-tools").iterdir()
                if re.fullmatch(r"\d+(\.\d+)+", p.name)]
    latest = max(versions, key=lambda p: tuple(map(int, p.name.split("."))))
    return (latest / ("aapt.exe" if os.name == "nt" else "aapt"),
            latest / ("apksigner.bat" if os.name == "nt" else "apksigner"))


def package(apk, notes):
    aapt, signer = android_tools()
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        verified = work / APK
        shutil.copyfile(apk, verified)
        output = run(signer, "verify", "--print-certs", APK, cwd=work)
        signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]+)$", output, re.M)
        if [s.lower() for s in signers] != [SIGNER]:
            raise ValueError("APK 签名与已分发的表情口袋版本不一致。")
        info = run(aapt, "dump", "badging", APK, cwd=work)
        meta = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", info, re.M)
        if not meta or meta[1] != PACKAGE or "application-debuggable" in info:
            raise ValueError("请选择表情口袋的正式发布 APK。")
        version, code = meta[3], int(meta[2])
        if not re.fullmatch(r"[0-9]+(?:\.[0-9]+){1,3}", version) or code < 1:
            raise ValueError("APK 版本无效。")
        sha = digest(verified)
        target = DIST / version
        latest = DIST / MANIFEST
        if latest.exists():
            prev = json.loads(latest.read_text(encoding="utf-8"))
            old = prev["android"]
            if code < old["versionCode"] or (code == old["versionCode"] and
                    (sha != old["sha256"] or version != prev["version"])):
                raise ValueError("新构建须递增 versionCode，已发布的版本不能替换。")
        target.mkdir(parents=True, exist_ok=True)
        destination = target / APK
        if destination.exists() and digest(destination) != sha:
            raise ValueError("该版本目录已有不同的 APK，请提高版本号。")
        if not destination.exists():
            with tempfile.NamedTemporaryFile(dir=target, delete=False) as tmp, verified.open("rb") as src:
                shutil.copyfileobj(src, tmp)
            os.replace(tmp.name, destination)
        release = {"version": version, "notes": notes, "android": {"versionCode": code, "sha256": sha, "url": APK}}
        write_manifest(target / MANIFEST, release)
        release["android"]["url"] = version + "/" + APK
        write_manifest(latest, release)
        print(f"{version} ({code})  SHA-256 {sha}")


def push():
    if run("git", "branch", "--show-current") != "main" or run("git", "status", "--porcelain"):
        raise ValueError("请先在 main 提交本次源码、APK 和更新清单。")
    data = json.loads((DIST / MANIFEST).read_text(encoding="utf-8"))
    version, android = data["version"], data["android"]
    if not re.fullmatch(r"[0-9]+(?:\.[0-9]+){1,3}", version) or android["url"] != version + "/" + APK:
        raise ValueError("发布清单中的版本或 APK 路径不正确。")
    apk = DIST / android["url"]
    release = json.loads((apk.parent / MANIFEST).read_text(encoding="utf-8"))
    if release != {**data, "android": {**android, "url": APK}} or digest(apk) != android["sha256"]:
        raise ValueError("版本清单或 APK 内容与最新清单不一致。")
    run("git", "ls-files", "--error-unmatch", apk.relative_to(PROJECT), (apk.parent / MANIFEST).relative_to(PROJECT), "dist/" + MANIFEST)
    for remote, host in (("origin", "github.com"), ("gitlab", "gitlab.com")):
        url = run("git", "remote", "get-url", "--push", remote)
        if not re.fullmatch(r"(?:https://" + re.escape(host) + r"/|git@" + re.escape(host)
                            + r":)[\w./-]+/sticker-pocket-android(?:\.git)?", url):
            raise ValueError(f"请核对 {remote} 是否指向 {host} 上的表情口袋专用仓库。")
    tag = "v" + version
    if run("git", "tag", "--list", tag):
        if run("git", "rev-list", "-n", "1", tag) != run("git", "rev-parse", "HEAD"):
            raise ValueError(f"{tag} 已指向另一个提交。")
    else:
        run("git", "tag", tag)
    for remote in ("origin", "gitlab"):
        subprocess.run(["git", "push", "--atomic", remote, "HEAD:refs/heads/main", f"refs/tags/{tag}"],
                       cwd=PROJECT, check=True)
        print(f"{remote} 已同步 {tag}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    prep = actions.add_parser("package", help="核对正式 APK，生成 dist/ 和两个更新清单")
    prep.add_argument("apk", type=Path)
    prep.add_argument("--notes", required=True)
    actions.add_parser("push", help="将 main 和对应版本标签同步至 GitHub、GitLab")
    args = parser.parse_args()
    try:
        if args.action == "package":
            package(args.apk, args.notes)
        else:
            push()
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
