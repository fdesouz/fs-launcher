# Protocolo do rádio de fábrica

App: `com.hcn.autoradio`, versão `V.1.0.2512171412` (`/system/app/AutoRadio/AutoRadio.apk`, targetSdk 28).
Serviço: `com.hcn.autoradio.service.FMPlugService`, exportado, sem permissão no manifesto, ação
`com.hcn.autoradio.FM_PLUG_SERVICE`. Interface Binder: `com.hcn.autoradio.IRadioServiceAPI`.
Callback: `com.hcn.autoradio.IRadioCallBack` (uma chamada, `onEvent(int, String)`, código 1).

Os códigos abaixo foram lidos das constantes `TRANSACTION_*` do APK e testados na central
(relatórios `FS-Launcher-RADIO-20261227-*.txt`). Outras versões do firmware podem renumerar as chamadas.

## Chamadas

| Código | Método | Retorno | Observação |
|---|---|---|---|
| 1 | registerRadioClientBinder(IBinder) | void | usado ao conectar |
| 2 | unRegisterRadioClientBinder() | void | |
| 3 | registerRadioCallback(IRadioCallBack) | void | nenhum evento chegou nos testes |
| 4 | unRegisterRadioCallback(IRadioCallBack) | void | |
| 5 | onBandEvent() | void | gira 0, 1, 2, 3, 0 |
| 6 | onASEvent() | void | não testado |
| 7 | onPSEvent() | void | não testado |
| 8 | onLocDxEvent() | void | não testado |
| 9 | onSeekDownEvent() | void | não confirmado; supõe-se que a busca suba |
| 10 | onSeekUpEvent() | void | a busca DESCE (confirmado) |
| 11 | onManualUpEvent() | void | passo DESCE 0,1 MHz (confirmado) |
| 12 | onManualDownEvent() | void | passo SOBE 0,1 MHz (confirmado) |
| 13 | onScanEvent() | void | não testado |
| 14 | gotoFreq(int kHz) | void | funciona, ex.: 90700 |
| 15 | gotoFreq2(String MHz) | void | funciona com `"101.3"`; `"88100"` foi ignorado |
| 16 | gotoFreqIndex(int) | void | `0` não mudou nada |
| 17 | favoriteCurrentFreq() | void | não alterou `currentFreqIsFavorite` |
| 18 | getCurrentBand() | int | 0 FM1, 1 FM2, 2 FM3, 3 AM1 |
| 19 | getCurrentFreq() | int | kHz (FM 97900 = 97,9 MHz; AM 520 = 520 kHz) |
| 20 | getCurrentFreqRdsPs() | String | veio vazio em todas as estações testadas |
| 21 | getFreqIsFavorite(int, int) | boolean | não testado |
| 22 | currentFreqIsFavorite() | boolean | |
| 23 | IsAS() | boolean | |
| 24 | IsPS() | boolean | |
| 25 | IsScan() | boolean | |
| 26 | IsSeek() | boolean | |
| 27 | IsStereo() | boolean | oscila logo após sintonizar |
| 28 | IsDxLocal() | boolean | |
| 29 | requestPlayAudio() | boolean | não testado no diagnóstico |
| 30 | requestAudioFocus() | void | |
| 31 | releaseAudioFocus() | void | |
| 32 | releasePlayAudio() | void | |

A interface só aceita chamadas com `writeInterfaceToken("com.hcn.autoradio.IRadioServiceAPI")`.

## Bandas e faixas

- FM1 = 0 (inicia em 97,9 MHz no teste), FM2 = 1 e FM3 = 2 (iniciam em 76,0 MHz), AM1 = 3 (inicia em 520 kHz).
- A faixa FM da central vai de 76,0 a 108,0 MHz; a busca dá a volta e leva cerca de 30 a 45 s para varrer tudo.
- Regiões no app original (`RadioData`): USA 0, Europe 1, Latin 2, OIRT 3, China 4, Japan 5, Australia 6, Latin2 7, Japan2 8, Japan3 9, Japan4 11.

## Outras constantes do APK

- `RadioAppManager`: BAND_FM_1 0, BAND_FM_2 1, BAND_FM_3 2, BAND_AM_1 3.
- `android.radio.RadioPlayer`: EVENT_STATE 1, SCAN_DONE 2, RDS_STATE 4, LIST_CHANGED 7, PS_DONE 8, PTY_TYPE 34, PS_MESSAGE 38, RT_MESSAGE 41; SEEK_ALL 1, SEEK_PLAY 2, SEEK_UP 3, SEEK_DOWN 4, PRESET_PLAY 5, RDS_SCAN 6.
- Chips reconhecidos pelo app: `mt6627`, `qn8035`, `si4754`, `si4755a`, `tea6851`; plataforma `uis8581`.
- O próprio app captura o áudio do rádio (AudioRecord, 44,1 kHz) e toca (AudioTrack), por isso o serviço precisa continuar vivo.

## Em aberto

- Direção real de `onSeekDownEvent` (9).
- Efeito de `requestPlayAudio` quando o app original não está aberto.
- Por que `favoriteCurrentFreq` não alterou o estado de favorito.
- Quais eventos o callback pode enviar (nenhum chegou durante bandas, buscas e sintonia).
- Nome da estação (RDS PS): sempre vazio nas estações testadas.
