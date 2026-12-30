# Pautas para Android

Editor de partituras para tablets Android com escrita à mão: você escreve com a caneta, o app reconhece e grava em notação digital.

## Compilar

Requisitos: JDK 17 ou mais novo e o Android SDK (o Android Studio instala os dois; funciona no Windows).

```
gradlew :core:test            # testes do núcleo musical, não precisa do Android SDK
gradlew :app:testDebugUnitTest      # fluxo pela interface, sem aparelho; telas em app/build/shots
gradlew :app:connectedDebugAndroidTest   # caneta, áudio, PDF e WAV num tablet ou emulador ligado ao adb
PAUTAS_VOLTAS=300 gradlew :core:test --tests "*FuzzTest*"   # procura longa de defeitos com edições, rabiscos e arquivos sorteados
gradlew :app:assembleRelease  # gera app/build/outputs/apk/release/app-release.apk
```

O APK de distribuição usa sempre a mesma chave (`PAUTAS_KEYSTORE` e `PAUTAS_KEYSTORE_PASSWORD`), guardada fora do repositório: com outra chave o Android não atualiza por cima da versão instalada. Sem essas variáveis, vale a chave de depuração da máquina.

Cada pull request compila, roda os testes locais e repete o roteiro num emulador de tablet: aba **Actions** → execução mais recente → artefatos `pautas-debug`, `telas` e `tablet`.

## Como usar

- **Escrever:** caneta ligada (ícone de lápis), escreva na pauta e pare um instante. O que não foi entendido fica vermelho e pode ser reescrito ou limpo. Rabiscar por cima de um símbolo o apaga. Sem caneta, ligue "Escrever com o dedo" no menu.
- **Apagar:** a borracha tira um símbolo de cada vez, sem levar os vizinhos: clave, cifra, armadura, fórmula, barra, acidente, ponto, ligadura, dinâmica, articulação ou uma nota só do acorde. A haste leva a figura toda. A bandeirola só sai se a nota mais longa couber no compasso.
- **Navegar:** um dedo rola, dois dão zoom.
- **Editar:** toque numa nota para selecionar, dois toques para o compasso inteiro; no modo Selecionar, arraste para mudar a altura ou marcar uma área. O botão da caneta também seleciona.
- **Cifra:** escreva acima da pauta, com a caneta: letra de A a G, `#` ou `b`, sufixo (`m`, `7`, `m7`, `7M`, `6`, `9`, `4`, `5`, `11`, `13`, `°`, `+`…) e baixo depois de `/`. O sufixo pode vir depois, ao lado da letra. Toque numa cifra para corrigir ou mudar de lugar; **Texto**, **Cifra** abre a mesma tela para digitar e para copiar as cifras do compasso. Vai para o PDF, o MusicXML e a impressão, acompanha o som real e toca na reprodução com som de piano.
- **Mais compassos:** o **+** depois da última barra acrescenta quatro; segure para escolher 1, 4, 8 ou 16.
- **Letra:** selecione a nota onde ela começa e toque em **Texto**, **Letra da música**. Espaço separa palavras, hífen separa sílabas, `_` prolonga e `*` pula uma nota.
- **Apoggiatura:** no modo Inserir notas, ligue a apoggiatura e toque na altura desejada, junto da nota.
- **Expressão, Texto e Edição:** os três grupos da barra de baixo. Expressão tem articulações, dinâmica, ligaduras, garfos, trêmulo, quiálteras e as linhas 8va/8vb, que mudam o som e deixam as notas no lugar. Edição move, copia, recorta e cola. Colar num instrumento de outra afinação transpõe a escrita para o som continuar o mesmo.
- **Vozes:** até quatro por pauta, no botão **Voz**. As ímpares têm a haste para cima.
- **Modo de leitura:** só a folha na tela. Um toque vira para a frente, um toque na esquerda volta, e o pedal Bluetooth que age como teclado também vira. Um toque no alto traz os botões de tocar e sair.
- **Teclado:** setas, Ctrl+C, Ctrl+V, Ctrl+Z, espaço para tocar, 1 a 7 para as figuras. A lista completa está no menu, com um teclado ligado.
- **Som real:** no menu, com instrumentos transpositores. As alturas passam a ser as que soam; o MusicXML e o PDF de uma parte só continuam saindo nas alturas escritas.
- **Anotar à mão:** desenho livre em azul, vermelho ou marca-texto, preso ao compasso, que o reconhecimento ignora. A borracha tira um traço por vez.
- **Reconheci errado:** aparece depois de cada escrita, enquanto ela for a última mudança. Toque nos traços que saíram errados e diga o que eram: a leitura é trocada na hora, num só passo de desfazer, e o desenho vai para "Treinar com minha letra".
- **Compasso:** toque num compasso e em "Compasso N" para clave, armadura, fórmula, letra de ensaio, suingue, repetições, casas, segno, coda, Fine, D.C. e D.S., andamento e inserir ou excluir. Depois de um salto nada se repete e só a última casa toca.
- **Quantas cifras couberem:** não há limite por compasso. A ordem no papel manda; quando os tempos acabam, o tempo é dividido ao meio. Na tela da cifra, "Salvar e pôr outra neste compasso" segue para o próximo lugar livre.
- **Espaço para escrever:** até encher, o compasso guarda pelo menos 5 espaços de pauta e mais 3 por tempo que falta; completo, volta ao natural, e no PDF não sobra vão. Na tela do compasso, "Alargar o compasso" soma um quarto da largura por vez. A figura em cima da barra, ou ligada por barra de ligação a uma de dentro, fica no compasso que ainda não encheu.
- **Transpor a partitura:** no menu, de uma oitava abaixo a uma acima: notas, armaduras e cifras, menos a percussão.
- **Tocar:** o botão com a porcentagem abre o andamento, a contagem de um compasso, o som das cifras e a repetição da música ou do trecho. Com notas selecionadas, o botão de tocar da barra de baixo toca só do primeiro ao último compasso delas.
- **Compartilhar:** PDF da partitura, PDF com todas as partes, MusicXML, MIDI, áudio ou projeto direto para WhatsApp, e-mail e outros apps, ou salvo num arquivo.
- **Levar para outro aparelho:** na biblioteca, "Enviar ou copiar", "Levar tudo para outro aparelho" junta as partituras num `pautas-biblioteca.zip`, com um MusicXML por partitura. No outro aparelho, Android ou iPad, abra o arquivo com o Pautas ou use **Importar**.
- **Backup completo:** no mesmo lugar. Leva também volumes, anotações e versões; volta por **Importar**, no Pautas do Android.
- **Lixeira:** o que se exclui fica 30 dias nela.
- **Pasta no Google Drive, à mão:** "Enviar ou copiar", "Enviar partituras" manda as escolhidas, uma por arquivo `Título.musicxml`, pela lista de apps do Android; escolha o Drive e a pasta. Para pegar, **Importar** e marque quantos arquivos quiser. O seletor do Android mostra o Drive quando o app dele está instalado. Aqui é a pessoa quem marca os arquivos, também para conferir repetidas antes de enviar.
- **Repetidas** (`core/io/Shelf.kt`): "mesma música" compara o MusicXML regravado, sem o título; "mesmo título" ignora maiúsculas. Nada é pulado nem trocado sem confirmação. Substituir na biblioteca guarda a partitura anterior nas versões; substituir na pasta grava por cima do arquivo.

## Visual

O tema parte do lápis de regente: azul para a marca e o que está ativo ou escolhido, vermelho só para o que vai sair ou pede atenção, sobre papel branco. No tema escuro do Android escurecem as barras e o fundo; a folha continua branca. Títulos em Besley, interface em Instrument Sans (`Theme.kt`). As miniaturas da biblioteca são a própria partitura, gravada na hora. A barra do editor mantém figuras e acidentes no mesmo lugar e junta o resto em três grupos.

## Sincronizar pelo Google Drive

"Sincronizar com o Drive", na biblioteca, pede a conta do Google na primeira vez e depois roda sozinho quando a biblioteca abre (`core/io/Sync.kt`, `DriveSync.kt`). Usa a pasta "Pautas" da raiz do Drive, um `Título.musicxml` por partitura, com `pautasId` e `pautasPasta` nas propriedades do arquivo, o mesmo formato combinado para o app do iPad. A permissão (`drive.file`) só alcança arquivos criados pelo Pautas. Mudou de um lado, vale esse lado, e a versão anterior fica em **Versões**; mudou dos dois, ficam as duas. Excluir não se propaga. Volumes e anotações não vão no MusicXML e continuam em cada aparelho.

Para funcionar, uma vez só, em [console.cloud.google.com](https://console.cloud.google.com): criar um projeto, ativar a Google Drive API, preencher a tela de consentimento OAuth com o escopo `drive.file` e criar uma credencial OAuth do tipo Android com o pacote `app.pautas` e o SHA-1 da chave que assina o APK (`keytool -list -v -keystore ...`). Nada disso entra no código. O app do iPad precisa estar no mesmo projeto para enxergar os mesmos arquivos.

## Atualizações

O app procura a versão nova em [Releases](https://github.com/Augusto528/pautas-android/releases) quando a biblioteca abre, no máximo de hora em hora, e também ao tocar no número da versão. Para publicar: suba `versao` em `app/build.gradle.kts` e escreva as novidades em `NOTAS.md`. Com os segredos `PAUTAS_KEYSTORE_B64` e `PAUTAS_KEYSTORE_PASSWORD` cadastrados, o CI publica a versão sozinho quando os testes da `main` passam; sem eles, gere o APK com a chave de sempre e crie a versão `vX.Y.Z` com ele anexado. O repositório precisa continuar público para isso funcionar.

## Claves, armaduras e fórmulas no meio da partitura

A clave pode mudar em qualquer instante do compasso (`Bar.changes`) e vale para todas as vozes da pauta até a próxima. Tocar numa clave abre a tela dela: sinal, linha da nota de referência (1 a 5), oitava e lugar. As notas já escritas guardam o som e mudam de posição. Armadura e fórmula mudam no início de um compasso, à mão ou pelo botão **Compasso**. Tudo sai no PDF e no MusicXML; no MIDI saem armadura e fórmula, já que o formato não tem clave.

## Treinar com minha letra

Área separada, aberta pela biblioteca. A pessoa copia cada símbolo e alguns grupos (colcheias ligadas, acordes, pontos); as amostras ficam em `filesDir/letra/amostras.json` e só saem do tablet por **Exportar amostras**. **Ajustar o reconhecimento** treina no próprio aparelho a última camada da rede, puxada para os pesos de fábrica, e só adota o resultado se ele ler melhor amostras que ficaram fora do ajuste (validação em quatro partes). **Voltar ao original** desfaz.

Medido com 20 pessoas fora do treino, símbolos sozinhos passaram de 93,9% para 97,3% com três amostras de cada; com duas de cada, compassos inteiros de 89,1% para 90,1%; figuras juntas sem mudança relevante (81,0% e 80,5%). **Ler amostras de um arquivo** junta amostras exportadas antes, neste ou em outro aparelho, sem repetir. As correções feitas no editor entram na mesma lista; com oito cifras corrigidas ou mais, o ajuste alcança também a rede que lê as letras das cifras, com a mesma prova antes de adotar.

As amostras de grupos servem para conferir o ajuste e para tirar exemplos de cabeças de nota.

O formato exportado é o mesmo do app de iPad; `tools/recognizer/train.py` aceita uma pasta desses arquivos para um treino geral.

## O que ainda é provisório

- Letra miúda, com metade do tamanho da pauta: colcheias ligadas saem certas em 86% dos grupos (antes 71%) e notas apertadas em 87% (antes 36%). Acordes ligados são o ponto fraco: 69%. Abaixo de 0,35 do tamanho não é lida; aproxime com dois dedos.
- Escrita em tamanhos de 0,8 a 2,3 vezes o da pauta: semibreve, mínima e semínima sozinhas acertam de 93 a 99%; ponto de aumento dado com um toque, de 91 a 99%; ponto desenhado como bolinha grande, de 74 a 93%.
- Reconhecimento medido com escrita real de 20 pessoas fora do treino: 90,8% dos símbolos em compassos inteiros (a 0.2.0 fazia 91,7% na mesma medida). Pausa de semínima e fusas são os pontos fracos. Dinâmicas, acentos, fermatas e tercinas nunca foram medidos com escrita real.
- Figuras juntas (colcheias e semicolcheias ligadas, acordes, notas apertadas): 83% dos grupos certos por inteiro, contra 33% na 0.2.0. Os grupos foram montados com cabeças e hastes reais dessas pessoas e barras desenhadas por computador, porque o conjunto não traz grupos prontos. Colcheias soltas muito apertadas e escritas grandes são o ponto fraco (52%).
- Claves e armaduras no meio da partitura, com escrita real de 20 pessoas fora do treino: clave de sol 98%, de dó 93%, de fá 88%; armaduras de dois a quatro acidentes, 87 a 88%. Um acidente sozinho continua sendo acidente: armadura de um só se escolhe pela tela do compasso.
- Partituras com pautas demais para a folha encolhem por inteiro até o maior sistema caber; numa sinfônica completa, as pautas ficam pequenas na folha A4.
- Colar leva notas, ligaduras e garfos, mas não linhas de oitava nem cifras.
- Latência da caneta não medida num tablet de verdade.
- Letra, apoggiaturas e linhas de oitava entram pela paleta, não pela caneta. Linhas de duas oitavas (15ma) e pausas de vários compassos ainda não existem.
- Copiar e colar entre partituras exige que as duas estejam no mesmo modo de som real. Anotações à mão vão para a tela, o PDF e a impressão, mas não para o MusicXML, nem para outro aparelho.
- Não há sincronização automática: as partituras vão de um aparelho a outro por arquivo, e mudanças feitas nos dois lados não se juntam.
- As cifras saem no áudio, mas não no MIDI. Sem o 7 escrito, 9, 11 e 13 só acrescentam a nota ao acorde; `7+` é a sétima maior.
- Segno, coda, Fine e saltos entram pela tela do compasso, não pela caneta.
- Cifras: 92% saem inteiras certas (tônica 94%, letra sozinha 96%), medido em 2.000 cifras montadas com letras e acidentes reais de pessoas fora do treino, mas escritos em papel ou soltos, não como cifras num tablet. O erro mais comum é trocar 6 por b. Dos símbolos musicais escritos acima da pauta, 3,6% viram cifra, quase todos o C de compasso quaternário. Sufixos com parênteses, `sus`, `add` e `dim` só digitados. Copiar e colar notas não leva as cifras.

## Organização

| Pasta | Conteúdo |
|---|---|
| `core/model` | Partitura estruturada (partes, pautas, compassos, vozes, eventos) e instrumentos |
| `core/edit` | Operações de edição puras; desfazer é uma pilha de partituras |
| `core/layout` | Gravação musical: transforma a partitura em páginas de primitivas de desenho |
| `core/recognition` | Escrita à mão: separação de traços, rede neural e interpretação pelo contexto |
| `core/playback` | Execução: repetições, saltos, cifras, dinâmicas, articulações, andamento |
| `core/io` | MusicXML (ler e escrever) e MIDI (ler e escrever) |
| `app` | Aplicativo Android (Jetpack Compose) |
| `tools/recognizer` | Treino da rede de reconhecimento (Python) |

## Reconhecimento da escrita

A rede foi treinada com o [HOMUS](https://github.com/apacha/OMR-Datasets), 15 mil símbolos escritos à mão por 100 músicos. O dataset não está neste repositório.
Dinâmicas, acentos, fermatas e o "3" de tercina não existem no HOMUS e foram treinados com desenhos sintéticos.
As cifras têm uma rede própria (`train_chords.py`), treinada com letras e algarismos do NIST Special Database 19, afinados até virarem traços, e com os sustenidos e bemóis do HOMUS.
Para repetir a avaliação com os escritores separados do treino: `PAUTAS_HOMUS=<pasta HOMUS> gradlew :core:test --tests "*HomusEval*"`. Para as cifras, junte `PAUTAS_CIFRAS=<saida.bin.teste.json>`, gravado pelo treino.

Veja [NOTICE.md](NOTICE.md) para licenças de terceiros.
