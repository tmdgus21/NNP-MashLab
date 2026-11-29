# Runs a JMeter plan and writes an HTML report under results/.
# Does not call the login or OTP endpoints. Refuses the production host unless -ConfirmProduction is set.
param(
    [ValidateSet("smoke", "api", "ai", "cleanup")]
    [string]$Plan = "smoke",
    [string]$BaseUrl = "http://127.0.0.1:8000",
    [int[]]$Users = @(1, 10, 30, 50),
    [ValidateSet(1, 3, 5)]
    [int]$Meetings = 1,
    [int]$DurationSec = 0,
    [int]$RampSec = 0,
    [string]$JmeterHome = $env:JMETER_HOME,
    [string]$UsersFile = "",
    [switch]$ConfirmProduction
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $UsersFile) { $UsersFile = Join-Path $Root "data\users.csv" }

$uri = [Uri]$BaseUrl
$productionHosts = @("oranganman.site", "www.oranganman.site")
$prodGuard = $false
if ($productionHosts -contains $uri.Host) {
    if (-not $ConfirmProduction) {
        throw "Refusing $BaseUrl. A production load test needs a separate approval and -ConfirmProduction."
    }
    $prodGuard = $true
    Write-Warning "Production guard is on. The test stops above 5% errors, above 1% 5xx, or on a 5xx slower than 15s."
}

if (-not (Test-Path -LiteralPath $UsersFile)) {
    throw "Missing $UsersFile. Copy data\users.example.csv to data\users.csv, then run .\prepare-tokens.ps1 once."
}

function Get-UserRows([string]$Path) {
    $utf8 = New-Object System.Text.UTF8Encoding $true
    $lines = @([System.IO.File]::ReadAllLines($Path, $utf8) | ForEach-Object { $_.TrimStart([char]0xFEFF) } | Where-Object { $_.Trim() })
    if ($lines.Count -lt 2 -or $lines[0].Trim() -ne "email,password,token") {
        throw "CSV header must be email,password,token"
    }
    $rows = @()
    foreach ($line in ($lines | Select-Object -Skip 1)) {
        $parts = $line.Split(",", 3)
        if ($parts.Count -lt 3) { throw "Bad CSV row: $line" }
        $rows += [pscustomobject]@{ Email = $parts[0].Trim(); Token = $parts[2].Trim() }
    }
    return $rows
}

$rows = @(Get-UserRows $UsersFile)
$missing = @($rows | Where-Object { -not $_.Token })
if ($missing.Count -gt 0) {
    throw ("{0} account(s) have no token. Run .\prepare-tokens.ps1 once. Do not call login from JMeter." -f $missing.Count)
}

$jmeter = $null
if ($JmeterHome) {
    $candidate = Join-Path $JmeterHome "bin\jmeter.bat"
    if (Test-Path -LiteralPath $candidate) { $jmeter = $candidate }
}
if (-not $jmeter) {
    $cmd = Get-Command jmeter.bat -ErrorAction SilentlyContinue
    if (-not $cmd) { $cmd = Get-Command jmeter -ErrorAction SilentlyContinue }
    if ($cmd) { $jmeter = $cmd.Source }
}
if (-not $jmeter) { throw "JMeter was not found. Set JMETER_HOME or put jmeter.bat on PATH." }

$java = Get-Command java -ErrorAction SilentlyContinue
if (-not $java) { throw "java was not found. This setup expects Java 21." }
$javaVersion = cmd.exe /c "java -version 2>&1" | Out-String
if ($javaVersion -notmatch 'version "21[\."]') {
    Write-Warning "java -version is not 21. JMeter should run on the installed Java 21 JDK."
}

$port = if ($uri.Port -gt 0) { $uri.Port } elseif ($uri.Scheme -eq "https") { 443 } else { 80 }
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$ownerToken = $rows[0].Token

function Invoke-JMeter {
    param(
        [string]$Jmx,
        [string]$ReportDir,
        [hashtable]$Extra
    )
    if (Test-Path -LiteralPath $ReportDir) { Remove-Item -LiteralPath $ReportDir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $ReportDir | Out-Null
    $jtl = Join-Path $ReportDir "results.jtl"
    $jmeterArgs = @(
        "-n", "-t", $Jmx,
        "-l", $jtl,
        "-e", "-o", (Join-Path $ReportDir "html"),
        "-Jproto=$($uri.Scheme)",
        "-Jhost=$($uri.Host)",
        "-Jport=$port",
        "-JusersFile=$UsersFile",
        "-JownerToken=$ownerToken",
        "-JprodGuard=$($prodGuard.ToString().ToLower())",
        "-Jjmeter.save.saveservice.subresults=true",
        "-Jjmeter.reportgenerator.statistic.p95=95",
        "-Jjmeter.reportgenerator.statistic.p99=99"
    )
    foreach ($key in $Extra.Keys) { $jmeterArgs += "-J$key=$($Extra[$key])" }
    & $jmeter @jmeterArgs
    if ($LASTEXITCODE -ne 0) { throw "JMeter exited $LASTEXITCODE for $Jmx" }
    Write-Host ("HTML report: {0}" -f (Join-Path $ReportDir "html\index.html"))
}

switch ($Plan) {
    "smoke" {
        Invoke-JMeter -Jmx (Join-Path $Root "smoke.jmx") -ReportDir (Join-Path $Root "results\smoke-$stamp") -Extra @{}
    }
    "api" {
        foreach ($count in $Users) {
            if ($rows.Count -lt $count) { throw "api load needs $count CSV users. The file has $($rows.Count)." }
            $ramp = if ($RampSec -gt 0) { $RampSec } else { $count }
            $duration = if ($DurationSec -gt 0) { $DurationSec } else { 60 }
            Invoke-JMeter -Jmx (Join-Path $Root "api-load.jmx") -ReportDir (Join-Path $Root "results\api-$count-$stamp") -Extra @{
                threads = $count
                ramp = $ramp
                duration = $duration
                mode = "load"
            }
        }
    }
    "cleanup" {
        $count = $rows.Count
        Invoke-JMeter -Jmx (Join-Path $Root "api-load.jmx") -ReportDir (Join-Path $Root "results\cleanup-$stamp") -Extra @{
            threads = $count
            ramp = 1
            duration = 1
            mode = "cleanup"
        }
    }
    "ai" {
        $need = $Meetings * 2
        if ($rows.Count -lt $need) { throw "ai load with $Meetings meetings needs $need CSV users. The file has $($rows.Count)." }
        $duration = if ($DurationSec -gt 0) { $DurationSec } else { 480 }
        if ($duration -lt 300) {
            Write-Warning "AI duration is under 300s. The server grace period is 3 minutes, so the run can be cut off before coordination."
        }
        Invoke-JMeter -Jmx (Join-Path $Root "ai-load.jmx") -ReportDir (Join-Path $Root "results\ai-$Meetings-$stamp") -Extra @{
            meetings = $Meetings
            duration = $duration
        }
    }
}
