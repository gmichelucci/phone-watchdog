# 👁️ Phone Watchdog (Android)

**Proteção anti-intrusão para Android — descubra quem pegou seu celular, errou sua senha ou abriu seus aplicativos enquanto você estava fora.**

`Phone Watchdog` é a versão mobile nativa para Android do [`pc-watchdog`](https://github.com/gmichelucci/pc-watchdog), construída com APIs oficiais compatíveis com a **Google Play Store** (sem `AccessibilityService`), captura sob demanda pela câmera frontal e relatório narrado estilo IA 100% offline.

## ✨ Principais recursos

- **Detecção de senha/PIN incorreta (`DeviceAdmin`)**: dispara alerta `🚨` e fotografa automaticamente pela câmera frontal sempre que alguém errar a senha ou padrão na tela de bloqueio (sem solicitar permissões destrutivas).
- **Histórico de aplicativos abertos (`UsageStatsManager`)**: registra quais apps foram abertos (*WhatsApp*, *Instagram*, *Galeria*, *Chrome* etc.) mesmo com o celular parado na mesa, disparando fotos no intervalo configurado.
- **Monitoramento em segundo plano (`Foreground Service` + `Camera2` sob demanda)**: reage a **movimento físico** (acelerômetro), **tela acesa** e **desbloqueio**, abrindo a câmera apenas no instante do disparo para economizar bateria e evitar travamentos.
- **Relatório narrado estilo IA (100% offline)**: gera narrativa colorida em tempo real e um **🧠 Resumo do monitoramento** automático ao clicar em **Encerrar**.
- **Tudo em uma única tela**: botões **▶ Iniciar** / **■ Encerrar**, assistente automático de permissões, prévia ampliável + galeria interna e botões **Limpar log** e **Limpar fotos**.
- **Privacidade 100% local**: nenhum dado ou foto sai do seu aparelho.

> **Nota sobre Android 12+**: por regra de privacidade do Android, o sistema exibe uma notificação fixa enquanto a proteção está ativa e o ponto verde de câmera no instante em que a foto é capturada.

## 📲 Como instalar no celular (download direto)

1. Baixe **`phone-watchdog-v2.0.0-release.apk`** diretamente pelo celular na aba [**Releases**](https://github.com/gmichelucci/phone-watchdog/releases/latest).
2. Abra o arquivo baixado para instalar *(se o Android avisar sobre desenvolvedor não verificado fora da Play Store, toque em **Mais detalhes → Instalar assim mesmo**; caso já tenha uma versão `debug` antiga instalada, desinstale-a antes por causa da nova assinatura Release)*.
3. Abra o **Phone Watchdog**: o próprio app conduz você pelas permissões de **Câmera**, **Notificações**, **Senha errada**, **Apps abertos** e **2º plano**, e volta a pedir se alguma for desativada depois.

> ### ⚠️ Android 13/14/15 — "Controlada pelas configurações restritas" em *Acessar dados de uso*
> Como o APK é instalado fora da Play Store, o Android bloqueia inicialmente a chave de **Acessar dados de uso**. Para liberar em 10 segundos:
> 1. Segure o ícone do **Phone Watchdog** na tela inicial e toque em **`i`** (*Informações do app*) — ou vá em **Configurações → Aplicativos → Phone Watchdog**.
> 2. Toque nos **3 pontinhos (`⋮`)** no canto superior direito.
> 3. Selecione **"Permitir configurações restritas"** e confirme com sua digital/PIN.
> 4. Volte ao **Phone Watchdog**, toque em **`Apps abertos`** e ative **"Autorizar permissão"**.

## 🛠️ Como compilar localmente

Requisitos: **JDK 17** e **Android SDK (API 35 / build-tools 34.0.0)**.

```bash
./gradlew test assembleRelease bundleRelease
```

Para assinar builds Release localmente, crie `keystore.properties` na raiz (ignorado pelo `.gitignore`) com `storeFile`, `storePassword`, `keyAlias` e `keyPassword`.

## 📄 Licença

Distribuído sob a licença **MIT**. Veja [LICENSE](./LICENSE) para mais detalhes.
