param([string]$Compiler, [string]$WinMD, [switch]$Test)
$ErrorActionPreference = 'Stop'
if (!$Compiler) {
    $Compiler = Get-Command csc.exe -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source -First 1
    foreach ($root in @($env:ProgramFiles, ${env:ProgramFiles(x86)})) {
        if (!$Compiler -or $Compiler -match 'Microsoft.NET\\Framework') {
            $Compiler = Get-Item "$root\Microsoft Visual Studio\*\*\MSBuild\Current\Bin\Roslyn\csc.exe" -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
        }
    }
}
if (!$Compiler) { throw "Install Visual Studio Build Tools (Roslyn) or pass -Compiler with the path to Roslyn csc.exe." }
$fx = "$env:SystemRoot\Microsoft.NET\Framework64\v4.0.30319"
$refs = @('Runtime','Runtime.WindowsRuntime','Runtime.InteropServices.WindowsRuntime','Threading.Tasks','Collections') | ForEach-Object { "/r:$fx\System.$_.dll" }
if (!$WinMD) {
    $WinMD = Get-Item "${env:ProgramFiles(x86)}\Windows Kits\10\UnionMetadata\10.*\Windows.winmd" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (!$WinMD) { throw "Install Windows 10/11 SDK or pass -WinMD with the path to Windows.winmd." }
$refs += "/r:$WinMD"
$src = (Get-ChildItem "$PSScriptRoot\src\*.cs").FullName
$out = "$PSScriptRoot\bin"
New-Item -ItemType Directory -Force $out | Out-Null
function Build-RelayBinary($Name, $Entry, $Files) {
    & $Compiler /nologo /platform:x64 /optimize+ /deterministic+ /warnaserror+ /codepage:65001 "/main:MuseDive.$Entry" "/out:$out\$Name.exe" @refs @Files
    if ($LASTEXITCODE) { throw "Compilation failed: $Name" }
}
Build-RelayBinary MuseDiveRelay Program $src
if ($Test) {
    Build-RelayBinary RelayTests RelayTests ($src + "$PSScriptRoot\tests\RelayTests.cs")
    & "$out\RelayTests.exe"
    if ($LASTEXITCODE) { throw "Relay tests failed" }
}
