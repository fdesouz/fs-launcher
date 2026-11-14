# Launcher para central multimídia (Unisoc / HCN, Android 10)

## Compilar (Android Studio)
1. File > Open e escolha esta pasta. Espere o Gradle sincronizar (precisa de internet na primeira vez).
2. Build > Build Bundle(s) / APK(s) > Build APK(s).
3. O APK sai em `app/build/outputs/apk/debug/app-debug.apk` (já vem assinado com a chave de debug, instala direto).

Pelo terminal: `./gradlew assembleDebug`

## Instalar na central (sem ADB)
Copie o APK para um pendrive, abra pelo gerenciador de arquivos da central e instale.
Aperte Home e, se a central perguntar, escolha "Launcher" e "Sempre".

## Usar
- Toque num atalho: abre o app. Segure: escolhe outro app.
- "Todos os apps": gaveta com tudo que está instalado.
- "Ajustes": launcher padrão, diagnóstico, restaurar atalhos.
- Segurar o relógio: diagnóstico (me mande a foto dessa tela).
- Segurar uma área vazia: abre as configurações do Android (saída de emergência).

## Voltar ao launcher original
Configurações do Android > Apps > Launcher > Desinstalar. Ou escolha o outro launcher em Home > "Sempre".

Atalhos de fábrica: Rádio com.hcn.autoradio, Música com.hcn.AutoMediaPlayer,
Equalizador com.hcn.autoeq, Configurações com.hcn.autosetting. Navegação e Telefone começam vazios.

## Sem Android Studio: compilar no GitHub
1. Crie um repositório novo no GitHub e envie todos os arquivos desta pasta.
2. Se a pasta `.github` não subir pelo navegador, crie o arquivo manualmente: Add file > Create new file, nome `.github/workflows/build.yml`, e cole o conteúdo do arquivo de mesmo nome.
3. Aba Actions > "Compilar APK" > espere ficar verde (uns 3 a 6 minutos).
4. Abra a execução, role até Artifacts e baixe `launcher-apk`. Dentro do zip está o `app-debug.apk`.

## Versão 0.2 (visual OEM)
- Home com cartões altos: Hora e tempo, GPS (velocidade, direção, altitude, endereço), Rádio e Música, mais uma barra de atalhos.
- Previsão do tempo pela internet (Open-Meteo, sem chave). Precisa de permissão de localização e de internet na central (Wi-Fi ou hotspot).
- Endereço: usa o serviço do Android se existir; senão consulta o OpenStreetMap.
- Arquivos que mudaram da 0.1: MainActivity.kt, Visuals.kt (novo), AndroidManifest.xml e app/build.gradle.kts.

## Versão 0.3
- Faixa de informações no topo: à esquerda tempo, temperatura e cidade; à direita velocidade e altitude.
- 5 cartões, todos editáveis (segure o dedo): Rádio, Música, Navegação, Telefone e Apps (gaveta).
- Qualquer cartão pode virar a gaveta de apps escolhendo "Todos os apps (gaveta)" na lista.
- Arquivos alterados desde a 0.2: MainActivity.kt e app/build.gradle.kts.
