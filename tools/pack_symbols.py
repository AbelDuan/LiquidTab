#!/usr/bin/env python3
"""用上游发布包里那套符号资源替换依赖自带的完整目录。

glasmio-icons 的 AAR 带 75 个分片（gzip JSON，未压缩约 72MB），上游 3.0.1 的正式包
只带 4 个（0/1/index/names，预渲染 PNG，共 1.2MB、176 个符号）。这里把 APK 里
assets/glasmio/sfcompose/ 整体换掉，其余条目原样复制；改完由 zipalign + apksigner 收尾。

用法：python3 tools/pack_symbols.py <in.apk> <out.apk>
"""
import os
import sys
import zipfile

PREFIX = "assets/glasmio/sfcompose/"
ASSETS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "fork", "glasmio-assets",
                      "glasmio", "sfcompose")


def main():
    src, dst = sys.argv[1], sys.argv[2]
    kept = 0
    dropped = 0
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            if item.filename.startswith(PREFIX):
                dropped += 1
                continue
            data = zin.read(item.filename)
            out = zipfile.ZipInfo(item.filename, date_time=item.date_time)
            out.compress_type = item.compress_type
            out.external_attr = item.external_attr
            zout.writestr(out, data)
            kept += 1
        for name in sorted(os.listdir(ASSETS)):
            path = os.path.join(ASSETS, name)
            if not os.path.isfile(path):
                continue
            with open(path, "rb") as fh:
                zout.writestr(PREFIX + name, fh.read())
    print(f"重写 {dst}: 保留 {kept} 条，移除 {dropped} 条符号分片，装入 4 条上游资源")
    print(f"体积 {os.path.getsize(src)/1048576:.1f}MB -> {os.path.getsize(dst)/1048576:.1f}MB")


if __name__ == "__main__":
    main()
