# FS-Launcher

Launcher Android personalizada para central multimídia, com visual voltado ao uso no carro.

## Recursos

- Home com relógio, clima, velocidade, mídia e Bluetooth.
- Cartões e dock personalizáveis.
- Alertas de radares por base local iGO/MapaRadar.
- Limite de via automático pelo último radar ou manual.
- Velocímetro com plaquinha de limite.
- Controle de brilho com ajuste rápido.
- Registro de viagem por GPS.
- Backup e restauração de configurações.

## Estrutura prevista

```text
app/src/main/java/com/fabio/carlauncher/
app/src/main/res/
```

## Compilação

Abra o projeto no Android Studio, execute **Build > Clean Project**, depois **Build > Make Project** e gere o APK.

## Observação

Os alertas de radar utilizam uma base local importada pelo usuário. Eles não detectam fiscalização móvel em tempo real.
