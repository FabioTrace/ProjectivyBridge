[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Repository
)

$ErrorActionPreference = 'Stop'
$repoRoot = $PSScriptRoot
$keyCandidates = @(
    (Join-Path $repoRoot 'FireHomeBridge-work\tools\projectivy-bridge.keystore'),
    (Join-Path $repoRoot 'FireHomeManager-work\tools\projectivy-bridge.keystore'),
    (Join-Path $repoRoot 'ProjectivyBridge-work\tools\projectivy-bridge.keystore'),
    (Join-Path $repoRoot 'FireHomeBridge-work\projectivy-bridge.keystore'),
    (Join-Path $repoRoot 'ProjectivyBridge-work\projectivy-bridge.keystore'),
    'C:\FireHomeBridge-Dependencies\projectivy-bridge.keystore',
    'C:\FireHomeBridge-Dependencies\chaves\projectivy-bridge.keystore',
    'C:\ProjectivyBridge-Dependencias\projectivy-bridge.keystore',
    'C:\ProjectivyBridge-Dependencias\chaves\projectivy-bridge.keystore'
)
$keyStore = $keyCandidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
if (-not $keyStore) {
    throw "Keystore original não encontrada. Execute GERAR-APK.bat com a keystore já usada na instalação 3.x; não crie outra chave para contornar a assinatura."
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
    Write-Host 'Lendo a keystore original do Fire Home Bridge...' -ForegroundColor Cyan
    $keyBytes = [IO.File]::ReadAllBytes($keyStore)
    if ($keyBytes.Length -eq 0) { throw 'A keystore está vazia.' }
    $base64 = [Convert]::ToBase64String($keyBytes)

    $securePassword = Read-Host 'Digite a senha da keystore original' -AsSecureString
    if ($null -eq $securePassword -or $securePassword.Length -eq 0) { throw 'Senha não informada.' }
    $passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($securePassword)
    $password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer)

    Write-Host 'Enviando a keystore como segredo do GitHub...' -ForegroundColor Cyan
    # Mantém os nomes dos segredos 3.x para não exigir reconfiguração manual do workflow.
    Set-GitHubSecret -Name 'PROJECTIVY_BRIDGE_KEYSTORE_BASE64' -Value $base64 -Repo $Repository

    Write-Host 'Enviando a senha como segredo do GitHub...' -ForegroundColor Cyan
    Set-GitHubSecret -Name 'PB_KEYSTORE_PASS' -Value $password -Repo $Repository

    Write-Host 'Segredos cadastrados. Nenhum valor secreto foi exibido.' -ForegroundColor Green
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
