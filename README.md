# Fire Home Bridge

**Gerenciador de launchers e do botão HOME para Amazon Fire TV.**

Versão: **4.0.0** · `versionCode` 43 · `applicationId com.firehome.manager` · `minSdk 25` · `targetSdk 36`.

O Fire Home Bridge reúne catálogo e instalação de launchers, seleção de destino principal e fallback, encaminhamento e recuperação do botão HOME, diagnóstico de desempenho e manutenção seletiva de memória. O Projectivy é uma opção de launcher, não uma dependência obrigatória.

## Identidade 4.0.0

Esta versão adota uma identidade Android própria: `com.firehome.manager`. O nome e o ícone atuais são mantidos como Fire Home Bridge. A instalação é separada da versão anterior `tv.dumbtv.home`; Android não converte uma instalação em outra apenas porque a assinatura é igual. Instale e valide a nova versão antes de remover a anterior. Permissões concedidas via ADB e serviços de Acessibilidade devem ser configurados novamente para o novo pacote.

A keystore original do projeto é mantida para assinar esta versão e futuras atualizações do novo application ID. Ela não transforma a instalação nova em atualização in-place da identidade antiga.

## Compilação pelo GitHub Actions

O checkout usa Git SHA-256 no repositório público FabioTrace/ProjectivyBridge e exige o commit exato que disparou a execução. O formato do Git é independente da assinatura Android.

A branch `migration/fire-home-manager-4.0.0` usa Windows, Java 17 e SDK 36. Cada push nessa branch confere os hashes, executa os sete testes e compila. Apenas a etapa de assinatura recebe os segredos do repositório de destino, `PROJECTIVY_BRIDGE_KEYSTORE_BASE64` e `PB_KEYSTORE_PASS`. Use a chave original com alias `projectivybridge`. Nunca inclua esses valores em commits ou conversas.

O Artifact `FireHomeBridge-4.0.0-Install` exige assinatura válida, certificado de referência e hash conferido. Consulte VALIDACAO-FIRE-TV.md antes de aprovar a Release. Não há publicação automática. Para atualizar a fonte, revise o diff e regenere FONTES.sha256 com os hashes SHA-256 dos arquivos versionados, exceto o próprio índice, no formato sha256sum.

## Instalação pelo PC

O artefato inclui `INSTALAR-FIRE-HOME-BRIDGE.bat` e o script PowerShell correspondente. Eles instalam via ADB, conferem o SHA-256, tentam conceder `READ_LOGS` e `WRITE_SECURE_SETTINGS`, colocam o pacote na whitelist quando suportado e abrem o aplicativo. O instalador não desinstala nem altera o pacote anterior, não ativa/desativa serviços de Acessibilidade e não sobrescreve configurações globais.

## Permissões e primeira configuração

Como o package ID mudou, conceda as permissões especiais pelo ADB depois de instalar o APK:

```powershell
adb shell pm grant com.firehome.manager android.permission.READ_LOGS
adb shell pm grant com.firehome.manager android.permission.WRITE_SECURE_SETTINGS
```

Ative manualmente o serviço **Fire Home Bridge - Serviço HOME** em Configurações de Acessibilidade. Preserve outros serviços necessários. O acesso a Uso de Apps pode exigir ativação separada nas configurações do Fire OS. A versão anterior deve permanecer instalada até concluir os testes. No Fire OS 7/API 28, antes de ativar o Guard novo, desative somente o Guard antigo em Acessibilidade (sem forçar parada nem desinstalar o app antigo) para que o serviço antigo restaure seu valor original de `alarm_manager_constants`. Depois confira `adb shell settings get global alarm_manager_constants`; se `min_futurity=0` ainda aparecer, não ative o Guard novo até restaurar o valor original. O novo pacote não consegue ler as preferências privadas do pacote antigo e, portanto, não pode adivinhar esse baseline.

## Botão HOME e limites

`Guard` coordena sinais de acessibilidade, tecla e ActivityManager. `HomeLogcatWatcher` observa ActivityManager quando `READ_LOGS` está concedida; a mudança de janela permanece como fallback. `HomeRequestGate` filtra duplicatas do mesmo toque sem impor teto global de pressões físicas. A política limita recuperação automática para não criar loops.

O Fire OS pode apresentar a janela Amazon antes do redirecionamento. O aplicativo não usa overlay preto ou prévia sintética e não pode garantir ausência absoluta de quadros Amazon em todos os firmwares. É necessária validação por captura HDMI no aparelho real.

## Memória

A limpeza é seletiva, guiada por pressão real, protege o launcher ativo, apps recentes, componentes essenciais, VPN/Bluetooth e workers de sincronização. Workers são revalidados imediatamente antes de cada solicitação. Em Android 14/API 34+, o sistema restringe encerramento de processos de terceiros; a interface informa essa limitação em vez de declarar sucesso fictício.

## Segurança e validação

O repositório não contém keystore nem senha. Os testes Java determinísticos e a compilação/assinatura são executados pelo GitHub Actions. O sucesso do CI não comprova o comportamento de HOME ou a ausência de flash da Amazon no hardware. Teste atualização de permissões, reinicialização, HOME repetido, troca/fallback de launchers, sincronizações, VPN/Bluetooth, limpeza de RAM e captura HDMI antes de remover a instalação anterior.
