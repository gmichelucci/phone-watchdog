# 👁️ Phone Watchdog (Android)

**Descubra quem mexeu no seu celular enquanto você estava fora — monitoramento em segundo plano com captura automática pela câmera frontal e relatório narrado.**

`Phone Watchdog` é a versão mobile nativa para Android do [`pc-watchdog`](https://github.com/gmichelucci/pc-watchdog). Basta tocar em **Iniciar**, apoiar o celular e se afastar: se alguém pegar o aparelho, acender a tela ou desbloqueá-lo, o app fotografa automaticamente pela câmera frontal e gera um relatório legível com tudo o que aconteceu.

## ✨ Principais recursos

- **Monitoramento real em segundo plano (`Foreground Service`)**: continua ativo mesmo com o app minimizado e a tela desligada, usando `WakeLock` seguro e `CameraX`.
- **Detecção física inteligente**: reage a **movimento físico do aparelho** (acelerômetro linear com filtro anti-ruído), **tela acesa** (`ACTION_SCREEN_ON`) e **desbloqueio** (`ACTION_USER_PRESENT`).
- **Relatório narrado estilo IA (100% offline)**: registra cada evento em linguagem natural colorida e gera um **Resumo do Monitoramento** automático ao clicar em **Encerrar**.
- **Tudo em uma única tela**: botões **▶ Iniciar** e **■ Encerrar**, ajuste de **Espera (s)** e **Foto a cada (s)**, relatório ao vivo com **Limpar log**, prévia ampliável e galeria de fotos capturadas com **Limpar fotos**.
- **Privacidade 100% local**: nenhum log ou foto sai do seu dispositivo; sem conta, sem nuvem e sem APIs externas.

> **Nota sobre Android 12+**: por política nativa de privacidade do Android, o sistema exibe uma notificação fixa indicando o monitoramento ativo e o ponto verde de câmera no instante da captura.

## 📲 Como instalar no celular

1. Baixe o arquivo **`phone-watchdog-v1.0.0.apk`** na aba [**Releases**](https://github.com/gmichelucci/phone-watchdog/releases/latest).
2. Abra o `.apk` no seu Android (permita *"Instalar apps desconhecidos"* se solicitado).
3. Abra o **Phone Watchdog**, conceda permissão de **Câmera** (e **Notificações** no Android 13+) e toque em **▶ Iniciar**.

## 🛠️ Como compilar localmente

Requisitos: **JDK 17** e **Android SDK (API 35 / build-tools 34.0.0)**.

```bash
./gradlew test assembleDebug
```

O APK compilado será gerado em `app/build/outputs/apk/debug/app-debug.apk`.

## 📄 Licença

Distribuído sob a licença **MIT**. Veja [LICENSE](./LICENSE) para mais detalhes.
