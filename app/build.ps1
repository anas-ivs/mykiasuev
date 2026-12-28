# Builds myKiasuEV without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Needs a JDK 17 on PATH (or JAVA_HOME) and an Android SDK with a platform and build-tools.
param(
    [string]$Sdk = "$env:LOCALAPPDATA\Android\Sdk",
    [switch]$Install,
    [string]$Device
)
$ErrorActionPreference = 'Stop'
$app = $PSScriptRoot
$out = Join-Path $app 'build'

$bt = Get-ChildItem (Join-Path $Sdk 'build-tools') -Directory | Sort-Object Name -Descending | Select-Object -First 1
$platform = Get-ChildItem (Join-Path $Sdk 'platforms') -Directory | Sort-Object Name -Descending | Select-Object -First 1
if (-not $bt -or -not $platform) { throw "Android SDK build-tools or platform not found under $Sdk" }
$androidJar = Join-Path $platform.FullName 'android.jar'
$javaBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path (Get-Command javac).Source }

# version.json holds the number Android compares, the name and one line about what is new.
$version = Get-Content (Join-Path $app 'version.json') -Raw | ConvertFrom-Json

Remove-Item $out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\classes", "$out\dex" | Out-Null

# 1. Package the manifest, assets and icon.
& (Join-Path $bt.FullName 'aapt2.exe') compile --dir "$app\res" -o "$out\res.zip"
if ($LASTEXITCODE) { throw 'aapt2 compile failed' }
& (Join-Path $bt.FullName 'aapt2.exe') link -o "$out\base.apk" -I $androidJar "$out\res.zip" `
    --manifest "$app\AndroidManifest.xml" -A "$app\assets" `
    --min-sdk-version 26 --target-sdk-version 35 --version-code $version.code --version-name $version.name
if ($LASTEXITCODE) { throw 'aapt2 failed' }

# 2. Compile.
$sources = Get-ChildItem "$app\src" -Recurse -Filter *.java | ForEach-Object FullName
& (Join-Path $javaBin 'javac.exe') -encoding UTF-8 -source 8 -target 8 -Xlint:-options -nowarn `
    -classpath $androidJar -d "$out\classes" $sources
if ($LASTEXITCODE) { throw 'javac failed' }

# 3. Convert to dex.
$classes = Get-ChildItem "$out\classes" -Recurse -Filter *.class | ForEach-Object FullName
& (Join-Path $bt.FullName 'd8.bat') --lib $androidJar --min-api 26 --output "$out\dex" $classes
if ($LASTEXITCODE) { throw 'd8 failed' }

# 4. Add the dex, align, sign with a local debug key.
Push-Location "$out\dex"
& (Join-Path $javaBin 'jar.exe') uf "$out\base.apk" classes.dex
Pop-Location
if ($LASTEXITCODE) { throw 'adding classes.dex failed' }
& (Join-Path $bt.FullName 'zipalign.exe') -f 4 "$out\base.apk" "$out\aligned.apk"
if ($LASTEXITCODE) { throw 'zipalign failed' }

# Android only accepts an update signed with the same key: keep a copy of the signing folder, and never share it.
$ks = Join-Path $app 'signing\mykiasuev.keystore'
$pw = Join-Path $app 'signing\password.txt'
if (-not (Test-Path $ks)) {
    New-Item -ItemType Directory -Force (Split-Path $ks) | Out-Null
    -join ((1..32) | ForEach-Object { '{0:x}' -f (Get-Random -Maximum 16) }) | Set-Content $pw -NoNewline
    & (Join-Path $javaBin 'keytool.exe') -genkeypair -keystore $ks -storepass:file $pw -keypass:file $pw `
        -alias mykiasuev -keyalg RSA -keysize 3072 -validity 12000 -dname 'CN=myKiasuEV'
    if ($LASTEXITCODE) { throw 'making the signing key failed' }
}
& (Join-Path $bt.FullName 'apksigner.bat') sign --ks $ks --ks-pass "file:$pw" `
    --out "$out\mykiasuev.apk" "$out\aligned.apk"
if ($LASTEXITCODE) { throw 'apksigner failed' }
$apk = Get-Item "$out\mykiasuev.apk"
[ordered]@{ code = $version.code; name = $version.name; notes = $version.notes; size = $apk.Length
    sha256 = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLower() } | ConvertTo-Json | Set-Content "$out\version.json"
"Built $out\mykiasuev.apk, version $($version.name)"

if ($Install) {
    $target = if ($Device) { @('-s', $Device) } else { @() }
    & adb @target install -r "$out\mykiasuev.apk"
}
