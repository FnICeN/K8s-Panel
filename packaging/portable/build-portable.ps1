<#
  Build the Windows portable package: dist-portable\k8s-panel-portable.zip

  Requires on the BUILD machine only: JDK 21+ (with jmods), Node.js + npm.
  Usage:   powershell -ExecutionPolicy Bypass -File packaging\portable\build-portable.ps1
  Options: -JdkHome <path>      JDK used for mvn and jlink (default: JAVA_HOME, then java on PATH)
           -ConfigFile <path>   config\application.yml to bake into the package
                                (default: packaging\portable\config\application.yml, placeholders only)
           -SkipFrontend        reuse the existing panel-frontend\dist
#>
param(
    [string]$JdkHome,
    [string]$ConfigFile,
    [switch]$SkipFrontend
)
$ErrorActionPreference = 'Stop'

$root     = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$template = Join-Path $PSScriptRoot 'config\application.yml'
$outRoot  = Join-Path $root 'dist-portable'
$pkgName  = 'k8s-panel'
$pkgDir   = Join-Path $outRoot $pkgName
$zipPath  = Join-Path $outRoot 'k8s-panel-portable.zip'
if (-not $ConfigFile) { $ConfigFile = $template }
if (-not (Test-Path $ConfigFile)) { throw "Config file not found: $ConfigFile" }

function Step($msg) { Write-Host "`n==> $msg" -ForegroundColor Cyan }
function Run($exe, [string[]]$arguments) {
    & $exe @arguments
    if ($LASTEXITCODE -ne 0) { throw "$exe failed with exit code $LASTEXITCODE" }
}

# ---- locate JDK ----
if (-not $JdkHome) { $JdkHome = $env:JAVA_HOME }
if (-not $JdkHome) {
    $javaCmd = Get-Command java -ErrorAction SilentlyContinue
    if ($javaCmd) { $JdkHome = Split-Path (Split-Path $javaCmd.Source) }
}
if (-not $JdkHome -or -not (Test-Path (Join-Path $JdkHome 'bin\jlink.exe'))) {
    throw 'JDK not found (jlink.exe missing). Pass -JdkHome or set JAVA_HOME.'
}
if (-not (Test-Path (Join-Path $JdkHome 'jmods'))) { throw "No jmods folder in $JdkHome - jlink needs a full JDK." }
$env:JAVA_HOME = $JdkHome
Write-Host "JDK: $JdkHome"

# ---- 1. frontend ----
$frontend = Join-Path $root 'panel-frontend'
if (-not $SkipFrontend) {
    Step 'Build frontend'
    Push-Location $frontend
    try {
        if (-not (Test-Path 'node_modules')) { Run 'npm.cmd' @('ci') }
        Run 'npm.cmd' @('run', 'build')
    } finally { Pop-Location }
}
if (-not (Test-Path (Join-Path $frontend 'dist\index.html'))) { throw 'panel-frontend\dist\index.html missing.' }

# ---- 2. backend ----
Step 'Build backend jar'
Push-Location $root
try {
    $mvnw = Join-Path $root 'mvnw.cmd'
    Run $mvnw @('-B', '-Dmaven.test.skip=true', 'clean', 'compile')
    # The jar must not carry the developer's local profile (may contain real secrets):
    # drop it from target\classes before packaging (the source file is left untouched).
    Remove-Item (Join-Path $root 'target\classes\application-local.yml') -Force -ErrorAction SilentlyContinue
    Run $mvnw @('-B', '-Dmaven.test.skip=true', 'jar:jar', 'spring-boot:repackage')
} finally { Pop-Location }
$jar = Get-ChildItem (Join-Path $root 'target') -Filter 'panel-*.jar' |
       Where-Object { $_.Name -notlike '*.original' } | Select-Object -First 1
if (-not $jar) { throw 'Backend jar not found in target\.' }

# ---- 3. assemble ----
Step 'Assemble package'
if (Test-Path $pkgDir) { Remove-Item $pkgDir -Recurse -Force }
New-Item -ItemType Directory -Force (Join-Path $pkgDir 'app'), (Join-Path $pkgDir 'config'),
                                    (Join-Path $pkgDir 'data\audit-reports'), (Join-Path $pkgDir 'logs') | Out-Null
Copy-Item $jar.FullName (Join-Path $pkgDir 'app\panel.jar')
Copy-Item (Join-Path $frontend 'dist') (Join-Path $pkgDir 'web') -Recurse
Copy-Item $ConfigFile (Join-Path $pkgDir 'config\application.yml')
Copy-Item (Join-Path $PSScriptRoot 'start.bat') $pkgDir
Copy-Item (Join-Path $PSScriptRoot 'README.txt') $pkgDir

# ---- 4. minimal JRE ----
Step 'Create minimal JRE with jlink'
$jdeps = Join-Path $JdkHome 'bin\jdeps.exe'
$tmp = Join-Path $outRoot '_jdeps'
if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
New-Item -ItemType Directory $tmp | Out-Null
Push-Location $tmp
try { Run (Join-Path $JdkHome 'bin\jar.exe') @('xf', (Join-Path $pkgDir 'app\panel.jar')) } finally { Pop-Location }
$cp = (Get-ChildItem (Join-Path $tmp 'BOOT-INF\lib') -Filter *.jar | ForEach-Object { $_.FullName }) -join ';'
$detected = & $jdeps --multi-release 21 --ignore-missing-deps --print-module-deps -cp $cp (Join-Path $tmp 'BOOT-INF\classes')
if ($LASTEXITCODE -ne 0) { throw 'jdeps failed' }
# Modules that are loaded reflectively / by Spring Boot, Tomcat, HTTPS, PDF fonts, locales.
$extras = 'java.base,java.logging,java.xml,java.naming,java.desktop,java.management,java.sql,java.net.http,' +
          'java.security.jgss,java.security.sasl,java.instrument,java.prefs,java.rmi,java.compiler,java.transaction.xa,' +
          'jdk.crypto.ec,jdk.crypto.cryptoki,jdk.unsupported,jdk.zipfs,jdk.localedata,jdk.management,jdk.naming.dns,jdk.httpserver'
$modules = (($detected -split ',') + ($extras -split ',') | Where-Object { $_ } | Sort-Object -Unique) -join ','
Write-Host "Modules: $modules"
Remove-Item $tmp -Recurse -Force
Run (Join-Path $JdkHome 'bin\jlink.exe') @('--add-modules', $modules, '--strip-debug', '--no-header-files',
    '--no-man-pages', '--compress=zip-6', '--output', (Join-Path $pkgDir 'runtime'))

# ---- 5. zip ----
Step 'Create zip'
if (Test-Path $zipPath) { Remove-Item $zipPath -Force }
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($zipPath, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    [void]$zip.CreateEntry("$pkgName/")
    Get-ChildItem -LiteralPath $pkgDir -Recurse -Directory -Force | ForEach-Object {
        $name = "$pkgName/" + $_.FullName.Substring($pkgDir.Length + 1).Replace('\', '/') + '/'
        [void]$zip.CreateEntry($name)
    }
    Get-ChildItem -LiteralPath $pkgDir -Recurse -File -Force | ForEach-Object {
        $name = "$pkgName/" + $_.FullName.Substring($pkgDir.Length + 1).Replace('\', '/')
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $zip, $_.FullName, $name, [System.IO.Compression.CompressionLevel]::Optimal)
    }
} finally { $zip.Dispose() }

$size = [math]::Round((Get-Item $zipPath).Length / 1MB, 1)
Write-Host "`nDone: $zipPath ($size MB)" -ForegroundColor Green
