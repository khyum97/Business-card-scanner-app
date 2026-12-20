[CmdletBinding()]
param([switch]$Check)

$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$root = (Get-Location).ProviderPath
if (-not $env:ANDROID_HOME) {
    if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_HOME = $env:ANDROID_SDK_ROOT }
    else { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
}
if (-not $env:JAVA_HOME) {
    $jdk17 = Get-ChildItem -Path 'C:\Program Files\Eclipse Adoptium' -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($jdk17 -and (Test-Path "$($jdk17.FullName)\bin\java.exe")) { $env:JAVA_HOME = $jdk17.FullName }
    else {
        $studio = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'
        if (Test-Path "$studio\bin\java.exe") { $env:JAVA_HOME = $studio }
        else { $env:JAVA_HOME = Split-Path -Parent (Split-Path -Parent (Get-Command java.exe).Source) }
    }
}
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
$buildTools = Join-Path $env:ANDROID_HOME 'build-tools\35.0.0'
$signer = Join-Path $buildTools 'lib\apksigner.jar'
$align = Join-Path $buildTools 'zipalign.exe'
foreach ($path in @($java, $keytool, $signer, $align, "$env:ANDROID_HOME\platforms\android-36\android.jar", "$root\gradlew.bat")) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing build tool: $path" }
}
& $java -version
if ($LASTEXITCODE -ne 0) { throw 'Java launch failed.' }
if ($Check) { Write-Host '[OK] SDK 36, build tools, JDK and Gradle wrapper found.'; exit 0 }

$cache = Join-Path $env:LOCALAPPDATA 'CardfolioDev\project-cache'
& "$root\gradlew.bat" --console=plain --project-cache-dir $cache --max-workers=2 :app:testDebugUnitTest :app:assembleRelease
if ($LASTEXITCODE -ne 0) { throw 'Gradle build or unit tests failed.' }

$source = Join-Path $root 'app\build\outputs\apk\release\app-release-unsigned.apk'
if (-not (Test-Path -LiteralPath $source)) { throw 'No unsigned APK produced.' }
# The private key and Windows user-bound password must stay outside any synced source folder.
$homeDir = Join-Path $env:LOCALAPPDATA 'CardfolioDev\signing'
New-Item -Path $homeDir -ItemType Directory -Force | Out-Null
$key = Join-Path $homeDir 'cardfolio.p12'
$passFile = Join-Path $homeDir 'password.dpapi'
$securityModule = Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Security\Microsoft.PowerShell.Security.psd1'
if (Test-Path -LiteralPath $securityModule) {
    Import-Module -Name $securityModule -ErrorAction Stop
}
try {
    if (-not (Test-Path -LiteralPath $passFile)) {
        if (Test-Path -LiteralPath $key) { throw 'Existing signing key has no password file. Restore the original password file.' }
        $random = [byte[]]::new(32)
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($random) } finally { $rng.Dispose() }
        $secret = ConvertTo-SecureString ([Convert]::ToBase64String($random)) -AsPlainText -Force
        $secret | ConvertFrom-SecureString | Set-Content -LiteralPath $passFile -Encoding ASCII
    }
    $protected = Get-Content -LiteralPath $passFile | ConvertTo-SecureString
    $env:CARDFOLIO_SIGN_PASS = [Net.NetworkCredential]::new('', $protected).Password
    if (-not (Test-Path -LiteralPath $key)) {
        & $keytool -genkeypair -alias cardfolio -storetype PKCS12 -keystore $key -storepass:env CARDFOLIO_SIGN_PASS -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Cardfolio Local'
        if ($LASTEXITCODE -ne 0) { throw 'Could not create signing key.' }
    }
    $dist = Join-Path $root 'dist'
    New-Item -Path $dist -ItemType Directory -Force | Out-Null
    $output = Join-Path $dist 'Cardfolio.apk'
    $signed = Join-Path $homeDir 'test-signed.apk'
    & $java -jar $signer sign --ks $key --ks-key-alias cardfolio --ks-pass env:CARDFOLIO_SIGN_PASS --v4-signing-enabled false --out $signed $source
    if ($LASTEXITCODE -ne 0) { throw 'Signing failed.' }
    & $java -jar $signer verify --verbose $signed
    if ($LASTEXITCODE -ne 0) { throw 'Signature verification failed.' }
    & $align -c -P 16 4 $signed
    if ($LASTEXITCODE -ne 0) { throw 'APK alignment check failed.' }
    Copy-Item -LiteralPath $signed -Destination $output -Force
    function Get-Sha256Hex([string]$Path) {
        $sha = [Security.Cryptography.SHA256]::Create()
        $stream = [IO.File]::OpenRead($Path)
        try { ([BitConverter]::ToString($sha.ComputeHash($stream))).Replace('-', '').ToLowerInvariant() }
        finally { $stream.Dispose(); $sha.Dispose() }
    }
    $digest = Get-Sha256Hex $output
    if ($digest -ne (Get-Sha256Hex $signed)) { throw 'APK copy mismatch.' }
    "$digest  Cardfolio.apk" | Set-Content -LiteralPath "$output.sha256" -Encoding ASCII
    Remove-Item -LiteralPath $signed
    Write-Host "[OK] $output"
} finally {
    Remove-Item Env:\CARDFOLIO_SIGN_PASS -ErrorAction SilentlyContinue
}
