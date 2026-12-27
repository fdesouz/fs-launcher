# FS Rádio (módulo `radio`)

App de rádio AM/FM para a central multimídia Android (Unisoc UIS8581A, Android 10 / API 29, firmware `hcn`).
Ele não fala com o chip do sintonizador: controla o serviço `FMPlugService` do rádio de fábrica
(`com.hcn.autoradio`, versão `V.1.0.2512171412`), que continua instalado e é quem toca o áudio.

É um módulo Gradle separado dentro do projeto do FS Launcher: gera um APK próprio (`com.fabio.fsradio`), instalado e
atualizado sem depender do launcher. A documentação do protocolo está em [`docs/PROTOCOLO.md`](docs/PROTOCOLO.md) e o
histórico das decisões em [`docs/CONTEXTO.md`](docs/CONTEXTO.md).

## O que a versão 0.1 faz

- Bandas FM1, FM2, FM3 e AM.
- Frequência grande na tela, indicador de estéreo e nome da estação (o salvo por você, ou o RDS se houver).
- Passo de 0,1 MHz e busca automática para os dois lados.
- Sintonia digitando a frequência.
- Estações salvas com nome, guardadas no próprio app (toque sintoniza; segurar renomeia ou remove).
- A conexão continua ativa quando a tela fecha, então o rádio segue tocando.

## Build

`./gradlew :radio:assembleRelease` (o workflow `.github/workflows/android-build.yml` gera os dois APKs, o do launcher e o do
rádio, em passos separados, com os mesmos segredos de assinatura). O APK sai em `radio/build/outputs/apk/release/radio-release.apk`.
