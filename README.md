# ProjectivyBridge

Ponte entre o botão **HOME** do Fire TV e o **Projectivy Launcher**: mantém o Fire TV leve com uma limpeza de RAM seletiva e inclui um gerenciador nativo (sem bibliotecas externas) para diagnóstico, desempenho, atualização e registros — tudo empacotado em um único APK. A geração pode ser feita localmente no Windows ou pelo GitHub Actions em um runner Windows.

Este repositório é o **gerador** do APK. O app Projectivy Launcher **não** é redistribuído aqui: a atualização é baixada diretamente das [releases oficiais](https://github.com/spocky/miproja1/releases).

## Funcionalidades

O APK gerado contém um único aplicativo com quatro mecanismos e cinco telas:

### Mecanismos HOME
- **Guard** (API 28+ / Fire OS 7 e 8): filtro HOME por acessibilidade com dois caminhos. Quando o firmware entrega `KEYCODE_HOME`, a tecla é consumida e o Projectivy abre antes da Amazon. Quando o Fire OS consome a tecla antes do app, o Guard reage ao primeiro evento da janela Amazon, cobre a tela e abre o Projectivy sem o antigo retry fixo de 1 segundo. No Fire OS 8 o lançamento é direto; no Fire OS 7 usa alarme do sistema e pode aplicar `min_futurity=0` quando `WRITE_SECURE_SETTINGS` é concedida uma vez via ADB.
- **Keeper** (API 25–27 / Fire OS 6): fallback com UsageStats + AlarmManager; em API 26/27 inicia como serviço em primeiro plano com NotificationChannel. Requer Usage Access. A consulta foi reduzida para 150 ms e o debounce para 500 ms.
- **RamGuardian**: limpeza automática de RAM, ativada por padrão, event-driven e com cooldown — só age sob pressão real e com Usage Access concedido, preservando Projectivy, o último app usado, apps recentes (3/10/30 min configuráveis), apps protegidos pelo usuário, sistema/Amazon, VPNs, teclados e serviços de acessibilidade. Sem Usage Access, permanece habilitada, mas aguarda a permissão para não arriscar apps recentes.
- **BootReceiver**: reinicia o Keeper após o boot e após atualização do Bridge (somente API < 28).

### Telas do gerenciador (ManagerActivity)
| Aba | Conteúdo |
| --- | --- |
| **Início** | Atalho para o Projectivy, RAM ao vivo (atualiza a cada 3 s), estado do Bridge, latência HOME → Projectivy, versão instalada. |
| **Desempenho** | RAM/pressão, PSS/heap/CPU do Bridge, estado térmico, quadros lentos (FrameMetrics), gráfico de tendência de RAM, latência/média HOME ao vivo, teste prático de 20 s, análise e limpeza de processos (individual e em lote, com confirmação). |
| **Atualizações** | Consulta a release oficial no GitHub, compara com a versão instalada, baixa o APK com progresso, valida tamanho, SHA-256 (quando publicado) e pacote, e abre o instalador. |
| **Configurações** | Acessibilidade/Uso de Apps em todas as APIs, limpeza automática, cobertura instantânea, estado e otimização do alarme HOME, tempo de preservação, lista de apps protegidos. |
| **Registros** | Histórico local das ações (limpeza, atualizações, testes), com confirmação para limpar. |

## Matriz de compatibilidade

| Perfil | Mecanismo | Processos / RAM |
| --- | --- | --- |
| API 25–27 · Fire OS 6 | Keeper (Usage Access; FGS + canal em API 26/27) | PSS e limpeza conforme exposição do firmware |
| API 28 · Fire OS 7 | Guard (Acessibilidade); Usage Access para análise e proteção de apps recentes | PSS real, limpeza individual e em lote — perfil de referência (Fire TV Stick 3, Fire OS 7.7.1.8) |
| API 30 · Fire OS 8 | Guard (Acessibilidade); Usage Access para análise e limpeza | Listagem por Uso de Apps e limpeza disponíveis; **PSS individual indisponível** (restrição do Android 10+) |

### Uso de Apps e limpeza segura

O acesso a Uso de Apps é solicitado em todas as APIs suportadas. No API 25–27 ele também é necessário para o Keeper redirecionar HOME; no API 28/30 o Guard continua funcionando sem essa permissão, mas a análise e a limpeza automática/manual aguardam Usage Access para preservar apps usados nos últimos 3/10/30 minutos. A tela Configurações oferece o atalho em todas as APIs. Se a consulta de Uso de Apps falhar ou não retornar dados, a limpeza não executa nenhuma ação. A limpeza automática continua ativada por padrão e a preferência existente é preservada em atualizações.

## Limites de segurança

- O APK comum não pode substituir o launcher protegido da Amazon nem conceder a própria permissão de Acessibilidade. Em firmwares que consomem HOME antes de qualquer app, o primeiro sinal observável é a janela Amazon; a cobertura escura é ativada nesse instante e sai quando o Projectivy aparece, com timeout de segurança para não travar a tela se o launcher falhar. Por isso, “zero milissegundos” e “zero frame da Amazon” não podem ser prometidos em todo Fire Stick sem root/privilégio de sistema. O caminho por tecla elimina a Amazon quando o firmware entrega `KEYCODE_HOME`; o Fire OS 8 usa lançamento direto; o Fire OS 7 fica instantâneo com `min_futurity=0`.
- Nada de `force-stop`, `System.gc()`, limpeza de cache global, root ou gravação em `/system`.
- A limpeza automática vem ativada por padrão, tem cooldown, limite de apps por ciclo e janela de preservação; apps protegidos pelo usuário e usados recentemente nunca entram nela. Sem Usage Access a limpeza aguarda a permissão, em vez de executar sem a proteção de uso recente.
- O launcher Amazon, System UI, Bluetooth, configurações, OTA, Projectivy, VPNs, IMEs e serviços de acessibilidade são denylist fixa.
- A atualização do Projectivy só aceita URL da release oficial do repositório `spocky/miproja1`, conferindo SHA-256 (quando publicado), nome do pacote e versão antes de abrir o instalador.

## Otimização opcional do Fire OS 7

O Fire OS 7 pode impor `min_futurity` ao alarme que escapa do atraso de 5 segundos após HOME. Para removê-lo sem root, conceda uma única permissão de desenvolvimento ao Bridge:

```bat
adb shell pm grant tv.dumbtv.home android.permission.WRITE_SECURE_SETTINGS
```

Depois abra o Bridge e use **Configurações → Otimizar alarme HOME**. A opção existe somente no API 28/Fire OS 7. O Guard preserva os demais parâmetros do alarme, grava o valor original, restaura quando o serviço é desligado e atualiza a política de retries em tempo real quando a permissão é concedida. Ao conectar em APIs diferentes da 28, também restaura imediatamente eventuais ajustes globais órfãos de versões anteriores. Sem essa concessão, o app continua funcionando e mantém a cobertura escura, mas a latência do alarme depende do firmware. No Fire OS 8/API 29+ o Bridge usa lançamento direto e não altera `alarm_manager_constants`.

## Como obter o APK

A assinatura já foi configurada. Cada envio de alterações para a branch `main` dispara a compilação automática. O nome da Release é extraído do `versionName` do APK: por exemplo, `ProjectivyBridge 2.8.2`. O `versionCode` também é registrado na descrição. A tag técnica inclui o número da execução para permitir builds repetidos da mesma versão sem colisões.

Baixe `ProjectivyBridge.apk` em [Releases](https://github.com/FabioTrace/ProjectivyBridge/releases). Não é necessário iniciar o workflow manualmente nem baixar artefatos temporários.

### Compilação local no Windows

A compilação local continua disponível. Depois da configuração inicial da assinatura, execute:

```powershell
.\GERAR-APK.ps1
```

A saída é `SAIDA/ProjectivyBridge.apk` e `SAIDA/SHA256.txt`. Não execute novamente `-NovaChave`: todas as versões precisam usar a mesma keystore.

> O gerador não procura, conecta ou modifica nenhuma Fire TV.

## Estrutura do repositório

```
.github/workflows/gerar-apk.yml  Build assinado no GitHub Actions
GERAR-APK.bat / GERAR-APK.ps1   Gerador original (Windows)
src/                            Código Java do Bridge
res/                            Recursos Android
tests/                          Testes determinísticos HOME/alarme
docs/MANUAL.md                  Manual completo
docs/BUILD-GITHUB.md            Configuração segura do build na nuvem
docs/changelog/                 Histórico de versões
docs/VALIDACAO-ESTATICA.md      Registro de validações anteriores
docs/CREDITOS.md                Créditos e proveniência
CERTIFICADO-REFERENCIA-SHA256.txt  Impressão digital obrigatória
LICENSE-DumbTV.txt              Licença MIT da base adaptada
SAIDA/                          Saída local do APK (ignorada pelo Git)
```

## Versão atual

**2.8.2** · versionCode **27** · versionName `1.22-ProjectivyBridge-2.8.2` (ver [histórico 2.8.2](docs/changelog/CHANGELOG-2.8.2.txt)).


## Créditos e licença

- O Guard e partes da estrutura Android são adaptados do [DumbTV](https://github.com/humblemuzzu/dumbtv) (humblemuzzu), licença MIT — ver `LICENSE-DumbTV.txt` e [docs/CREDITOS.md](docs/CREDITOS.md).
- O Projectivy Launcher é de seus autores; este projeto apenas o atualiza a partir das releases oficiais: https://github.com/spocky/miproja1/releases
