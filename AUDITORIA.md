# Recuperação da versão 4.0.0

A execução 12 do ProjectivyBridge parou na reconstrução de blocos. O pacote usa diretamente as fontes do ZIP 4.0.0. O SHA-256 do antigo TAR.XZ não serve para comparar o ZIP. Os outros arquivos servem apenas para análise histórica.

| Arquivo original | SHA-256 do ZIP | Início do SHA-256 do certificado declarado |
| --- | --- | --- |
| FireHomeBridge-PC-4.0.0.zip | 6746a2ffd393666f8fda0645177977a012b411d830cbb8bf014bc24d7f080cf6 | ff38e3f36cff… |
| ProjectivyBridge-2.8.1-completo.zip | 661ed7d398c389969d909fb742fb46bd43ea7c8370f8a8df8b55b23310bd506b | 097ff1faa0de… |
| ProjectivyBridge-2.8.2-revisado.zip | cd120ffa82d23fec4a6787bf4cc86546666ef66e4f64789895536145f3cf6779 | 097ff1faa0de… |
| ProjectivyBridge-PC-3.0.0.zip | ee960110a10b0ea5cbef35251d7425a3dffbbab8d364dc2bb843cd50591a027e | ff38e3f36cff… |
| ProjectivyBridge-PC-3.1.0.zip | 077bb3eda8fd7747b5e71aaa6c96cba2fb8734ae154bb2aa8b428e72966b46d1 | ff38e3f36cff… |
| ProjectivyBridge-PC-3.1.1.zip | dfa2b026b11a319cc44cb11dcfb0bafa5bd363269e32281eb00995f3e8491584 | ff38e3f36cff… |

A sequência dos códigos de versão é 26, 27, 30, 32, 33 e 43, da versão mais antiga à mais recente. Há duas referências de certificado. A da 4.0.0 coincide com a da 3.0.0, da 3.1.0 e da 3.1.1. Isso não comprova qual chave está nos segredos.

A origem declarada da 4.0.0 é a 3.2.7, ausente dos seis ZIPs. O manifesto, os testes e recursos XML foram preservados byte a byte em relação ao ZIP 4.0.0. O único ajuste Java corrige a referência indefinida PREFS em HomeLogcatWatcher para LEGACY_PREFS, usada pela tela de diagnóstico. O gerador ganhou um modo de compilação sem acesso à chave. O workflow separa a assinatura e verifica a identidade do APK e o certificado. O empacotamento usa CHANGELOG-4.0.0.txt. O utilitário de segredos exige destino explícito para evitar escrita no repositório errado.

As verificações locais cobrem CRC dos ZIPs, hashes, sintaxe XML e YAML, arquivos do instalador e correspondência entre testes e gerador. Compilação e execução dos testes ficam reservadas ao GitHub Actions. Este pacote de fontes não contém APK nem representa aprovação de uso no aparelho.
