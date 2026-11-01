param([switch]$SkipBuild, [string]$JavaHome = $env:UDATA_JAVA_HOME)
$ErrorActionPreference = 'Stop'
$desktopRoot = Split-Path $PSScriptRoot -Parent
$projectRoot = Split-Path $desktopRoot -Parent
& node (Join-Path $PSScriptRoot 'icon.cjs')
if ($LASTEXITCODE -ne 0) { throw 'App icon generation failed' }
if (-not $SkipBuild) {
    if (-not $env:MAVEN_OPTS) { $env:MAVEN_OPTS = '-Xmx512m -XX:ParallelGCThreads=2' }
    Push-Location $projectRoot
    try {
        & npm.cmd --prefix frontend run build
        if ($LASTEXITCODE -ne 0) { throw 'Frontend build failed' }
        & mvn.cmd package -DskipTests
        if ($LASTEXITCODE -ne 0) { throw 'Backend build failed' }
    } finally { Pop-Location }
}
if (-not $JavaHome) { $JavaHome = Split-Path (Split-Path (Get-Command java.exe -ErrorAction Stop).Source -Parent) -Parent }
$JavaHome = (Resolve-Path -LiteralPath $JavaHome).Path
$runtimeSource = $JavaHome
if (Test-Path -LiteralPath (Join-Path $JavaHome 'jre/bin/java.exe')) { $runtimeSource = Join-Path $JavaHome 'jre' }
if (-not (Test-Path -LiteralPath (Join-Path $runtimeSource 'bin/java.exe'))) { throw 'UDATA_JAVA_HOME must contain bin/java.exe (a Windows x64 runtime)' }
$ErrorActionPreference = 'Continue' # Windows PowerShell wraps native stderr (including java -version) as error records.
$runtimeVersion = & (Join-Path $runtimeSource 'bin/java.exe') -Xmx64m -XshowSettings:properties -version 2>&1 | Out-String
$ErrorActionPreference = 'Stop'
if ($runtimeVersion -notmatch 'os.arch = (amd64|x86_64)') { throw 'Windows x64 Java runtime required' }
$resourcesRoot = Join-Path $desktopRoot 'resources'
New-Item -ItemType Directory -Path (Join-Path $resourcesRoot 'backend') -Force | Out-Null
$runtimeTarget = Join-Path $resourcesRoot 'runtime'
# Only this generated directory may be removed; never remove a user-supplied runtime.
$expectedTarget = [IO.Path]::GetFullPath((Join-Path $desktopRoot 'resources/runtime'))
if (Test-Path -LiteralPath $runtimeTarget) {
    if ([IO.Path]::GetFullPath($runtimeTarget) -ne $expectedTarget -or (Get-Item -LiteralPath $runtimeTarget).Attributes.HasFlag([IO.FileAttributes]::ReparsePoint)) { throw 'Invalid runtime staging path' }
    Remove-Item -LiteralPath $runtimeTarget -Recurse -Force
}
Copy-Item -LiteralPath $runtimeSource -Destination $runtimeTarget -Recurse
foreach ($notice in @('LICENSE', 'ASSEMBLY_EXCEPTION', 'THIRD_PARTY_README', 'release')) {
    $noticePath = Join-Path $JavaHome $notice
    if (Test-Path -LiteralPath $noticePath) { Copy-Item -LiteralPath $noticePath -Destination $runtimeTarget -Force }
}
$releaseJar = Join-Path $resourcesRoot 'backend/udata-harness.jar'
Copy-Item -LiteralPath (Join-Path $projectRoot 'target/udata-harness.jar') -Destination $releaseJar -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::Open($releaseJar, [IO.Compression.ZipArchiveMode]::Update)
try {
    $models = @($archive.Entries | Where-Object { $_.FullName -match '(^|/)model\.yml($|\.)' })
    foreach ($entry in $models) { $entry.Delete() }
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, (Join-Path $PSScriptRoot 'model.yml'), 'BOOT-INF/classes/model.yml') | Out-Null
} finally { $archive.Dispose() }
Write-Host 'Desktop resources ready. Source configuration and local data were not copied.'
