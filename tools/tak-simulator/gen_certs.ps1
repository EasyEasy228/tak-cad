param(
    [string]$OutDir = (Join-Path $PSScriptRoot "certs"),
    [string]$Password = "atakatak",
    [string]$ServerHost = "127.0.0.1"
)

$ErrorActionPreference = "Stop"

function Find-OpenSsl {
    $cmd = Get-Command openssl -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }

    $candidates = @(
        "C:\Program Files\Git\usr\bin\openssl.exe",
        "C:\Program Files\Git\mingw64\bin\openssl.exe",
        "C:\Program Files\OpenSSL-Win64\bin\openssl.exe",
        "C:\OpenSSL-Win64\bin\openssl.exe"
    )
    foreach ($p in $candidates) {
        if (Test-Path $p) { return $p }
    }
    throw "OpenSSL not found. Install Git for Windows or OpenSSL and add openssl.exe to PATH."
}

$openssl = Find-OpenSsl
Write-Host "Using OpenSSL: $openssl"

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$caKey = Join-Path $OutDir "ca.key"
$caCrt = Join-Path $OutDir "ca.crt"
$srvKey = Join-Path $OutDir "server.key"
$srvCsr = Join-Path $OutDir "server.csr"
$srvCrt = Join-Path $OutDir "server.crt"
$srvExt = Join-Path $OutDir "server_ext.cnf"
$cliKey = Join-Path $OutDir "client.key"
$cliCsr = Join-Path $OutDir "client.csr"
$cliCrt = Join-Path $OutDir "client.crt"
$caP12 = Join-Path $OutDir "truststore-root.p12"
$cliP12 = Join-Path $OutDir "client.p12"

# 1. Root CA
& $openssl req -x509 -newkey rsa:2048 -nodes -days 365 `
    -keyout $caKey -out $caCrt `
    -subj "/CN=TAK-Simulator-CA/O=TAK-CAD-Test"

# 2. Server cert with SAN
@"
subjectAltName = IP:$ServerHost,IP:127.0.0.1,DNS:localhost
extendedKeyUsage = serverAuth
"@ | Set-Content -Encoding ASCII $srvExt

& $openssl req -newkey rsa:2048 -nodes `
    -keyout $srvKey -out $srvCsr `
    -subj "/CN=$ServerHost/O=TAK-CAD-Test"

& $openssl x509 -req -in $srvCsr -CA $caCrt -CAkey $caKey -CAcreateserial `
    -out $srvCrt -days 365 -extfile $srvExt

# 3. Client cert
& $openssl req -newkey rsa:2048 -nodes `
    -keyout $cliKey -out $cliCsr `
    -subj "/CN=tak-client-1/O=TAK-CAD-Test"

& $openssl x509 -req -in $cliCsr -CA $caCrt -CAkey $caKey -CAcreateserial `
    -out $cliCrt -days 365

# 4. PKCS#12 bundles for ATAK / WinTAK (default password: atakatak)
& $openssl pkcs12 -export -nokeys -in $caCrt -out $caP12 -passout "pass:$Password"
& $openssl pkcs12 -export -in $cliCrt -inkey $cliKey -certfile $caCrt -out $cliP12 -passout "pass:$Password"

Remove-Item -Force -ErrorAction SilentlyContinue $srvCsr, $cliCsr, $srvExt

Write-Host ""
Write-Host "Certificates generated in: $OutDir" -ForegroundColor Green
Write-Host "  Truststore (CA .p12) : $caP12  (password: $Password)"
Write-Host "  Client cert (.p12)   : $cliP12  (password: $Password)"
Write-Host "  Server cert/key      : $srvCrt / $srvKey"
