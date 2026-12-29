"""Run inside the unpacked Jep 4.3.1 source directory, using CPython 3.12 x64."""
import os
from pathlib import Path
import subprocess
import sys

if sys.platform != "win32" or sys.version_info[:2] != (3, 12):
    raise SystemExit("Use 64-bit Windows CPython 3.12")
jdk = Path(os.environ["JAVA_HOME"])
python = Path(sys.base_prefix)
src = Path("src/main")
if not (src / "python/jep/version.py").exists() or "4.3.1" not in (src / "python/jep/version.py").read_text("utf8"):
    raise SystemExit("Run from the unpacked jep-4.3.1 directory")
out = Path("build/demo")
out.mkdir(parents=True, exist_ok=True)

def run(*args):
    subprocess.run(args, check=True)

run(jdk / "bin/javac.exe", "-encoding", "UTF-8", "-d", out / "classes",
    "-h", out / "include", *sorted((src / "java").rglob("*.java")))
run(jdk / "bin/jar.exe", "cf", out / "jep.jar", "-C", out / "classes", ".",
    "-C", src / "resources", ".")
run("gcc", "-shared", "-DPACKAGE=jep", "-DUSE_DEALLOC=1", "-DJEP_NUMPY_ENABLED=0",
    '-DVERSION="4.3.1"', '-DPYTHON_LDLIBRARY="python312.dll"', "-DWIN32=1",
    "-I", python / "include", "-I", jdk / "include", "-I", jdk / "include/win32",
    "-I", src / "c/Include", "-I", out / "include", *sorted((src / "c").rglob("*.c")),
    python / "libs/python312.lib", jdk / "lib/jvm.lib", "-o", out / "jep.dll")
