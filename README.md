# ProjectivyBridge — 3.0.0-beta2

**Pré-lançamento experimental**

Esta substituição atualiza a base do repositório para a beta2. O repositório contém o pacote-fonte compactado; o APK é compilado pelo GitHub Actions em um runner Windows e publicado como **pré-release** quando a compilação e a assinatura passam nas verificações.

## O que entrou na beta2

- Watcher de HOME em processo separado, lendo eventos do ActivityManager por \`logcat\`.
- Parser compatível com cabeçalho \`threadtime\` com modificadores \`epoch\` e \`uid\`.
- Deduplicação/debounce centralizados e recuperação Amazon HOME confirmada sem bloquear o limitador.
- Ações de HOME coordenadas pelo Guard, mantendo o mecanismo de acessibilidade como fallback.
- \`ACTION_CLOSE_SYSTEM_DIALOGS\` disponível como sinal configurável; \`TYPE_WINDOWS_CHANGED\` permanece opt-in/diagnóstico.
- Limpeza automática de RAM continua ativada por padrão.

O pacote também contém os changelogs, os testes Java e a validação estática usados nesta revisão.

## Gerar o APK no Windows

1. Baixe o arquivo \`ProjectivyBridge-3.0.0-beta2-BASE.tar.xz\` deste repositório e extraia-o para uma pasta.
2. Mantenha a keystore correspondente à impressão digital indicada em \`CERTIFICADO-REFERENCIA-SHA256.txt\`. O gerador procura \`projectivy-bridge.keystore\` com alias \`projectivybridge\` na pasta de trabalho ou nas localizações de dependências documentadas em \`LEIA-ME-3.0.0-beta2.txt\`.
3. Execute \`GERAR-APK.bat\` ou \`.\GERAR-APK.ps1\`. O gerador compila os testes Java antes de iniciar a compilação Android.
4. O APK e seu SHA-256 ficam em \`SAIDA\\\`.

O arquivo-fonte do repositório tem SHA-256:

\`8e1c2bfa041b922850529291f209958dbe9ecfa1cf3b5d0f5e98d5e7e1a9ad19\`

## Assinatura: atenção antes de instalar

O pacote beta2 recebido contém uma referência antiga, \`097ff1…\`, associada ao APK 2.7.0. O repositório principal, porém, já foi configurado com uma identidade de assinatura diferente, SHA-256 completo:

\`ff38e3f36cffa3498d47a8b881cb0b6cd725ac832cbcaa5f55dfb6b022d34d68\`

O workflow remoto preserva a referência já definida no repositório principal. Portanto, o build remoto exige que os segredos do GitHub contenham a keystore correspondente a \`ff38e3…\`. Já uma compilação local, feita após extrair o pacote original, usa a referência \`097ff1…\` contida nele. **Os dois caminhos podem produzir APKs com assinaturas diferentes.** A chave privada e a senha não são armazenadas no repositório; qualquer divergência interrompe a geração.

**Ainda não foi comprovado qual dessas duas identidades corresponde ao APK atualmente instalado no Fire Stick.** Antes de instalar por cima, compare a impressão digital do APK instalado com a do APK que pretende instalar usando \`apksigner verify --print-certs\`. Se forem diferentes, o Android não aceitará a atualização por cima. Não desinstale a versão funcional para contornar esse erro.

## Permissão do watcher

Depois de instalar a beta, habilite a depuração ADB e conceda a permissão:

\`\`\`bat
adb shell pm grant tv.dumbtv.home android.permission.READ_LOGS
\`\`\`

Depois abra Projectivy Bridge e reinicie o mecanismo HOME. Se o Fire OS negar a permissão ou o logcat não puder ser lido, o Guard deve continuar usando o fallback de acessibilidade. Não desative a acessibilidade do Guard.

## Estado dos testes

Os testes Java puros do parser, do limitador, da política HOME e do alarme foram executados na validação estática da beta2. **A compilação integral no runner GitHub e os testes físicos nesta Fire TV ainda precisam passar.** Os resultados anteriores no AFTSSS/API 28 mostraram que o Fire OS não entrega \`KEYCODE_HOME\` ao Guard; o watcher tenta capturar o início da atividade Amazon mais cedo, mas não impede o firmware de iniciá-la. Portanto, esta beta não promete atraso zero nem ausência absoluta de qualquer frame Amazon.

Preserve o APK anterior e um meio de restauração até validar a compilação, a assinatura e o comportamento no aparelho.
