"""Compile the active desktop shader for the two Impeller backends."""
import argparse
import hashlib
import os
import re
import subprocess
from pathlib import Path

native = Path(__file__).resolve().parent
import sys
project = next(parent for parent in native.parents if (parent / "app/build.gradle.kts").is_file())
tools = Path(os.environ.get("FLUTTER_SHADER_TOOLS", project.parent.parent / "analysis/mi-gallery-20261018/flutter-tools"))
output = project / "app/build/home-native"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--output", type=Path, default=output)
parser.add_argument("--header", type=Path)
args = parser.parse_args()
output = args.output
output.mkdir(parents=True, exist_ok=True)
source = native / "payload/kyant_folder_scene.frag"
destination = args.header or source.with_name("kyant_shader_folder_scene.generated.h")
text = source.read_text(encoding="utf-8")
# The same arithmetic runs in the widget AGSL and the launcher GLSL.
shared = (native / "DesktopGlasmioOptics.kt").read_text(encoding="utf-8")
optics, = re.findall(r'const val DESKTOP_GLASMIO_OPTICS = """(.*?)"""', shared, re.S)
assert text.count("// DESKTOP_GLASMIO_OPTICS") == 1
text = text.replace("// DESKTOP_GLASMIO_OPTICS", re.sub(r"\bfloat([234])\b", r"vec\1", optics))
source = output / "kyant_folder_scene.frag"
source.write_text(text, encoding="utf-8")
stage = output / "kyant-folder-scene.iplr"
prefix = "home_" + hashlib.sha256(text.encode()).hexdigest()[:16] + "_"

# 已经生成过的头文件，只要里面的入口前缀与本份 .frag 的哈希对得上，就是这次要产出的那份，
# 直接复用；对不上（改了着色器）才需要 impellerc 重新编译。CI 没有 Flutter 工具链，
# 这一步让它按证据跳过，而不是硬失败或盲目跳过。
tools_value = os.environ.get('FLUTTER_SHADER_TOOLS')
if not tools_value:
    if destination.is_file() and prefix in destination.read_text(encoding="utf-8"):
        print(f"reuse {destination.name}: prefix {prefix} matches {source.name}")
        sys.exit(0)
    sys.exit("FLUTTER_SHADER_TOOLS is required: " + destination.name + " does not match " + source.name)
tools = Path(tools_value)
impellerc = tools / "impellerc.exe"
if not impellerc.is_file():
    impellerc = tools / "impellerc"
subprocess.run(
    [str(impellerc), "--runtime-stage-vulkan", "--runtime-stage-gles", "--iplr",
     "--entry-point-prefix=" + prefix, "--input=" + str(source), "--sl=" + str(stage),
     "--spirv=" + str(output / "kyant-folder-scene.spv"), "--include=" + str(tools / "shader_lib")],
    check=True,
)
offset = 0
fields = []
for kind, name, count in re.findall(r"uniform\s+(float|vec[234])\s+(\w+)\s*(?:\[(\d+)\])?\s*;", text):
    fields.append(f"static constexpr unsigned kHome_{name}={offset};")
    offset += (1 if kind == "float" else int(kind[-1])) * int(count or 1)
assert fields[-12:] == [
    "static constexpr unsigned kHome_sceneFlags=141;",
    "static constexpr unsigned kHome_edgeAppearance=143;",
    "static constexpr unsigned kHome_tiltedTextureToLocal=144;",
    "static constexpr unsigned kHome_tiltedTextureToDesktop=148;",
    "static constexpr unsigned kHome_baseColor=152;",
    "static constexpr unsigned kHome_desktopBlur=156;",
    "static constexpr unsigned kHome_linearBackdrop=157;",
    "static constexpr unsigned kHome_desktopGlassRole=158;",
    "static constexpr unsigned kHome_projectionSlope=159;",
    "static constexpr unsigned kHome_projectionIntercept=163;",
    "static constexpr unsigned kHome_glasmio=165;",
    "static constexpr unsigned kHome_glasmioDarkWeight=166;",
]
assert offset == 167
blob = stage.read_bytes()
assert blob[4:8] == b"IPLR"
lines = ["#pragma once", "static const unsigned char kHomeKyantShader[]={" + ",".join(map(str, blob)) + "};",
         *fields, f"static constexpr unsigned kHomeUniformBytes={4 * offset};"]
destination.write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"PASS Vulkan/GLES desktop shader, {4 * offset} uniform bytes")
