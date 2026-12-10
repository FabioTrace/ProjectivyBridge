# Iniciar uma nova identidade de assinatura

A identidade antiga foi aposentada. A partir deste reset, todas as versões futuras devem ser assinadas com a nova keystore criada pelo gerador. Não misture APKs assinados com chaves diferentes.

## 1. Gerar a nova chave no Windows

Abra PowerShell na pasta do repositório e execute:

```powershell
Set-ExecutionPolicy -Scope Process Bypass -Force
.\GERAR-APK.ps1 -NovaChave
```

O gerador prepara as dependências, executa os testes e compila o APK. Na etapa de assinatura, ele:

- arquiva uma keystore anterior que esteja no local padrão, sem apagá-la;
- cria uma keystore PKCS12 com alias `projectivybridge`, RSA 2048 e SHA256withRSA;
- solicita uma senha segura, sem gravá-la no repositório; use apenas caracteres ASCII imprimíveis (letras sem acento, números e símbolos comuns), sem acentos, emoji ou caracteres Unicode;
- atualiza `CERTIFICADO-REFERENCIA-SHA256.txt` com a nova impressão digital;
- assina e verifica o APK com a nova chave.

A nova chave fica em `ProjectivyBridge-work\tools\projectivy-bridge.keystore`. Faça uma cópia de segurança offline, em local seguro. A senha e a chave são irrecuperáveis pelo gerador se forem perdidas. O script cria um marcador local para impedir que uma segunda execução de `-NovaChave` substitua essa identidade por acidente. Nas próximas compilações, execute apenas `GERAR-APK.ps1`, sem `-NovaChave`.

Se a pasta do repositório ainda não existe no PC, faça um clone:

```powershell
git clone https://github.com/FabioTrace/ProjectivyBridge.git
Set-Location .\ProjectivyBridge
```

## 2. Publicar a impressão digital no repositório

Depois que o primeiro build local concluir, envie apenas o arquivo público do certificado:

```powershell
git add CERTIFICADO-REFERENCIA-SHA256.txt
git commit -m "Define nova identidade de assinatura"
git push origin main
```

Nunca adicione `ProjectivyBridge-work`, `*.keystore`, `projectivy-bridge.pass` ou qualquer backup de chave ao Git.

## 3. Configurar os segredos de build remoto

Instale o GitHub CLI, se necessário:

```powershell
winget install --id GitHub.cli -e
gh auth login
```

Depois, na pasta do repositório, execute:

```powershell
.\SETAR-SEGREDOS-GITHUB.ps1
```

O script lê a keystore local, solicita a senha de forma protegida e envia os dois segredos diretamente ao repositório como GitHub Actions secrets. Ele não escreve Base64, senha ou chave em arquivo nem os exibe na tela.

Os segredos cadastrados são:

- `PROJECTIVY_BRIDGE_KEYSTORE_BASE64`
- `PB_KEYSTORE_PASS`

Alternativamente, cadastre-os manualmente em **GitHub → Settings → Secrets and variables → Actions**. O primeiro é o conteúdo Base64 da keystore; o segundo é a senha.

## 4. Compilar e baixar as próximas versões

A configuração da assinatura é feita uma única vez. Com os dois segredos já cadastrados, não é preciso executar comandos ou iniciar o workflow manualmente.

Sempre que alterações forem enviadas para a branch `main`:

1. O GitHub Actions executa o gerador completo no Windows.
2. O APK é assinado com a mesma keystore e tem a assinatura e o SHA-256 verificados.
3. O workflow lê `versionName` e `versionCode` diretamente do gerador.
4. O GitHub cria uma Release com o nome `ProjectivyBridge <versão>`, anexando `ProjectivyBridge.apk` e `SHA256.txt`.

A tag técnica usa `v<versão>-build.<execução>` para permitir mais de uma compilação da mesma versão sem colisão. Baixe a versão mais recente em [GitHub Releases](https://github.com/FabioTrace/ProjectivyBridge/releases).

## Regras permanentes

- A nova keystore passa a ser a identidade oficial deste repositório.
- Guarde pelo menos duas cópias protegidas da keystore e registre a senha em um gerenciador seguro.
- Não gere outra chave para cada versão. Isso quebra a atualização sobre instalações já assinadas.
- A desinstalação do aplicativo antigo permite instalar a primeira versão com o novo certificado; as próximas atualizações devem conservar esta nova chave.
- A criação da nova chave ocorre no seu computador. O GitHub recebe apenas a keystore codificada nos secrets, necessária para compilar versões futuras.
- O APK local da primeira compilação e todos os APKs remotos futuros devem apresentar o mesmo SHA-256 do certificado.
