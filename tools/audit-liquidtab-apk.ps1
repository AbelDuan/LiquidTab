param([Parameter(Mandatory=$true)][string]$Apk,
    [string]$Aapt2='D:\CodexAndroidBuild\sdk\build-tools\37.0.0\aapt2.exe')
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$path=(Resolve-Path -LiteralPath $Apk).Path
$archive=[IO.Compression.ZipFile]::OpenRead($path)
try {
    foreach($entry in $archive.Entries) {
        if($entry.FullName -match '(^|/)(libbox|libtun2socks|libwireguard)\.so$') { throw "Forbidden native component: $($entry.FullName)" }
        if($entry.FullName -in 'assets/xposed_scope','META-INF/xposed/scope.list','assets/liquidtab_hyperos_scope') {
            $reader=[IO.StreamReader]::new($entry.Open())
            try {
                if($reader.ReadToEnd() -match '(?m)^\s*com\.(supwisdom\.xjtu|miui\.voiceassist)\s*$') {
                    throw "Inactive application in scope: $($entry.FullName)"
                }
            } finally { $reader.Dispose() }
        }
        if($entry.FullName -notmatch '^classes\d*\.dex$') { continue }
        if($entry.Length -gt 67108864) { throw 'Unexpectedly large DEX; audit bounded size exceeded' }
        $stream=$entry.Open();$buffer=[IO.MemoryStream]::new()
        try { $stream.CopyTo($buffer);$dex=[Text.Encoding]::ASCII.GetString($buffer.ToArray()) }
        finally { $stream.Dispose();$buffer.Dispose() }
        if($dex -match 'Lio/github/(offlineglass/(network|vpn)|netpilot)/|TikTokRegionHooks|TikTokRegionSpoof|NetworkHookEntry|PrivateNetworkFeature|RivoHooks|RivoFailover') {
            throw "Forbidden network/VPN/spoofing code: $($entry.Name)"
        }
        if($dex -match 'Landroid/view/PixelCopy(?:;|\$)|android\.view\.PixelCopy') {
            throw "Forbidden PixelCopy reference: $($entry.Name)"
        }
        if($dex -match 'com\.(supwisdom\.xjtu|miui\.voiceassist)|Lio/github/offlineglass/hook/adapters/(xjtu|xiaoai)/') {
            throw "Inactive application in registry, version table or adapter code: $($entry.Name)"
        }
        $dex=$null
    }
} finally { $archive.Dispose() }
$manifest=& $Aapt2 dump xmltree --file AndroidManifest.xml $path
if($LASTEXITCODE -ne 0) { throw 'Manifest inspection failed' }
if($manifest -match 'android.permission.INTERNET|BIND_VPN_SERVICE|VpnService|TikTokVpnService|NetworkBridgeProvider|RivoBootReceiver|io.github.netpilot') {
    throw 'Forbidden permission or network/VPN/spoofing component in LiquidTab manifest'
}
Write-Output 'PASS: LiquidTab classes, native libraries and manifest exclude network/VPN/spoofing features.'
if($manifest -match 'com\.miui\.voiceassist|com\.supwisdom\.xjtu') { throw 'Inactive package in manifest' }
if(!($manifest -match 'mi_gallery\.GalleryStartupReceiver') -or !($manifest -match 'com\.miui\.gallery')) {
    throw 'Gallery missing from manifest'
}
Write-Output 'PASS: Gallery present. XiaoAi and XJTU excluded.'
Write-Output 'PASS: LiquidTab DEX contains no PixelCopy API references.'
Get-FileHash -LiteralPath $path -Algorithm SHA256
