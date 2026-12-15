# Arquitetura do Fire Home Bridge 4.0.0

## Identidade Android

- Nome visível: Fire Home Bridge.
- Application ID e pacote Java: `com.firehome.manager`.
- Autoridade do provider: `com.firehome.manager.apkprovider`.
- Permissão interna: `com.firehome.manager.permission.INTERNAL`.
- Ações internas: prefixo `com.firehome.manager.action.*`.
- `versionName`: 4.0.0; `versionCode`: 43.

A identidade antiga `tv.dumbtv.home` não é usada pelo código de execução. O package ID novo instala um aplicativo separado; permissões especiais e Acessibilidade precisam ser configuradas novamente. O pacote antigo deve permanecer disponível até os testes de migração terminarem.

## Componentes

| Classe | Responsabilidade |
|---|---|
| `ProductIdentity` | Marca, ID Android e versão. |
| `ManagerActivity` | Interface de TV, catálogo de launchers, instalação de APK, configurações, diagnóstico e ferramentas de memória. |
| `Guard` | Serviço de Acessibilidade; coordena sinais HOME, launcher escolhido, recuperação e latência. |
| `HomeLogcatWatcher` | Worker do Guard para ler eventos ActivityManager quando `READ_LOGS` está concedida. |
| `HomeLogParser` | Parser estrito dos registros threadtime/epoch/uid. |
| `HomeRequestGate` | Deduplicação por origem/janela; não impõe limite global de toques HOME. |
| `HomeLaunchPolicy` | Tentativa imediata, retries e recuperação limitada. |
| `AlarmTuning` / `AlarmConfig` | Ajuste opcional de `min_futurity` apenas em API 28, com restauração condicional. |
| `LauncherCatalog` / `LauncherController` | Descoberta, cadastro, instalação e abertura do launcher ativo/fallback. |
| `RamGuardian` / `RamCleanupPolicy` | Diagnóstico de memória, elegibilidade, proteção de workers e limpeza seletiva. |
| `Keeper` | Caminho para Fire OS 6/API 25–27, condicionado ao acesso a Uso de Apps. |
| `BootReceiver` / `ApkProvider` | Recuperação após boot/atualização e fornecimento do APK selecionado ao instalador Android. |

## Fluxo HOME

`controle remoto → Fire OS → sinais disponíveis → gate → Guard → PendingIntent/AlarmManager ou abertura direta → launcher escolhido`.

O firmware pode consumir HOME antes de entregar a tecla ao serviço de Acessibilidade. Em API 28+, o caminho antecipado observa eventos do ActivityManager quando `READ_LOGS` está disponível; mudança de janela é fallback. O watcher vive no processo do Guard, sem FGS separado.

## Memória

Apps recentes, launcher ativo, serviços essenciais, VPN/Bluetooth e sincronizações conhecidas são protegidos. Workers são revalidados próximo da solicitação. Em API 34+, a interface informa diagnóstico passivo quando o sistema bloqueia o encerramento de terceiros.

## Limites

Nenhum overlay preto ou captura sintética é usado para esconder a Amazon. O aplicativo não controla a composição de janelas do firmware; ausência absoluta de quadros Amazon/pretos exige validação HDMI no Fire TV físico.
