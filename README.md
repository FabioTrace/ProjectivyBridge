# ProjectivyBridge

Ponte entre o botão **HOME** do Fire TV e o **Projectivy Launcher**: mantém o Fire TV leve com uma limpeza de RAM seletiva e inclui um gerenciador nativo (sem bibliotecas externas) para diagnóstico, desempenho, atualização e registros — tudo empacotado em um único APK gerado no Windows.

Este repositório é o **gerador** do APK. O app Projectivy Launcher **não** é redistribuído aqui: a atualização é baixada diretamente das [releases oficiais](https://github.com/spocky/miproja1/releases).

## Funcionalidades

O APK gerado contém um único aplicativo com quatro mecanismos e cinco telas:

### Mecanismos HOME
- **Guard** (API 28+ / Fire OS 7 e 8): serviço de acessibilidade que redireciona o botão HOME para o Projectivy, com cobertura escura opcional e medição real da latência HOME → janela do Projectivy.
- **Keeper** (API 25–27 / Fire OS 6): fallback com UsageStats + AlarmManager; em API 26/27 inicia como serviço em primeiro plano com NotificationChannel. Requer Usage Access.
- **RamGuardian**: limpeza automática de RAM, ativada por padrão, event-driven e com cooldown — só age sob pressão real e com Usage Access concedido, preservando Projectivy, o último app usado, apps recentes (3/10/30 min configuráveis), apps protegidos pelo usuário, sistema/Amazon, VPNs, teclados e serviços de acessibilidade. Sem Usage Access, permanece habilitada, mas aguarda a permissão para não arriscar apps recentes.
- **BootReceiver**: reinicia o Keeper após o boot e após atualização do Bridge (somente API < 28).

### Telas do gerenciador (ManagerActivity)
| Aba | Conteúdo |
| --- | --- |
| **Início** | Atalho para o Projectivy, RAM ao vivo (atualiza a cada 3 s), estado do Bridge, latência HOME → Projectivy, versão instalada. |
| **Desempenho** | RAM/pressão, PSS/heap/CPU do Bridge, estado térmico, quadros lentos (FrameMetrics), gráfico de tendência de RAM, latência/média HOME ao vivo, teste prático de 20 s, análise e limpeza de processos (individual e em lote, com confirmação). |
| **Atualizações** | Consulta a release oficial no GitHub, compara com a versão instalada, baixa o APK com progresso, valida tamanho, SHA-256 (quando publicado) e pacote, e abre o instalador. |
| **Configurações** | Acessibilidade/Uso de Apps em todas as APIs, limpeza automática, transição HOME, tempo de preservação, lista de apps protegidos. |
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

- Nada de `force-stop`, `System.gc()`, limpeza de cache global, root ou gravação em `/system`.
- A limpeza automática vem ativada por padrão, tem cooldown, limite de apps por ciclo e janela de preservação; apps protegidos pelo usuário e usados recentemente nunca entram nela. Sem Usage Access a limpeza aguarda a permissão, em vez de executar sem a proteção de uso recente.
- O launcher Amazon, System UI, Bluetooth, configurações, OTA, Projectivy, VPNs, IMEs e serviços de acessibilidade são denylist fixa.
- A atualização do Projectivy só aceita URL da release oficial do repositório `spocky/miproja1`, conferindo SHA-256 (quando publicado), nome do pacote e versão antes de abrir o instalador.

## Como gerar o APK (Windows)

Requisitos: Windows 10/11, internet direta, ~500 MB livres e a chave original `projectivy-bridge.keystore` (alias `projectivybridge`).

```bat
GERAR-APK.bat
```

O script (`GERAR-APK.ps1`) baixa e valida automaticamente JDK 17 (Temurin), Android SDK (API 25 + Build Tools 34.0.0, conferido por SHA-256) e a fonte DumbTV `launcher-v1.13`, aplica o patch do Guard, injeta Keeper/BootReceiver/RamGuardian/ManagerActivity/ApkProvider, compila com `javac --release 8`, converte com `d8`, alinha com `zipalign` e assina com `apksigner`. Saída em `SAIDA/ProjectivyBridge.apk` + `SAIDA/SHA256.txt`.

> O gerador **não** procura, conecta ou modifica nenhuma Fire TV.

## Estrutura do repositório

```
GERAR-APK.bat / GERAR-APK.ps1   Gerador do APK (Windows)
src/ManagerActivity.java        Tela do gerenciador (5 abas)
src/RamGuardian.java            Guardião de RAM compartilhado
res/drawable/                   Ícone, banner e ícones de menu (vetoriais)
SAIDA/                          APK gerado + hash SHA-256
LEIA-ME.txt                     Manual completo do pacote
CHANGELOG-*.txt                 Histórico de versões
VALIDACAO-ESTATICA.txt          Resultado da verificação estática
LICENSE-DumbTV.txt              Licença MIT do DumbTV (base adaptada)
```

## Versão atual

**2.7.1** · versionCode **24** · versionName `1.20-ProjectivyBridge-2.7.1` (ver `CHANGELOG-2.7.1.txt`).

## Créditos e licença

- O Guard e partes da estrutura Android são adaptados do [DumbTV](https://github.com/humblemuzzu/dumbtv) (humblemuzzu), licença MIT — ver `LICENSE-DumbTV.txt`.
- O Projectivy Launcher é de seus autores; este projeto apenas o atualiza a partir das releases oficiais: https://github.com/spocky/miproja1/releases
