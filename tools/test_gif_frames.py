"""Run the production GIF frame reader regression using a JDK 17+ and the Python standard library."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def jdk_tool(name):
    executable = name + (".exe" if os.name == "nt" else "")
    if os.environ.get("JAVA_HOME"):
        path = Path(os.environ["JAVA_HOME"]) / "bin" / executable
        if path.is_file():
            return str(path)
    path = shutil.which(executable)
    if path is None:
        raise SystemExit("JDK 17+ required. Set JAVA_HOME or put java and javac on PATH.")
    return path


def main():
    root = Path(__file__).resolve().parents[1]
    parser = root / "app/src/main/java/com/stickerpocket/app/GifFrameProbe.java"
    test = root / "tests/GifFrameProbeTest.java"
    with tempfile.TemporaryDirectory(prefix="sticker-gif-test-") as classes:
        subprocess.run([jdk_tool("javac"), "--release", "17", "-encoding", "UTF-8",
                        "-d", classes, parser, test], check=True)
        subprocess.run([jdk_tool("java"), "-cp", classes,
                        "com.stickerpocket.app.GifFrameProbeTest"], check=True)


if __name__ == "__main__":
    main()
