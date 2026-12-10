# ProjectivyBridge — 3.0.0-beta2

**Pré-lançamento experimental**

Esta substituição atualiza a base do repositório para a beta2. O APK é compilado pelo GitHub Actions em um runner Windows e publicado como **pré-release** somente se a compilação e a assinatura passarem nas verificações.

## O que entrou na beta2

- Watcher de HOME em processo separado, lendo eventos do ActivityManager por logcat.
- Parser compatível com cabeçalho threadtime com modificadores epoch e uid.
- Deduplicação/debounce centralizados e recuperação Amazon HOME confirmada sem bloquear o limitador.
- Ações de HOME coordenadas pelo Guard, mantendo o mecanismo de acessibilidade como fallback.
- ACTION_CLOSE_SYSTEM_DIALOGS disponível como sinal configurável; TYPE_WINDOWS_CHANGED permanece opt-in/diagnóstico.
- Limpeza automática de RAM continua ativada por padrão.

O pacote inclui os changelogs, os testes Java e o relatório de validação estática da beta2.

## Gerar localmente no Windows

1. Baixe ProjectivyBridge-3.0.0-beta2-BASE.tar.xz deste repositório e extraia-o para uma pasta.
2. Use uma keystore cujo certificado corresponda ao SHA-256 indicado no arquivo CERTIFICADO-REFERENCIA-SHA256.txt. O alias esperado é projectivybridge.
3. Execute GERAR-APK.bat ou .\GERAR-APK.ps1.
4. O APK e o SHA-256 são gravados na pasta SAIDA.

SHA-256 do pacote-fonte publicado:

**8e1c2bfa041b922850529291f209958dbe9ecfa1cf3b5d0f5e98d5e7e1a9ad19**

## Assinatura: atenção antes de instalar

O pacote beta2 recebido contém uma referência antiga, 097ff1…, associada ao APK 2.7.0. O repositório principal já havia sido configurado com outra identidade de assinatura:

**ff38e3f36cffa3498d47a8b881cb0b6cd725ac832cbcaa5f55dfb6b022d34d68**

O workflow remoto preserva a identidade configurada no repositório principal. Portanto, o build remoto exige que os segredos do GitHub contenham a keystore correspondente a ff38e3…. Já uma compilação local do pacote original usa a referência 097ff1… contida nele. Os dois caminhos podem produzir APKs com assinaturas diferentes. A chave privada e a senha não ficam armazenadas no repositório; qualquer divergência interrompe a geração.

**Ainda não foi comprovado qual dessas identidades corresponde ao APK atualmente instalado no Fire Stick.** Antes de instalar por cima, compare a impressão digital do APK instalado com a do APK que pretende instalar usando apksigner verify --print-certs. Se forem diferentes, o Android não aceitará a atualização por cima. Não desinstale a versão funcional para contornar esse erro.

## Permissão do watcher

Depois de instalar a beta, habilite a depuração ADB e conceda a permissão:

~~~bat
adb shell pm grant tv.dumbtv.home android.permission.READ_LOGS
~~~

Depois abra Projectivy Bridge e reinicie o mecanismo HOME. Se o Fire OS negar a permissão ou o logcat não puder ser lido, o Guard deve continuar usando o fallback de acessibilidade. Não desative a acessibilidade do Guard.

## Estado dos testes

Os testes Java puros do parser, do limitador, da política HOME e do alarme foram executados na validação estática da beta2. **A compilação integral no runner GitHub e os testes físicos nesta Fire TV ainda precisam passar.** Os resultados anteriores no AFTSSS/API 28 mostraram que o Fire OS não entrega KEYCODE_HOME ao Guard; o watcher tenta capturar o início da atividade Amazon mais cedo, mas não impede o firmware de iniciá-la. Portanto, esta beta não promete atraso zero nem ausência absoluta de qualquer frame Amazon.

Preserve o APK anterior e um meio de restauração até validar a compilação, a assinatura e o comportamento no aparelho.
