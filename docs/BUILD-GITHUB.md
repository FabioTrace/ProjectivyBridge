# Gerar o APK pelo GitHub Actions

O workflow **Gerar APK assinado (Windows)** executa o gerador original em um runner Windows. Ele não usa uma chave de teste: exige a mesma keystore privada do Bridge já instalado e verifica o certificado contra `CERTIFICADO-REFERENCIA-SHA256.txt`.

## 1. Preparar a chave original no Windows

Localize a keystore que já é usada para gerar atualizações compatíveis. Não crie uma keystore nova. No PowerShell, ajuste a lista se a chave estiver em outro local:

```powershell
$candidatos = @(
  'C:\ProjectivyBridge-Dependencias\projectivy-bridge.keystore',
  'C:\ProjectivyBridge-Dependencias\chaves\projectivy-bridge.keystore',
  (Join-Path $env:USERPROFILE 'Downloads\ProjectivyBridge-Pacote\ProjectivyBridge-work\tools\projectivy-bridge.keystore'),
  (Join-Path $env:USERPROFILE 'Downloads\ProjectivyBridge-Pacote\ProjectivyBridge-work\projectivy-bridge.keystore')
)
$keystore = $candidatos | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
if (-not $keystore) { throw 'Keystore original não encontrada. Não gere outra chave.' }
[Convert]::ToBase64String([IO.File]::ReadAllBytes($keystore)) | Set-Clipboard
Write-Host "Keystore preparada para copiar: $keystore"
```

O comando coloca o conteúdo codificado em Base64 na área de transferência. Base64 não protege a chave; trate esse conteúdo como segredo e não o envie em conversas, issues ou commits.

## 2. Cadastrar os segredos no GitHub

No repositório, abra **Settings → Secrets and variables → Actions → New repository secret** e crie:

| Nome do segredo | Valor |
| --- | --- |
| `PROJECTIVY_BRIDGE_KEYSTORE_BASE64` | O conteúdo Base64 copiado no passo anterior |
| `PB_KEYSTORE_PASS` | A senha da keystore original |

Use a senha correspondente à chave original. O gerador também exige o alias `projectivybridge`. O segredo não é exibido novamente pelo GitHub.

## 3. Executar a compilação

1. Abra a aba **Actions** do repositório.
2. Selecione **Gerar APK assinado (Windows)**.
3. Clique em **Run workflow** e mantenha a branch `main`.
4. Aguarde a execução terminar com sucesso.

O workflow restaura a keystore no diretório temporário de trabalho, executa `GERAR-APK.ps1`, valida novamente o hash do APK e remove o arquivo privado da área de trabalho do runner.

## 4. Baixar o APK

Na execução concluída, baixe o artefato **ProjectivyBridge-APK**. O ZIP do artefato contém:

- `ProjectivyBridge.apk` — APK assinado com a chave original;
- `SHA256.txt` — hash SHA-256 do arquivo APK.

O artefato expira após 14 dias. O workflow não faz commit do APK nem publica uma Release automaticamente.

## Segurança e falhas esperadas

- Não envie a keystore nem a senha ao GitHub como arquivos do repositório; cadastre-as somente em **Actions secrets**.
- Não use chave de teste, chave debug ou uma chave recém-criada para atualizar a instalação atual.
- Se o segredo estiver ausente, Base64 inválido, senha incorreta, alias ausente ou certificado diferente, a compilação falha e não publica um APK.
- O job só roda quando iniciado a partir da branch `main`.
- O workflow não conecta a Fire TV e não instala o APK. A instalação continua sendo uma ação manual.
- O código do gerador baixa as dependências de compilação sob demanda no runner Windows. O primeiro build pode levar mais tempo que os seguintes; o repositório não armazena SDKs, JDKs ou fontes de terceiros.
