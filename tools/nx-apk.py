#!/usr/bin/env python3
"""读 APK 的基本信息（aapt2 dump badging）。
用法: nx-apk.py meta <apk> <pkg|vc>
  pkg  输出包名
  vc   输出 versionCode
"""
import glob
import os
import re
import shutil
import subprocess
import sys


def version_key(path):
    ver = os.path.basename(os.path.dirname(path))
    return tuple(int(x) for x in re.findall(r"\d+", ver))


def find_aapt2():
    if os.environ.get("AAPT2"):
        return os.environ["AAPT2"]
    sdk_candidates = [
        os.environ.get("ANDROID_SDK_ROOT"),
        os.environ.get("ANDROID_HOME"),
        os.path.expanduser("~/Library/Android/sdk"),
        os.path.expanduser("~/Android/Sdk"),
    ]
    for sdk in sdk_candidates:
        if sdk and os.path.isdir(sdk):
            hits = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "aapt2")), key=version_key)
            if hits:
                return hits[-1]
    found = shutil.which("aapt2")
    if found:
        return found
    sys.exit("找不到 aapt2，请设置 ANDROID_SDK_ROOT 或 AAPT2 环境变量")


def main():
    if len(sys.argv) >= 2 and sys.argv[1] in ("-h", "--help"):
        print(__doc__.strip())
        return
    if len(sys.argv) != 4 or sys.argv[1] != "meta" or sys.argv[3] not in ("pkg", "vc"):
        sys.exit("用法: nx-apk.py meta <apk> <pkg|vc>")

    apk_path, field = sys.argv[2], sys.argv[3]
    try:
        res = subprocess.run([find_aapt2(), "dump", "badging", apk_path], capture_output=True, text=True, check=True)
    except subprocess.CalledProcessError as e:
        sys.exit("aapt2 解析失败: %s" % (e.stderr.strip() or e))

    m = re.search(r"^package: name='([^']*)' versionCode='(\d+)'", res.stdout, re.M)
    if not m:
        sys.exit("读不出 APK 的包名/versionCode")
    print({"pkg": m.group(1), "vc": m.group(2)}[field])


if __name__ == "__main__":
    main()
