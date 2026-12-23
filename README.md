# Pautas para Android

Editor de partituras para tablets Android com escrita à mão: você escreve com a caneta, o app reconhece e grava em notação digital.

## Compilar

Requisitos: JDK 17 ou mais novo e o Android SDK (o Android Studio instala os dois; funciona no Windows).

```
gradlew :core:test            # testes do núcleo musical, não precisa do Android SDK
gradlew :app:assembleDebug    # gera app/build/outputs/apk/debug/app-debug.apk
```

Cada pull request também gera o APK: aba **Actions** → execução mais recente → artefato `pautas-debug`.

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
