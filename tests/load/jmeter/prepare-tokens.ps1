# One OTP email per account. Does not call /login/resend.
# Writes tokens into data/users.csv. That file is gitignored.
param(
    [string]$BaseUrl = "http://127.0.0.1:8000",
    [string]$UsersFile = "",
    [switch]$ConfirmProduction
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $UsersFile) { $UsersFile = Join-Path $Root "data\users.csv" }
if (-not (Test-Path -LiteralPath $UsersFile)) {
    throw "Missing $UsersFile. Copy data\users.example.csv to data\users.csv and set local passwords first."
}

$uri = [Uri]$BaseUrl
$productionHosts = @("oranganman.site", "www.oranganman.site")
if ($productionHosts -contains $uri.Host -and -not $ConfirmProduction) {
    throw "Refusing $BaseUrl. Production token setup needs -ConfirmProduction, and only after a separate approval."
}

function Read-Users([string]$Path) {
    $utf8 = New-Object System.Text.UTF8Encoding $true
    $lines = @([System.IO.File]::ReadAllLines($Path, $utf8) | ForEach-Object { $_.TrimStart([char]0xFEFF) })
    if ($lines.Count -lt 2) { throw "CSV has no accounts." }
    $header = $lines[0].Trim()
    if ($header -ne "email,password,token") { throw "CSV header must be email,password,token" }
    $rows = @()
    foreach ($line in $lines | Select-Object -Skip 1) {
        if (-not $line.Trim()) { continue }
        $parts = $line.Split(",", 3)
        if ($parts.Count -lt 3) { throw "Each row needs email,password,token: $line" }
        $rows += [pscustomobject]@{
            Email = $parts[0].Trim()
            Password = $parts[1]
            Token = $parts[2].Trim()
        }
    }
    return $rows
}

function Write-Users([string]$Path, $Rows) {
    $out = @("email,password,token")
    foreach ($row in $Rows) {
        if ($row.Email -match '[",]' -or $row.Password -match '[",]' -or $row.Token -match '[",]') {
            throw "Commas and quotes are not allowed in email, password, or token."
        }
        $out += ("{0},{1},{2}" -f $row.Email, $row.Password, $row.Token)
    }
    $utf8 = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllLines($Path, $out, $utf8)
}

$rows = Read-Users $UsersFile
$changed = $false
foreach ($row in $rows) {
    if ($row.Token) {
        Write-Host ("skip {0} (token already stored)" -f $row.Email)
        continue
    }
    if (-not $row.Password -or $row.Password -eq "replace-with-local-password") {
        throw "Set a local password for $($row.Email) before requesting OTP."
    }
    $login = Invoke-RestMethod -Method Post -Uri ($BaseUrl.TrimEnd("/") + "/v1/auth/login") -ContentType "application/json" -Body (@{ email = $row.Email; password = $row.Password } | ConvertTo-Json)
    if (-not $login.challenge) { throw "Login for $($row.Email) did not return a challenge." }
    $otp = Read-Host ("OTP for {0} (one email already sent, resend is not called)" -f $row.Email)
    if ($otp -notmatch '^\d{6}$') { throw "OTP must be 6 digits. Stop. Do not run this script again for $($row.Email) until the current code expires." }
    $verified = Invoke-RestMethod -Method Post -Uri ($BaseUrl.TrimEnd("/") + "/v1/auth/login/verify") -ContentType "application/json" -Body (@{ challenge = $login.challenge; code = $otp } | ConvertTo-Json)
    if (-not $verified.token) { throw "Verify for $($row.Email) did not return a token." }
    $row.Token = [string]$verified.token
    $changed = $true
    Write-Host ("saved token for {0}" -f $row.Email)
}
if ($changed) { Write-Users $UsersFile $rows }
Write-Host "done. data/users.csv stays untracked."
