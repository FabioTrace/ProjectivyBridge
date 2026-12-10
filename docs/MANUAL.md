PROJECTIVY BRIDGE — MANUAL DO GERADOR DE APK 2.8.2
========================================

Correções da 2.8.2: ao conectar, o Guard restaura ajustes globais órfãos de versões anteriores em APIs diferentes da 28; preserva a atualização em tempo real dos retries; incrementa o versionCode para 27 e remove a senha em texto puro da distribuição. Veja changelog/CHANGELOG-2.8.2.txt. A revisão 2.8.1 restringiu a otimização do alarme à API 28 e corrigiu a troca de retries sem reiniciar o Guard; veja changelog/CHANGELOG-2.8.1.txt.

Correções da 2.8.0: HOME imediato com filtro de KEYCODE_HOME quando o firmware entrega a tecla; fallback pela janela Amazon sem o retry fixo de 1 segundo; lançamento direto no Fire OS 8; alarme do sistema no Fire OS 7 com otimização opcional de min_futurity=0; cobertura escura instantânea ativada por padrão; política de rajadas/retries testada; Keeper do Fire OS 6 com polling de 150 ms e debounce de 500 ms. Veja changelog/CHANGELOG-2.8.0.txt.

Correções da 2.7.1: Keeper usa canal de notificação em API 26/27 e inicia com startForegroundService; o Keeper é iniciado ao retornar do ajuste de Uso de Apps e após os broadcasts de boot/atualização; PACKAGE_USAGE_STATS fica disponível também em API 28/30; a tela Configurações abre Uso de Apps em todas as APIs; a limpeza automática e manual aguarda essa permissão, aborta se a consulta de Uso de Apps falhar e exclui apps usados dentro da janela configurada também na revalidação; a limpeza automática continua ativada por padrão e a preferência existente é preservada; senha da keystore solicitada de forma segura e assinatura comparada com o certificado do APK 2.7.0. Veja changelog/CHANGELOG-2.7.1.txt.

Correções da 2.7.0: diagnóstico do Keeper corrigido nas APIs 26/27 (mecanismo, Estado do Bridge e latência HOME agora são reportados corretamente fora da API 25); Configurações mostra o status de Uso de Apps; RAM e latência HOME atualizam ao vivo nas telas Início e Desempenho; "Limpar histórico" pede confirmação; o botão Voltar do controle remoto volta para a Início em vez de fechar o app; a lógica de proteção/formatação compartilhada entre o Guardião e o Gerenciador foi unificada em uma única implementação. Veja changelog/CHANGELOG-2.7.0.txt.

Novidades da 2.6.0: apps protegidos pelo usuário, tempo de preservação configurável (3/10/30 min), comparação entre versão instalada e versão oficial na aba Atualizações, download do Projectivy com progresso, conferência de tamanho e SHA-256. Veja changelog/CHANGELOG-2.6.0.txt.

ESTE REPOSITÓRIO SERVE APENAS PARA GERAR O APK.

Também é possível compilar pelo GitHub Actions, usando a mesma chave de assinatura original guardada nos segredos do repositório. Consulte BUILD-GITHUB.md nesta pasta para configurar a geração na nuvem.

O diagnóstico, a medição de desempenho, a leitura de processos, a limpeza seletiva, as atualizações do Projectivy e os registros são funções do aplicativo instalado na Fire TV. Não existe analisador de desempenho separado para o PC e o gerador não se conecta à televisão.

1. GERAR O APK
--------------
Requisitos:
- Windows 10/11 com internet direta;
- espaço livre para baixar JDK 17, ferramentas Android, API 25, Build Tools 34.0.0 e fonte DumbTV v1.13 (aproximadamente 500 MB ou mais, dependendo do cache).

A identidade de assinatura anterior foi aposentada. Na primeira compilação, gere a nova chave com `GERAR-APK.ps1 -NovaChave`. O gerador cria a keystore e atualiza `CERTIFICADO-REFERENCIA-SHA256.txt`. Guarde cópias seguras da nova keystore e da senha.

O arquivo projectivy-bridge.pass é opcional, deve ser criado localmente pelo usuário e não acompanha este ZIP. Ele armazena a senha em texto puro; prefira o prompt seguro ou proteja o computador e o arquivo. Nunca o publique no GitHub.

Na primeira geração, execute GERAR-APK.ps1 -NovaChave para criar a nova identidade. Depois, para compilar no PC, execute GERAR-APK.bat. Para gerar na nuvem, publique a nova impressão digital e configure os segredos conforme BUILD-GITHUB.md. O gerador reutiliza os arquivos válidos e baixa automaticamente apenas o que estiver ausente ou inválido para C:\ProjectivyBridge-Dependencias. Os downloads usam HTTPS e o pacote de ferramentas Android é conferido por SHA-256. Não é necessário configurar proxy. O arquivo será criado em:
SAIDA\ProjectivyBridge.apk

A geração requer internet para dependências que ainda não estejam disponíveis. Depois do primeiro download, os arquivos ficam em C:\ProjectivyBridge-Dependencias e são reutilizados. O script não procura, conecta ou modifica Fire TV.

IMPORTANTE SOBRE A ASSINATURA
-----------------------------
O pacote mantém o identificador tv.dumbtv.home e incrementa o versionCode para 27 (versionName 1.22-ProjectivyBridge-2.8.2). A chave original do Bridge v6 é obrigatória; além da validação criptográfica, o gerador compara o certificado com a impressão digital do APK de referência 2.7.0. Se ela não for encontrada ou não abrir com o alias esperado, a geração será interrompida. Não desinstale a Bridge antiga para contornar erro de assinatura.

2. FUNÇÕES QUE FICAM DENTRO DO APK
----------------------------------
- interface para TV com foco por controle remoto, ícones nos menus e ações, ícone de aplicativo e banner próprios; o botão Voltar retorna à Início em vez de fechar o app a partir de uma aba;
- abertura direta do Projectivy, filtro HOME por tecla quando disponível e cobertura escura instantânea por padrão;
- diagnóstico do modelo, Fire OS/API, estado do Guard/Keeper (inclusive Uso de Apps), estado da aceleração HOME e otimização do alarme no Fire OS 7;
- RAM global disponível/total, pressão de memória e histórico gráfico local, atualizados ao vivo na tela Início;
- PSS, heap e CPU do próprio Bridge;
- estado térmico, quando o firmware fornece a informação;
- quadros lentos da tela do gerenciador;
- tempo entre o início do redirecionamento pelo Guard e o evento de janela do Projectivy, atualizado ao vivo na tela Desempenho;
- teste prático de 20 segundos;
- leitura de PSS de processos em segundo plano no Fire OS 6/7 (apps de usuário e alguns opcionais da Amazon), somente quando o próprio sistema expõe PID e memória reais;
- listagem por Uso de Apps no Fire OS 8 (sem PSS), apenas de apps de usuário recentes;
- encerramento individual confirmado e limpeza em lote ("Liberar seguros"), com revalidação das proteções e do PSS imediatamente antes da ação;
- apps que o usuário protege ficam sempre fora da limpeza automática, individual e em lote; a lista fica em Configurações, com botão para remover;
- tempo de preservação dos apps usados recentemente configurável (3, 10 ou 30 min);
- medição da RAM disponível antes/depois de cada encerramento solicitado;
- atualização do Projectivy a partir das releases oficiais (com conferência do SHA-256 publicado, quando disponível) e histórico local.

3. LIMITES DE SEGURANÇA E DO ANDROID
------------------------------------
A tela de processos não faz estimativas de memória. No Android 10/API 29 ou superior, o sistema devolve zero para a memória de processos de outros UIDs a aplicativos comuns. Por isso, no Fire OS 8/API 30 a listagem usa apenas o Uso de Apps (apps de usuário recentes) e não exibe PSS; a limpeza individual e em lote continua disponível para esses apps elegíveis. A RAM global e as medições do próprio Bridge continuam disponíveis.

No Fire OS 6/7, a leitura de PSS cobre apps de usuário em segundo plano e alguns apps Amazon opcionais conhecidos, observados com PSS real maior que zero. O Bridge confirma novamente as proteções e o PSS antes da ação. Apps protegidos pelo usuário e apps recentes dentro do tempo de preservação nunca entram no lote. O Bridge nunca encerra o launcher Amazon, System UI, serviços de controle remoto, Bluetooth, configurações, atualizações do Fire OS, Projectivy ou processos desconhecidos. Encerrar um processo não apaga dados e o Fire OS pode iniciá-lo novamente. A variação de RAM é uma medição posterior, não uma promessa de memória liberada.

A limpeza automática não bloqueia nem acompanha o redirecionamento HOME: ela é agendada com atraso, só age sob pressão real de memória, respeita cooldown e limite de apps por ciclo e preserva o último app usado, o Projectivy, os apps do sistema/Amazon, VPNs, teclados e serviços de acessibilidade. Não há parada forçada (force-stop), limpeza de cache global, root ou gravação em /system. O Guard continua dedicado ao redirecionamento HOME; o monitoramento ao vivo só funciona enquanto a tela Desempenho está aberta.

4. ATIVAÇÃO DO HOME E PERMISSÕES
--------------------------------
O aplicativo abre as páginas de Acessibilidade e Uso de Apps do Fire OS para que o usuário habilite o serviço adequado à versão. O sistema exige confirmação manual; um APK comum não pode conceder a própria permissão de Acessibilidade.

- API 25–27: o Keeper precisa de Uso de Apps para detectar o HOME. Em API 26/27 ele é iniciado como serviço em primeiro plano e cria seu próprio canal de notificação. Depois de conceder a permissão, volte ao Bridge; o Keeper inicia automaticamente. Após reinicialização ou atualização do Bridge, o BootReceiver tenta iniciá-lo novamente.
- API 28/30: o Guard continua independente de Uso de Apps para redirecionar HOME. No Fire OS 8/API 30 o Projectivy é aberto diretamente pelo serviço de acessibilidade; no Fire OS 7/API 28 o lançamento usa alarme do sistema e a otimização min_futurity=0 quando WRITE_SECURE_SETTINGS está concedida. Entretanto, Uso de Apps é necessário para identificar os apps recentes e realizar a limpeza automática/manual com as proteções de uso recente. O botão para abrir Uso de Apps está disponível também na API 28.
- Sem Uso de Apps, a limpeza automática permanece habilitada, mas aguarda a permissão e não encerra processos; a análise e a limpeza manual também ficam bloqueadas. Isso evita encerrar um aplicativo recente sem conseguir identificá-lo.
- A limpeza automática permanece ativada por padrão em instalações novas. Em atualizações, o estado que já estava salvo no aparelho é preservado; a atualização não força ativação nem desativação.

O Fire OS 7/API 28 usa um alarme enviado pelo sistema para escapar do atraso de 5 segundos aplicado a lançamentos comuns após HOME. Por padrão, o Android pode impor min_futurity a esse alarme. A 2.8.2 inclui ajuste automático somente nesse perfil quando a permissão de desenvolvimento WRITE_SECURE_SETTINGS é concedida uma única vez:

adb shell pm grant tv.dumbtv.home android.permission.WRITE_SECURE_SETTINGS

Depois abra o Bridge e use Configurações → Otimizar alarme HOME. O Guard preserva os outros parâmetros, guarda o valor original e o restaura quando o serviço é desligado. Sem a concessão, a cobertura escura continua ocultando a Amazon, mas o tempo do alarme depende do firmware.

Em firmwares que consomem HOME antes de qualquer aplicativo, o primeiro sinal disponível é a janela da Amazon. Nesses casos não é possível prometer zero milissegundos nem zero frame sem root/privilégio de sistema. A 2.8.2 cobre a tela no primeiro evento, não espera mais o antigo retry de 1 segundo e remove a cobertura quando o Projectivy aparece, com timeout de segurança para não travar a tela se o launcher falhar. Quando o firmware entrega KEYCODE_HOME ao serviço, a tecla é consumida e a Amazon não chega a abrir.

5. MATRIZ E VALIDAÇÃO
---------------------
- API 25-27 / Fire OS 6: Keeper; Usage Access obrigatório; em API 26/27 usa startForegroundService e canal de notificação; leitura de PSS e limpeza dependem da exposição do firmware.
- API 28 / Fire OS 7: Guard para HOME por alarme do sistema; min_futurity=0 quando WRITE_SECURE_SETTINGS é concedida; Usage Access habilitado separadamente para proteger apps recentes e permitir análise/limpeza segura; é a referência principal desta adaptação e o perfil usado no Fire TV Stick 3 AFTSSS / Fire OS 7.7.1.8.
- API 30 / Fire OS 8: Guard para HOME com lançamento direto; Usage Access necessário para listagem e limpeza individual/em lote; PSS individual indisponível por restrição do Android.

A base 2.8.1 teve compilação local contra Android API 25, conversão D8, alinhamento e verificação de assinatura com chave de teste. Na revisão 2.8.2, os testes puros de HOME/alarme passaram novamente com javac --release 8 e verificação de warnings; também foram conferidas as restrições de API e a restauração de ajustes órfãos. A compilação Android completa e a assinatura final da 2.8.2 ainda precisam ser executadas no Windows com a chave original. O APK de validação com chave de teste não deve ser instalado sobre a versão original. Ainda não houve teste físico em Fire OS 6/7/8; gere e teste o APK final antes de instalar.

CRÉDITOS
--------
O Guard e partes da estrutura Android são adaptados do projeto DumbTV, de humblemuzzu, licença MIT:
https://github.com/humblemuzzu/dumbtv

O aplicativo Projectivy Launcher não é redistribuído neste pacote. A atualização é obtida diretamente das releases oficiais:
https://github.com/spocky/miproja1/releases
