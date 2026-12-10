VALIDAÇÃO — PROJECTIVY BRIDGE 2.8.1

Verificado nesta execução:
[OK] Testes determinísticos de HomeLaunchPolicy: primeiro lançamento imediato, rajadas coalescadas, novo clique após 250 ms, modo sem retry, alternância de retries em tempo real, cancelamento e limite de tentativas.
[OK] Testes determinísticos de AlarmConfig: leitura, preservação dos outros parâmetros, inclusão e duplicação de min_futurity.
[OK] Compilação real de todas as fontes Java contra Android API 25 usando javac --release 8, -Xlint:all e -Werror; nenhum warning/erro.
[OK] Conversão D8 com --min-api 25, alinhamento zipalign e verificação apksigner em APK de validação.
[OK] APK de validação contém Guard, AlarmTuning, AlarmConfig, HomeLaunchPolicy e Keeper no DEX.
[OK] Manifesto gerado: package tv.dumbtv.home, versionCode 26, versionName 1.20-ProjectivyBridge-2.8.1, minSdk 25 e targetSdk 28.
[OK] Manifesto contém WRITE_SECURE_SETTINGS, PACKAGE_USAGE_STATS sem maxSdkVersion, FOREGROUND_SERVICE, KILL_BACKGROUND_PROCESSES e demais permissões esperadas.
[OK] res/xml/guard.xml contém typeWindowStateChanged, canRequestFilterKeyEvents=true e flagRequestFilterKeyEvents.
[OK] ManagerActivity é a única atividade LAUNCHER/LEANBACK_LAUNCHER; a Home legada continua não exportada e sem filtros.
[OK] AlarmTuning.engage e isOptimized estão restritos ao API 28; release continua restaurando valores órfãos de versões anteriores em qualquer API.
[OK] O botão "Otimizar alarme HOME" aparece somente quando Build.VERSION.SDK_INT == 28.
[OK] ManagerActivity chama Guard.refreshAlarmTuning após aplicar/restaurar o ajuste; o Guard atualiza HomeLaunchPolicy em tempo real.
[OK] GERAR-APK.ps1 passou no parser do PowerShell 7.4.6; os here-strings e a sintaxe estão válidos.
[OK] Leitura automática da senha via projectivy-bridge.pass e exportação para PB_KEYSTORE_PASS validadas no PowerShell; o arquivo local não deve ser compartilhado.
[OK] git diff --check sem erros de whitespace.

Limitações / testes pendentes:
[ ] Teste físico do botão HOME em Fire OS 7/API 28 com e sem WRITE_SECURE_SETTINGS, incluindo concessão da permissão com o Guard já em execução.
[ ] Teste físico do botão HOME em Fire OS 8/API 30, incluindo rajadas de cliques.
[ ] Teste físico do Keeper em Fire OS 6/API 25–27.
[ ] Medição da latência real em cada aparelho; os valores exibidos pelo Manager são medições, não promessas.
[ ] Comparação do certificado do APK final com a instalação existente da Bridge v6.

O APK gerado nesta execução usou uma chave de teste exclusiva para validar o build e NÃO deve ser instalado sobre a versão original. Gere o APK final no Windows com projectivy-bridge.keystore antes de instalar.


REVISÃO DE PUBLICAÇÃO — PROJECTIVY BRIDGE 2.8.2

Verificado nesta revisão independente:
[OK] Ao conectar, Guard chama AlarmTuning.engage somente em API 28 e AlarmTuning.release em todas as demais APIs, limpando valores globais órfãos sem esperar a abertura do Manager.
[OK] versionCode incrementado de 26 para 27; versionName atualizado para 1.22-ProjectivyBridge-2.8.2.
[OK] Arquivo projectivy-bridge.pass removido da distribuição; .gitignore cobre senha e formatos comuns de keystore.
[OK] HomeLaunchPolicyTest passou com javac 21 usando --release 8, -Xlint:all, -Xlint:-options e -Werror.
[OK] AlarmConfigTest passou com javac 21 usando --release 8, -Xlint:all, -Xlint:-options e -Werror.
[OK] GERAR-APK.ps1 mantém leitura opcional de senha local e prompt seguro, sem senha embutida no repositório.

Ainda não verificado nesta revisão:
[ ] Compilação Android completa do APK 2.8.2 com o gerador Windows.
[ ] Assinatura do APK 2.8.2 com a keystore original e correspondência com o certificado do Bridge instalado.
[ ] Testes físicos HOME/latência e limpeza de RAM em Fire OS 6/API 25-27, Fire OS 7/API 28 e Fire OS 8/API 30.
