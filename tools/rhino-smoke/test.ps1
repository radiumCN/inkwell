# Use only the runner's dex. All Rhino classes and Inkwell bridges come from each tested APK.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [Parameter(Mandatory)][string[]]$Apk,
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$GradleCache = $(if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { "$env:USERPROFILE\.gradle" }),
    [string]$Jdk = $env:JAVA_HOME
)
$ErrorActionPreference = 'Stop'
$Adb = Join-Path $Sdk 'platform-tools\adb.exe'
$work = Join-Path $PSScriptRoot '..\..\build\rhino-smoke'
$apks = foreach ($path in $Apk) {
    $item = Get-Item -LiteralPath $path -ErrorAction Stop
    if ($item.Extension -ne '.apk') { throw "Expected APK: $path" }
    $item.FullName
}
$catalog = Get-Content -LiteralPath "$PSScriptRoot\..\..\gradle\libs.versions.toml" -Raw
if ($catalog -notmatch '(?m)^rhino\s*=\s*"([^"]+)"') { throw 'Missing Rhino version in libs.versions.toml' }
$rhinoVersion = $Matches[1]
$rhino = (Get-ChildItem -LiteralPath "$GradleCache\caches\modules-2\files-2.1\org.mozilla\rhino\$rhinoVersion" -Recurse -Filter "rhino-$rhinoVersion.jar" | Select-Object -First 1).FullName
if (!$rhino) { throw "Rhino $rhinoVersion missing from local cache" }
$out = Join-Path $work 'classes'
[void][System.IO.Directory]::CreateDirectory($out)
& "$Jdk\bin\javac.exe" --release 11 -encoding UTF-8 -cp $rhino -d $out "$PSScriptRoot\RhinoSmoke.java"
if ($LASTEXITCODE) { throw 'Javac failed' }
$compiled = (Get-ChildItem -LiteralPath "$out\inkwell\smoke" -Filter 'RhinoSmoke*.class').FullName
# D8 uses the dependency for type information only. Never include it in the test dex.
& "$Jdk\bin\java.exe" -cp "$Sdk\build-tools\37.0.0\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 30 --lib "$Sdk\platforms\android-37.2\android.jar" --classpath $rhino --output "$work\runner.jar" @compiled
if ($LASTEXITCODE) { throw 'D8 failed' }

function Invoke-EmulatorAdb {
    & $Adb -s $Serial @args
    if ($LASTEXITCODE) { throw "adb failed ($LASTEXITCODE)" }
}
$remote = '/data/local/tmp/inkwell-rhino-' + [guid]::NewGuid().ToString('N')
$runner = (Get-Item -LiteralPath "$work\runner.jar").FullName
Invoke-EmulatorAdb shell mkdir $remote
Write-Host "Temporary directory on $Serial is $remote"
try {
    Invoke-EmulatorAdb push $runner "$remote/runner.jar"
    Invoke-EmulatorAdb shell chmod 444 "$remote/runner.jar"
    $i = 0
    foreach ($apkPath in $apks) {
        $i++
        Write-Host "Testing $apkPath SHA256 $((Get-FileHash -LiteralPath $apkPath -Algorithm SHA256).Hash)"
        Invoke-EmulatorAdb push $apkPath "$remote/case$i.apk"
        Invoke-EmulatorAdb shell chmod 444 "$remote/case$i.apk"
        $out = Invoke-EmulatorAdb shell "CLASSPATH=$remote/runner.jar:$remote/case$i.apk app_process /system/bin inkwell.smoke.RhinoSmoke"
        $out | Write-Output
        if (!($out -match '^RHINO_SMOKE_OK checks=12$')) { throw "Incomplete test for $apkPath" }
    }
} finally {
    # Only this unique directory on the named emulator, without recursive deletion.
    Invoke-EmulatorAdb shell "cd $remote && rm -f runner.jar case[0-9]*.apk"
    Invoke-EmulatorAdb shell rmdir $remote
}
