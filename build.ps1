# Builds MiniLaunch with the raw Android build tools. No Gradle, no downloads.
#   powershell -ExecutionPolicy Bypass -File build.ps1
$ErrorActionPreference = "Stop"

$SDK = "C:\Users\skrez\android-sdk"
$BT  = "$SDK\build-tools\36.1.0"
$JAR = "$SDK\platforms\android-34\android.jar"
$ROOT = $PSScriptRoot
$OUT = "$ROOT\build"
$KS  = "$env:USERPROFILE\.android\debug.keystore"

# Release key, if you have one. Keystore and password live outside the repo
# and are never committed. Without them the build falls back to the debug key,
# which is fine for local installs but is not a signature anyone should trust.
$RKS = "$env:USERPROFILE\.android\arch-release.jks"
$RPW = "$env:USERPROFILE\.android\arch-release.pass.txt"

Remove-Item -Recurse -Force $OUT -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$OUT\gen","$OUT\classes","$OUT\dex" | Out-Null

Write-Host "[1/6] compiling resources"
& "$BT\aapt2.exe" compile --dir "$ROOT\res" -o "$OUT\res.zip"
if ($LASTEXITCODE) { throw "aapt2 compile failed" }

Write-Host "[2/6] linking resources + R.java"
& "$BT\aapt2.exe" link `
    -I $JAR `
    --manifest "$ROOT\AndroidManifest.xml" `
    --java "$OUT\gen" `
    --min-sdk-version 33 `
    --target-sdk-version 34 `
    -o "$OUT\base.apk" `
    "$OUT\res.zip"
if ($LASTEXITCODE) { throw "aapt2 link failed" }

Write-Host "[3/6] javac"
$srcs = @()
$srcs += (Get-ChildItem "$ROOT\java" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcs += (Get-ChildItem "$OUT\gen"  -Recurse -Filter *.java | ForEach-Object { $_.FullName })
# JDK 17 forbids -bootclasspath with -target 17, so compile against android.jar
# on the classpath instead. d8 --lib below resolves the framework properly.
& javac -source 17 -target 17 -nowarn -classpath $JAR `
    -d "$OUT\classes" $srcs
if ($LASTEXITCODE) { throw "javac failed" }

Write-Host "[4/6] d8 -> dex"
$classes = Get-ChildItem "$OUT\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName }
& "$BT\d8.bat" --min-api 33 --lib $JAR --output "$OUT\dex" $classes
if ($LASTEXITCODE) { throw "d8 failed" }

Write-Host "[5/6] packaging"
Copy-Item "$OUT\base.apk" "$OUT\unsigned.apk" -Force
Push-Location "$OUT\dex"
& "$BT\aapt2.exe" version | Out-Null
# add classes.dex into the apk container
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$OUT\unsigned.apk", "Update")
foreach ($d in Get-ChildItem -Filter *.dex) {
  $existing = $zip.GetEntry($d.Name)
  if ($existing) { $existing.Delete() }
  [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $d.FullName, $d.Name) | Out-Null
}
$zip.Dispose()
Pop-Location

& "$BT\zipalign.exe" -f -p 4 "$OUT\unsigned.apk" "$OUT\aligned.apk"
if ($LASTEXITCODE) { throw "zipalign failed" }

Write-Host "[6/6] signing"
if ((Test-Path $RKS) -and (Test-Path $RPW)) {
  $pw = (Get-Content $RPW -Raw).Trim()
  Write-Host "      release key"
  & "$BT\apksigner.bat" sign --ks $RKS --ks-key-alias arch `
      --ks-pass "pass:$pw" --key-pass "pass:$pw" `
      --out "$OUT\minilaunch.apk" "$OUT\aligned.apk"
  if ($LASTEXITCODE) { throw "apksigner failed" }
  & "$BT\apksigner.bat" verify --print-certs "$OUT\minilaunch.apk" | Select-Object -First 2
  "`nAPK: $OUT\minilaunch.apk  ($([math]::Round((Get-Item "$OUT\minilaunch.apk").Length/1KB,1)) KB)"
  exit 0
}

Write-Host "      debug key (no release keystore found)"
if (-not (Test-Path $KS)) {
  New-Item -ItemType Directory -Force -Path (Split-Path $KS) | Out-Null
  & keytool -genkeypair -keystore $KS -storepass android -keypass android `
      -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 `
      -dname "CN=Android Debug,O=Android,C=US"
  if ($LASTEXITCODE) { throw "keytool failed" }
}
& "$BT\apksigner.bat" sign --ks $KS --ks-pass pass:android --key-pass pass:android `
    --out "$OUT\minilaunch.apk" "$OUT\aligned.apk"
if ($LASTEXITCODE) { throw "apksigner failed" }

& "$BT\apksigner.bat" verify --print-certs "$OUT\minilaunch.apk" | Select-Object -First 2
"`nAPK: $OUT\minilaunch.apk  ($([math]::Round((Get-Item "$OUT\minilaunch.apk").Length/1KB,1)) KB)"
