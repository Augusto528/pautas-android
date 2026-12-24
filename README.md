# Pautas para Android

Editor de partituras para tablets Android com escrita à mão: você escreve com a caneta, o app reconhece e grava em notação digital.

## Compilar

Requisitos: JDK 17 ou mais novo e o Android SDK (o Android Studio instala os dois; funciona no Windows).

```
gradlew :core:test            # testes do núcleo musical, não precisa do Android SDK
gradlew :app:testDebugUnitTest      # fluxo pela interface, sem aparelho; telas em app/build/shots
gradlew :app:connectedDebugAndroidTest   # caneta, áudio, PDF e WAV num tablet ou emulador ligado ao adb
gradlew :app:assembleRelease  # gera app/build/outputs/apk/release/app-release.apk
```

O APK de distribuição usa sempre a mesma chave (`PAUTAS_KEYSTORE` e `PAUTAS_KEYSTORE_PASSWORD`), guardada fora do repositório: com outra chave o Android não atualiza por cima da versão instalada. Sem essas variáveis, vale a chave de depuração da máquina.

Cada pull request compila, roda os testes locais e repete o roteiro num emulador de tablet: aba **Actions** → execução mais recente → artefatos `pautas-debug`, `telas` e `tablet`.

## Como usar

- **Escrever:** caneta ligada (ícone de lápis), escreva na pauta e pare um instante. O que não foi entendido fica vermelho e pode ser reescrito ou limpo. Rabiscar por cima de um símbolo o apaga. Sem caneta, ligue "Escrever com o dedo" no menu.
- **Apagar:** a borracha tira um símbolo de cada vez, sem levar os vizinhos: clave, armadura, fórmula, barra, acidente, ponto, ligadura, dinâmica, articulação ou uma nota só do acorde. A haste leva a figura toda. A bandeirola só sai se a nota mais longa couber no compasso.
- **Navegar:** um dedo rola, dois dão zoom.
- **Editar:** toque numa nota para selecionar, dois toques para o compasso inteiro; no modo Selecionar, arraste para mudar a altura ou marcar uma área. O botão da caneta também seleciona.
- **Letra:** selecione a nota onde ela começa e toque em **Letra**. Espaço separa palavras, hífen separa sílabas, `_` prolonga e `*` pula uma nota.
- **Apoggiatura:** no modo Inserir notas, ligue a apoggiatura e toque na altura desejada, junto da nota. **Oitavas** sobe e desce notas ou põe a linha 8va/8vb, que muda o som e deixa as notas no lugar.
- **Som real:** no menu, com instrumentos transpositores. As alturas passam a ser as que soam; o MusicXML e o PDF de uma parte só continuam saindo nas alturas escritas.
- **Anotar à mão:** desenho livre em azul, preso ao compasso, que o reconhecimento ignora. A borracha tira um traço por vez.
- **Compasso:** toque num compasso e em "Compasso N" para clave, armadura, fórmula, repetições, andamento e inserir ou excluir.

## Visual

O tema parte do lápis de regente: azul para a marca e o que está ativo ou escolhido, vermelho só para o que vai sair ou pede atenção, sobre papel branco. Títulos em Besley, interface em Instrument Sans (`Theme.kt`). As miniaturas da biblioteca são a própria partitura, gravada na hora. A paleta do editor mostra figuras ao inserir, ações quando há notas escolhidas e uma orientação nos outros casos.

## Atualizações

O app procura a versão nova em [Releases](https://github.com/Augusto528/pautas-android/releases) quando a biblioteca abre, no máximo de hora em hora, e também ao tocar no número da versão. Para publicar: suba `versao` em `app/build.gradle.kts` e escreva as novidades em `NOTAS.md`. Com os segredos `PAUTAS_KEYSTORE_B64` e `PAUTAS_KEYSTORE_PASSWORD` cadastrados, o CI publica a versão sozinho quando os testes da `main` passam; sem eles, gere o APK com a chave de sempre e crie a versão `vX.Y.Z` com ele anexado. O repositório precisa continuar público para isso funcionar.

## Claves, armaduras e fórmulas no meio da partitura

A clave pode mudar em qualquer instante do compasso (`Bar.changes`) e vale para todas as vozes da pauta até a próxima. Tocar numa clave abre a tela dela: sinal, linha da nota de referência (1 a 5), oitava e lugar. As notas já escritas guardam o som e mudam de posição. Armadura e fórmula mudam no início de um compasso, à mão ou pelo botão **Compasso**. Tudo sai no PDF e no MusicXML; no MIDI saem armadura e fórmula, já que o formato não tem clave.

## Treinar com minha letra

Área separada, aberta pela biblioteca. A pessoa copia cada símbolo e alguns grupos (colcheias ligadas, acordes, pontos); as amostras ficam em `filesDir/letra/amostras.json` e só saem do tablet por **Exportar amostras**. **Ajustar o reconhecimento** treina no próprio aparelho a última camada da rede, puxada para os pesos de fábrica, e só adota o resultado se ele ler melhor amostras que ficaram fora do ajuste (validação em quatro partes). **Voltar ao original** desfaz.

Medido com 20 pessoas fora do treino, símbolos sozinhos passaram de 93,9% para 97,3% com três amostras de cada; com duas de cada, compassos inteiros de 89,1% para 90,1%; figuras juntas sem mudança relevante (81,0% e 80,5%). As amostras de grupos servem para conferir o ajuste e para tirar exemplos de cabeças de nota.

O formato exportado é o mesmo do app de iPad; `tools/recognizer/train.py` aceita uma pasta desses arquivos para um treino geral.

## O que ainda é provisório

- Escrita em tamanhos de 0,8 a 2,3 vezes o da pauta: semibreve, mínima e semínima sozinhas acertam de 93 a 99%; ponto de aumento dado com um toque, de 91 a 99%; ponto desenhado como bolinha grande, de 74 a 93%.
- Reconhecimento medido com escrita real de 20 pessoas fora do treino: 90,8% dos símbolos em compassos inteiros (a 0.2.0 fazia 91,7% na mesma medida). Pausa de semínima e fusas são os pontos fracos. Dinâmicas, acentos, fermatas e tercinas nunca foram medidos com escrita real.
- Figuras juntas (colcheias e semicolcheias ligadas, acordes, notas apertadas): 83% dos grupos certos por inteiro, contra 33% na 0.2.0. Os grupos foram montados com cabeças e hastes reais dessas pessoas e barras desenhadas por computador, porque o conjunto não traz grupos prontos. Colcheias soltas muito apertadas e escritas grandes são o ponto fraco (52%).
- Claves e armaduras no meio da partitura, com escrita real de 20 pessoas fora do treino: clave de sol 98%, de dó 93%, de fá 88%; armaduras de dois a quatro acidentes, 87 a 88%. Um acidente sozinho continua sendo acidente: armadura de um só se escolhe pela tela do compasso.
- Latência da caneta não medida num tablet de verdade.
- Letra, apoggiaturas e linhas de oitava entram pela paleta, não pela caneta. Linhas de duas oitavas (15ma) e pausas de vários compassos ainda não existem.
- Copiar e colar entre partituras exige que as duas estejam no mesmo modo de som real. Anotações à mão vão para a tela, o PDF e a impressão, mas não para o MusicXML.

## Organização

| Pasta | Conteúdo |
|---|---|
| `core/model` | Partitura estruturada (partes, pautas, compassos, vozes, eventos) e instrumentos |
| `core/edit` | Operações de edição puras; desfazer é uma pilha de partituras |
| `core/layout` | Gravação musical: transforma a partitura em páginas de primitivas de desenho |
| `core/recognition` | Escrita à mão: separação de traços, rede neural e interpretação pelo contexto |
| `core/playback` | Execução: repetições, dinâmicas, articulações, andamento |
| `core/io` | MusicXML (ler e escrever) e MIDI (ler e escrever) |
| `app` | Aplicativo Android (Jetpack Compose) |
| `tools/recognizer` | Treino da rede de reconhecimento (Python) |

## Reconhecimento da escrita

A rede foi treinada com o [HOMUS](https://github.com/apacha/OMR-Datasets), 15 mil símbolos escritos à mão por 100 músicos. O dataset não está neste repositório.
Dinâmicas, acentos, fermatas e o "3" de tercina não existem no HOMUS e foram treinados com desenhos sintéticos.
Para repetir a avaliação com os escritores separados do treino: `PAUTAS_HOMUS=<pasta HOMUS> gradlew :core:test --tests "*HomusEval*"`.

Veja [NOTICE.md](NOTICE.md) para licenças de terceiros.
