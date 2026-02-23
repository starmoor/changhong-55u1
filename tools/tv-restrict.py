#!/usr/bin/env python3
"""改 /data/system/users/0/package-restrictions.xml 里应用的 enabled 状态，输出到新文件并打印改动摘要。

这台电视停用应用只能靠改这个文件（pm disable 走不通，见 NOTES）。Android 4.4 里每个用户的 <pkg name=.. enabled=..> 记录
优先于 packages.xml 的同名字段。

用法: tv-restrict.py <原文件> <输出> <3|1|omit> <包名>...
  3     停用（DISABLED_USER；YunOS tvmgr 的 enablePakcage 只会把状态 2 改回 1，不碰 3）
  1     启用
  omit  删掉 enabled 属性，回到系统默认
包名没有记录时在 </package-restrictions> 前新建一条；改动后文件必须仍是合法 XML，且 <pkg 记录数只增不少。
"""
import difflib
import re
import sys
import xml.etree.ElementTree as ET


def main():
    if len(sys.argv) >= 2 and sys.argv[1] in ("-h", "--help"):
        print(__doc__.strip())
        return
    if len(sys.argv) < 5:
        sys.exit("用法: tv-restrict.py <原文件> <输出> <3|1|omit> <包名>...")

    src, dst, val, pkgs = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4:]
    if val not in ("3", "1", "omit"):
        sys.exit("enabled 值只能是 3 / 1 / omit")

    with open(src, "rb") as f:
        text = f.read().decode("utf-8")
    ET.fromstring(text.encode("utf-8"))  # 原文件本身必须是合法 XML
    before = text.count("<pkg ")
    out = text

    for p in pkgs:
        if not re.fullmatch(r"[A-Za-z0-9_.]+", p):
            sys.exit("包名不对: %r" % p)
        pat = re.compile(r'<pkg\b[^>]*\bname="%s"[^>]*>' % re.escape(p))
        m = pat.search(out)
        if m is None:
            if val == "omit":
                print("%-36s 没有记录，不用改" % p)
                continue
            if out.count("</package-restrictions>") != 1:
                sys.exit("原文件里 </package-restrictions> 不是恰好一个，放弃")
            out = out.replace(
                "</package-restrictions>",
                '    <pkg name="%s" enabled="%s" />\n</package-restrictions>' % (p, val),
            )
            print("%-36s (无记录) -> enabled=%s" % (p, val))
            continue

        tag = m.group(0)
        cur = re.search(r'\benabled="([^"]*)"', tag)
        old = cur.group(1) if cur else None
        if val == "omit":
            new = tag[:cur.start()] + tag[cur.end():] if cur else tag
            new = re.sub(r"  +", " ", new)
        elif cur:
            new = tag[:cur.start(1)] + val + tag[cur.end(1):]
        else:
            # 不依赖 name 属性必须紧跟在 <pkg 之后
            new = re.sub(r'(\bname="%s")' % re.escape(p), r'\1 enabled="%s"' % val, tag, count=1)
        out = out[:m.start()] + new + out[m.end():]
        print("%-36s enabled=%s -> %s" % (p, old or "默认", val if val != "omit" else "(默认)"))

    ET.fromstring(out.encode("utf-8"))
    after = out.count("<pkg ")
    if after < before or after > before + len(pkgs):
        sys.exit("<pkg 记录数不对: %d -> %d" % (before, after))
    if not out.lstrip().startswith("<?xml") or out.count("</package-restrictions>") != 1:
        sys.exit("输出文件的头/尾不对")

    with open(dst, "wb") as f:
        f.write(out.encode("utf-8"))
    sys.stderr.writelines(difflib.unified_diff(text.splitlines(True), out.splitlines(True), "old", "new", n=0))


if __name__ == "__main__":
    main()
