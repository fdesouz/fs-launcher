# FS Rádio (módulo `radio/`)

App de rádio AM/FM para a central multimídia Android (Unisoc UIS8581A, Android 10 / API 29, firmware `hcn`).
Ele não fala com o chip do sintonizador: controla o serviço `FMPlugService` do rádio de fábrica
(`com.hcn.autoradio`, versão `V.1.0.2512171412`), que continua instalado e é quem toca o áudio.

É um app separado do launcher (`com.fabio.fsradio`, APK próprio), mas vive no mesmo repositório como segundo módulo
Gradle. A documentação do protocolo está em [`docs/PROTOCOLO.md`](docs/PROTOCOLO.md) e as decisões em
[`docs/CONTEXTO.md`](docs/CONTEXTO.md).

## O que a versão 0.1 faz

- Bandas FM1, FM2, FM3 e AM.
- Frequência grande na tela, indicador de estéreo e nome da estação (o salvo por você, ou o RDS se houver).
- Passo de 0,1 MHz e busca automática para os dois lados.
- Sintonia digitando a frequência.
- Estações salvas com nome, guardadas no próprio app (toque sintoniza; segurar renomeia ou remove).
- A conexão continua ativa quando a tela fecha, então o rádio segue tocando.

## Build

`./gradlew :radio:assembleRelease` gera `radio/build/outputs/apk/release/radio-release.apk`. O workflow
`.github/workflows/android-build.yml` constrói o launcher e o rádio em passos separados e publica um artefato para cada
(`fs-launcher-release` e `fs-radio-release`), usando os mesmos segredos de assinatura.
