# Validação física do Fire Home Bridge 4.0.0

Fire TV Stick de 3ª geração · Fire OS 7.7.1.8 · API 28

Registre data, firmware, commit, SHA-256 do APK e versão do Projectivy. Todos os itens começam pendentes.

- [ ] Confirme a execução aprovada do GitHub Actions e a assinatura do APK. Preserve o app antigo durante todo o ensaio.
- [ ] Registre o valor atual de `adb shell settings get global alarm_manager_constants`. Com o Guard antigo ativo, esse valor pode já estar alterado. Desative apenas o Guard antigo em Acessibilidade e leia novamente. Se a restauração for incerta ou persistir min_futurity=0 sem origem conhecida, pare. Nunca escreva um valor presumido.
- [ ] Confira a instalação paralela do pacote com.firehome.manager, a abertura e as concessões READ_LOGS e WRITE_SECURE_SETTINGS. Preserve os demais serviços de Acessibilidade. Habilite o novo Guard somente após a verificação anterior.
- [ ] Instale ou atualize o Projectivy, selecione-o como destino e confirme a abertura manual. Verifique também a opção de retorno se o destino estiver indisponível.
- [ ] Teste HOME a partir de aplicativos diferentes, após repouso e em toques consecutivos. Registre latência, falhas e aberturas duplicadas. Para avaliar flashes, reveja uma captura HDMI quadro a quadro.
- [ ] Verifique se a limpeza seletiva preserva o launcher, áudio, Bluetooth, VPN, sincronização e serviços essenciais em uso.
- [ ] Reinicie o aparelho e confira permissões, Guard e HOME. Desative o novo Guard e verifique a restauração condicional do valor anterior sem sobrescrever mudanças externas.
- [ ] Registre as evidências e aprove explicitamente antes de publicar uma versão estável. Para voltar ao app antigo, desligue o novo Guard, confira a restauração e só depois reative o anterior.
