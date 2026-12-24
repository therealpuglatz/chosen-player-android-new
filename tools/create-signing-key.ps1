# Creates the permanent signing key of Chosen Player for Android, on this computer only.
# Run it once. The password you choose is not shown, saved or sent anywhere.
param([string]$Folder = (Join-Path ([Environment]::GetFolderPath('MyDocuments')) 'ChosenPlayer-Signing-Key'))
$ErrorActionPreference = 'Stop'

$keyFile = Join-Path $Folder 'chosenplayer-signing-key.pfx'
$textFile = Join-Path $Folder 'SIGNING_KEY_BASE64.txt'
if (Test-Path $keyFile) {
    Write-Host "A signing key already exists: $keyFile" -ForegroundColor Yellow
    Write-Host 'Nothing was changed. A new key would block updates for everyone who installed the app.'
    exit 1
}

function Read-Password([string]$prompt) {
    $secure = Read-Host $prompt -AsSecureString
    (New-Object Net.NetworkCredential('', $secure)).Password
}
$password = Read-Password 'Choose a password for the signing key (12 characters or more)'
if ($password.Length -lt 12 -or $password -match '[^\x21-\x7E]') {
    Write-Host 'Use 12 or more English letters, digits and signs, without spaces. Nothing was created.' -ForegroundColor Red
    exit 1
}
if ((Read-Password 'Type the same password again') -cne $password) {
    Write-Host 'The passwords are different. Nothing was created.' -ForegroundColor Red
    exit 1
}

$rsa = New-Object Security.Cryptography.RSACng 4096
try {
    $request = New-Object Security.Cryptography.X509Certificates.CertificateRequest(
        'CN=Chosen Player', $rsa, [Security.Cryptography.HashAlgorithmName]::SHA256,
        [Security.Cryptography.RSASignaturePadding]::Pkcs1)
    $now = [DateTimeOffset]::UtcNow
    $certificate = $request.CreateSelfSigned($now.AddDays(-1), $now.AddYears(40))
    $certificate.FriendlyName = 'chosenplayer'
    $bytes = $certificate.Export([Security.Cryptography.X509Certificates.X509ContentType]::Pfx, $password)
} finally {
    $rsa.Dispose()
}

New-Item -ItemType Directory -Force $Folder | Out-Null
[IO.File]::WriteAllBytes($keyFile, $bytes)
[IO.File]::WriteAllText($textFile, [Convert]::ToBase64String($bytes))

Write-Host ''
Write-Host 'The signing key was created:' -ForegroundColor Green
Write-Host "  $keyFile"
Write-Host ''
Write-Host 'Now add two secrets to the Android repository on GitHub'
Write-Host '(Settings > Secrets and variables > Actions > New repository secret):'
Write-Host "  SIGNING_KEY_BASE64    the whole text inside $textFile"
Write-Host '  SIGNING_KEY_PASSWORD  the password you just chose'
Write-Host ''
Write-Host 'Keep a copy of the .pfx file and the password in a safe place.' -ForegroundColor Yellow
Write-Host 'If they are lost, nobody who installed the app can update it any more.' -ForegroundColor Yellow
