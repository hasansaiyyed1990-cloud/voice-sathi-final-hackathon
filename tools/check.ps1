$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    if (!$sdk) { throw 'Set ANDROID_HOME to your Android SDK folder.' }
    $android = Join-Path $sdk 'platforms/android-35/android.jar'
    $classes = 'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
    if (!(Test-Path $classes) -or !(Test-Path $android)) {
        throw 'Install SDK 35 and run assembleDebug before these checks.'
    }
    $out = 'app/build/voice-checks'
    $sep = [IO.Path]::PathSeparator
    $suites = Get-ChildItem -Path 'tools/*Checks.java' -File
    if (!$suites) { throw 'No checks found.' }
    $sources = $suites.FullName
    javac -encoding UTF-8 -cp "$classes$sep$android" -d $out $sources
    if ($LASTEXITCODE) { throw 'Check compilation failed.' }
    foreach ($suite in $suites) {
        java -ea -cp "$classes$sep$android$sep$out" "com.voicesathi.ai.$($suite.BaseName)"
        if ($LASTEXITCODE) { throw "Failed: $($suite.Name)" }
    }
} finally {
    Pop-Location
}
