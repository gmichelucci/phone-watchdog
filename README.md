# 👁️ Phone Watchdog (Android)

**Descubra quem mexeu no seu celular enquanto você estava fora — monitoramento em segundo plano com captura automática pela câmera frontal e relatório narrado.**

`Phone Watchdog` é a versão mobile nativa para Android do [`pc-watchdog`](https://github.com/gmichelucci/pc-watchdog). Basta tocar em **Iniciar**, apoiar o celular e minimizar ou apagar a tela: se alguém mexer no aparelho, acender/desbloquear a tela ou tocar/abrir outros apps, o app fotografa automaticamente pela câmera frontal e gera um relatório legível com tudo o que aconteceu.

## ✨ Principais recursos

- **Monitoramento real em segundo plano (`Foreground Service` + `Camera2` sob demanda)**: abre a câmera apenas no instante do disparo, ajusta a exposição automaticamente, salva a foto e fecha em seguida — evitando travamentos ou desconexão da câmera quando o app é minimizado.
- **Múltiplos gatilhos físicos e de tela**:
  - **Movimento físico** (acelerômetro linear com sensibilidade ajustada).
  - **Tela acesa e desbloqueio** (`ACTION_SCREEN_ON` / `ACTION_USER_PRESENT`).
  - **Toques, rolagem, digitação e abertura de outros apps** (via serviço de Acessibilidade ativável em 1 toque dentro do app — funciona mesmo com o celular parado na mesa!).
- **Relatório narrado estilo IA (100% offline)**: registra cada ação em linguagem natural colorida (protegendo campos de senha) e gera um **🧠 Resumo do monitoramento** automático ao clicar em **Encerrar**.
- **Tudo em uma única tela**: botões **▶ Iniciar** e **■ Encerrar**, atalhos de 1 toque (**Ativar Toques/Apps** e **Liberar 2º plano**), relatório ao vivo com **Limpar log**, prévia ampliável e galeria com **Limpar fotos**.
- **Privacidade 100% local**: nenhum log ou foto sai do seu dispositivo; sem conta, sem nuvem e sem APIs externas.

> **Nota sobre Android 12+**: por política nativa de privacidade do Android, o sistema exibe uma notificação fixa indicando o monitoramento ativo e o ponto verde de câmera no instante da captura.

## 📲 Como instalar e ativar 100% em segundo plano

1. Baixe **`phone-watchdog-v1.1.0.apk`** na aba [**Releases**](https://github.com/gmichelucci/phone-watchdog/releases/latest) e instale no Android.
2. Abra o **Phone Watchdog** e toque nos dois atalhos no topo:
   - **Liberar 2º plano** (remove restrição de bateria para o sistema não encerrar o serviço).
   - **Ativar Toques/Apps** → em *Apps instalados*, ative **Phone Watchdog (Toques e Apps)**. *(No Android 13/14/15, se aparecer "Configuração restrita", abra **Informações do app** → menu **⋮** no canto superior direito → **Permitir configurações restritas** e volte para ativar.)*
3. Toque em **▶ Iniciar**, aguarde a contagem e pode minimizar o app ou desligar a tela normalmente.

## 🛠️ Como compilar localmente

Requisitos: **JDK 17** e **Android SDK (API 35 / build-tools 34.0.0)**.

```bash
./gradlew test assembleDebug
```

O APK compilado será gerado em `app/build/outputs/apk/debug/app-debug.apk`.

## 📄 Licença

Distribuído sob a licença **MIT**. Veja [LICENSE](./LICENSE) para mais detalhes.
