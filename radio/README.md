# FS Rádio (módulo `radio/`)

App de rádio AM/FM para a central Android (Unisoc UIS8581A, Android 10 / API 29, firmware `hcn`), dentro do mesmo
projeto do FS Launcher mas como app separado (`com.fabio.fsradio`, APK próprio). Ele não fala com o chip do sintonizador:
controla o serviço `FMPlugService` do rádio de fábrica (`com.hcn.autoradio`, `V.1.0.2512171412`), que continua
instalado e é quem toca o áudio.

Protocolo do rádio: [`docs/PROTOCOLO.md`](docs/PROTOCOLO.md). Histórico das decisões: [`docs/CONTEXTO.md`](docs/CONTEXTO.md).

## Versão 0.1

- Bandas FM1, FM2, FM3 e AM; frequência grande, estéreo e nome da estação (salvo pelo usuário ou RDS).
- Passo de 0,1 MHz, busca para os dois lados e sintonia digitando a frequência.
- Estações salvas com nome, guardadas no app.
- A conexão continua ativa quando a tela fecha.

## Build

`./gradlew :radio:assembleRelease` (o workflow `android-build.yml` gera o launcher e o rádio em passos separados, com os
mesmos segredos de assinatura). O APK sai em `radio/build/outputs/apk/release/radio-release.apk`.
