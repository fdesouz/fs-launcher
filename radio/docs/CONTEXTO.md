# Contexto do projeto

## Origem

O FS Rádio nasceu de uma conversa sobre o FS Launcher (branch `feature/backup-drive`). O objetivo é ter um app de rádio
melhor que o original da central, separado do launcher (APK e pacote próprios) para poder ser alterado sempre que
necessário. Ele mora no mesmo repositório, no módulo `radio/`, para usar os mesmos segredos de assinatura. Um
repositório `fdesouz/fs-radio` chegou a ser criado, mas ficou sem uso (o código está aqui).

## Aparelho

- Central Unisoc UIS8581A, Android 10 (API 29); `Build.VERSION.RELEASE` informa "13" mas o SDK é 29, então o código usa sempre a API.
- App de rádio de fábrica: `com.hcn.autoradio` `V.1.0.2512171412`. App de música: `com.hcn.AutoMediaPlayer` `1.3.20251124-uis8581`.
- Aparelho de teste secundário: Samsung S23 (não tem o rádio de fábrica).

## Decisões

1. App separado, em módulo próprio do mesmo projeto, em vez de uma página dentro do launcher.
2. Não substitui o serviço de fábrica: controla o `FMPlugService` pela interface Binder, sem AIDL (códigos em `PROTOCOLO.md`).
3. A tela consulta o rádio a cada 500 ms, porque o callback não enviou nenhum evento nos testes.
4. As estações salvas ficam no app, porque `favoriteCurrentFreq` não alterou o estado de favorito do serviço.
5. A conexão usa o contexto do aplicativo para o rádio continuar tocando com a tela fechada.
6. O workflow constrói launcher e rádio em passos independentes: se um falha, o outro ainda gera o APK.

## Próximos passos

- Compilar e testar a v0.1 na central.
- Confirmar a direção de `onSeekDownEvent` e o comportamento de `requestPlayAudio`.
- Sessão de mídia e botões do volante.
- Card do rádio no FS Launcher mostrando a estação atual (o launcher já tem o menu de diagnóstico do rádio).
- Ler `LocalService` e `MusicProvider` do app de música para um player próprio, se fizer sentido.
