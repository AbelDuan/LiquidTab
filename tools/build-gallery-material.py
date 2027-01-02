"""Build the packaged arm64 material or run the portable engine/geometry checks."""
from pathlib import Path
import subprocess
import os
import sys
import tempfile

project = Path(__file__).resolve().parents[1]
main = project / 'app/src/main'
native = main / 'java/io/github/offlineglass/hook/adapters/mi_gallery/native'
xz = native.parents[1] / 'mi_home/native/inprocess/xz'
test = sys.argv[1:2] == ['--test']
bin_dir = Path(os.environ.get('ANDROID_NDK_HOME', 'D:/CodexAndroidBuild/sdk/ndk/android-ndk-r30')) / 'toolchains/llvm/prebuilt/windows-x86_64/bin'
cc = 'gcc' if test else bin_dir / 'aarch64-linux-android35-clang.cmd'
cxx = 'g++' if test else bin_dir / 'aarch64-linux-android35-clang++.cmd'
flags = ['-O2', '-DXZ_USE_CRC64', '-I'+str(native), '-fPIC', '-fvisibility=hidden']
with tempfile.TemporaryDirectory() as temp:
    objects = []
    for name in ['xz_crc32', 'xz_crc64', 'xz_dec_lzma2', 'xz_dec_stream']:
        obj = Path(temp) / (name + '.o')
        subprocess.run([cc, *flags, '-c', xz / (name + '.c'), '-o', obj], check=True)
        objects.append(obj)
    cmd = [cxx, '-std=c++17', *flags, *objects]
    if test:
        exe = Path(temp) / 'gallery-test.exe'
        subprocess.run([*cmd, project / 'tools/tests/GalleryFooterTest.cpp', '-o', exe], check=True)
        subprocess.run([exe, *sys.argv[2:]], check=True)
        for name in ('GalleryMenuTest', 'GalleryMenuMotionTest', 'GalleryMenuContourTest', 'GalleryMenuRestTest'):
            menu = Path(temp) / (name+'.exe')
            subprocess.run([cxx, '-std=c++17', *flags, project / ('tools/tests/'+name+'.cpp'), '-o', menu], check=True)
            subprocess.run([menu], input=b'', check=True)
    else:
        subprocess.run([*cmd, '-shared', '-static-libstdc++', '-Wl,--exclude-libs,ALL',
                        '-Wl,--no-undefined', '-Wl,-z,max-page-size=16384', '-s',
                        native / 'gallery_bridge.cpp', native / 'gallery_hook.S', '-llog', '-landroid',
                        '-Wl,--wrap=xz_crc32', '-lz',
                        '-o', main / 'assets/mi_gallery_bridge/libliquidtab_gallery.so'], check=True)
