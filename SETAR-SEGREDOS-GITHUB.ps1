[CmdletBinding()]
param(
    [string]$Repository = 'FabioTrace/ProjectivyBridge'
)

$ErrorActionPreference = 'Stop'
$repoRoot = $PSScriptRoot
$keyStore = Join-Path $repoRoot 'ProjectivyBridge-work\tools\projectivy-bridge.keystore'

if (-not (Test-Path -LiteralPath $keyStore -PathType Leaf)) {
    throw "Keystore nova não encontrada: $keyStore. Execute GERAR-APK.ps1 -NovaChave primeiro."
}

$gh = Get-Command gh.exe -ErrorAction SilentlyContinue
if (-not $gh) {
    throw 'GitHub CLI não encontrado. Instale com: winget install --id GitHub.cli -e ; depois execute: gh auth login'
}

$auth = & $gh.Source auth status --hostname github.com 2>&1
if ($LASTEXITCODE -ne 0) {
    $auth | ForEach-Object { Write-Host $_ -ForegroundColor Yellow }
    throw 'GitHub CLI não está autenticado. Execute gh auth login e tente novamente.'
}

function Set-GitHubSecret {
    param([string]$Name,[string]$Value,[string]$Repo)

    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $gh.Source
    $psi.Arguments = "secret set $Name --repo $Repo"
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true

    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $psi
    [void]$process.Start()
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.StandardInput.Write($Value)
    $process.StandardInput.Close()
    $process.WaitForExit()

    $stdout = $stdoutTask.Result
    $stderr = $stderrTask.Result
    if ($process.ExitCode -ne 0) {
        if ($stdout) { Write-Host $stdout -ForegroundColor Yellow }
        if ($stderr) { Write-Host $stderr -ForegroundColor Yellow }
        throw "Falha ao cadastrar o segredo $Name."
    }
}

$securePassword = $null
$passwordPointer = [IntPtr]::Zero
$password = $null
$keyBytes = $null
$base64 = $null

try {
    Write-Host 'Lendo a keystore local...' -ForegroundColor Cyan
    $keyBytes = [IO.File]::ReadAllBytes($keyStore)
    if ($keyBytes.Length -eq 0) { throw 'A keystore está vazia.' }
    $base64 = [Convert]::ToBase64String($keyBytes)

    $securePassword = Read-Host 'Digite a senha da nova keystore' -AsSecureString
    if ($null -eq $securePassword -or $securePassword.Length -eq 0) { throw 'Senha não informada.' }
    $passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($securePassword)
    $password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer)

    Write-Host 'Enviando a keystore como segredo do GitHub...' -ForegroundColor Cyan
    Set-GitHubSecret -Name 'PROJECTIVY_BRIDGE_KEYSTORE_BASE64' -Value $base64 -Repo $Repository

    Write-Host 'Enviando a senha como segredo do GitHub...' -ForegroundColor Cyan
    Set-GitHubSecret -Name 'PB_KEYSTORE_PASS' -Value $password -Repo $Repository

    Write-Host 'Segredos cadastrados com sucesso. Nenhum valor secreto foi exibido.' -ForegroundColor Green
}
finally {
    if ($passwordPointer -ne [IntPtr]::Zero) {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer)
    }
    if ($null -ne $securePassword) { $securePassword.Dispose() }
    if ($null -ne $keyBytes) { [Array]::Clear($keyBytes,0,$keyBytes.Length) }
    $password = $null
    $base64 = $null
    $keyBytes = $null
}
