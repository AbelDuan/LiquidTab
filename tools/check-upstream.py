#!/usr/bin/env python3
"""比对上游 LiquidTab 与本地 fork 的版本标识。

上游发新版会改 app/build.gradle.kts 的 versionCode/versionName（以及可能的
applicationId）；这里把两边的数字并列打出来，不一致就提示需要合入。

用法：
    python3 tools/check-upstream.py            # 只看结论
    python3 tools/check-upstream.py --verbose  # 连上游提交一起列
"""
import json
import re
import sys
import urllib.request

UPSTREAM = "big-dictator/LiquidTab"
UA = {"User-Agent": "liquidtab-fork-check"}


def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=20) as r:
        return r.read().decode("utf-8")


def gradle_ids(ref):
    for path in ("app/build.gradle.kts", "app/build.gradle"):
        try:
            text = get(f"https://raw.githubusercontent.com/{UPSTREAM}/{ref}/{path}")
        except Exception:
            continue
        def pick(pattern):
            m = re.search(pattern, text)
            return m.group(1) if m else None
        return {
            "applicationId": pick(r'applicationId\s*=?\s*"([^"]+)"'),
            "versionCode": pick(r"versionCode\s*=?\s*(\d+)"),
            "versionName": pick(r'versionName\s*=?\s*"([^"]+)"'),
        }
    return None


def local_ids():
    text = open("app/build.gradle.kts", encoding="utf-8").read()
    def pick(pattern):
        m = re.search(pattern, text)
        return m.group(1) if m else None
    return {
        "applicationId": pick(r'applicationId\s*=?\s*"([^"]+)"'),
        "versionCode": pick(r"versionCode\s*=?\s*(\d+)"),
        "versionName": pick(r'versionName\s*=?\s*"([^"]+)"'),
    }


def main():
    releases = json.loads(get(f"https://api.github.com/repos/{UPSTREAM}/releases?per_page=1"))
    if not releases:
        print("上游没有任何 release")
        return 1
    latest = releases[0]
    tag = latest["tag_name"]
    upstream = gradle_ids(tag) or {}
    local = local_ids()
    print(f"上游最新 release : {tag}（{latest['published_at']}）")
    print(f"上游 tag 内声明  : {upstream}")
    print(f"本地声明         : {local}")
    drift = [k for k in ("applicationId", "versionCode", "versionName")
             if upstream.get(k) and upstream.get(k) != local.get(k)]
    if drift:
        print(f"\n需要动作：{', '.join(drift)} 与上游不一致")
        print("步骤：git fetch upstream --tags && git diff <base>...{0} 后按需合入补丁".format(tag))
        return 2
    print("\n版本标识与上游一致；上游若已发新内容，看提交差异即可。")
    if "--verbose" in sys.argv:
        commits = json.loads(get(f"https://api.github.com/repos/{UPSTREAM}/commits?per_page=5"))
        for c in commits:
            print(" ", c["sha"][:8], c["commit"]["committer"]["date"], c["commit"]["message"].splitlines()[0][:60])
    return 0


if __name__ == "__main__":
    sys.exit(main())
