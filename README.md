# Controle Philips Smart TV

Aplicativo Android leve (cerca de 40 KB) para **controlar pela Wi-Fi** e **enviar fotos, vídeos e músicas** para Smart TVs Philips antigas, da geração Net TV (anteriores às Android TV). Não precisa de root, de conta, de PC nem de mexer no firmware da TV.

**[⬇ Baixar o APK](../../releases/latest)** (Android 4.1 ou mais novo)

> *English: lightweight Android remote and DLNA sender for older, non-Android Philips Net TV sets (jointSPACE API v1, port 1925). The app's interface is in Portuguese.*

> **Versão inicial.** O app funcionou em um celular Android com uma Philips 47PFG5909/78. Outros celulares e modelos de TV ainda não foram testados: se algo falhar, [abra uma issue](../../issues).

## O que ele faz

**Controle remoto**
- Power (desliga), fonte, mudo, volume e canal
- Setas e OK, Home, Voltar, Opções e Info
- Números, legenda, Ambilight e teclas de reprodução
- Aviso quando a TV não responde

**Envio de mídia**
- Abre na TV fotos, vídeos e músicas que estão no celular
- Play, pausa, parar e barra de avanço
- Funciona pelo botão **Escolher** ou pelo **Compartilhar** da galeria
- Continua com a tela do celular apagada e se encerra quando a mídia termina
- Converte para JPEG fotos que a TV não abre, como HEIC e WebP (HEIC exige Android 9 ou mais novo)

**Conexão**
- Encontra a TV sozinho na rede e lembra dela; também aceita o IP digitado
- Sem anúncios, sem coleta de dados e sem bibliotecas externas

## Minha TV funciona?

Com a TV ligada, abra no navegador de um aparelho na mesma rede, trocando `IP-DA-TV` pelo IP dela:

```
http://IP-DA-TV:1925/1/system
```

| Resultado | O que significa |
|---|---|
| Aparece um texto com `nettvversion` | Deve funcionar |
| Não abre nada | Pode ser preciso ativar o jointSPACE: assistindo TV, digite `5646877223` no controle físico ([fonte](https://jointspace.sourceforge.net/download.html)) e tente de novo |
| Só funciona com `/6/` no lugar de `/1/`, ou na porta 1926 | TV mais nova, com outro protocolo: **não é compatível** |

| Modelo | Situação |
|---|---|
| 47PFG5909/78 (Net TV 4.4.1) | Testado: teclas, foto e vídeo |

Funcionou em outro modelo? Abra uma issue com o modelo para entrar na lista. Não publique números de série nem o texto completo da página acima.

## Como instalar e usar

1. Baixe o APK no celular, abra e permita a instalação de apps desconhecidos. O Play Protect pode avisar, porque o app não vem da Play Store.
2. Ligue a TV e deixe o celular **na mesma rede**, sem VPN e fora da rede de convidados.
3. Para enviar mídia, ative na TV, no menu de rede, o **Renderizador de mídia digital (DMR)**. O nome pode variar conforme o modelo.
4. Abra o app e espere ele achar a TV. Se não achar, toque em **IP** e digite o endereço.
5. Use a aba **Controle** para as teclas e a aba **Mídia** para enviar arquivos.

## Limites

- **Não liga a TV.** No modelo testado, ela sai da rede em standby e nenhum comando chega.
- **Formatos dependem da TV.** Quem decodifica é ela. O modelo testado informa aceitar MP4, MKV, AVI, WebM, MP3, JPEG e PNG, entre outros; confirmamos na prática MP4 (H.264 com AAC, 720p) e PNG.
- **H.265 (HEVC) e vídeos acima de Full HD** provavelmente não tocam. Muitos celulares gravam em H.265 por padrão; dá para mudar isso nas opções da câmera.
- **Não espelha a tela** e não abre Netflix, YouTube ou outros serviços na TV.

## Como funciona

```
Celular ── tecla (HTTP, porta 1925) ─────────────► TV
Celular ── "abra este endereço" (DLNA, 2870) ────► TV
Celular ◄── a TV busca o arquivo aos poucos ─────── TV
```

1. **Descoberta:** o app procura a TV por SSDP. Se ela não responder, testa a porta 1925 nos endereços da rede local.
2. **Teclas:** cada botão envia o nome da tecla à API jointSPACE, que já vem na TV.
3. **Mídia:** o celular abre um pequeno servidor HTTP e passa o endereço à TV. Ela busca só os trechos de que precisa, por isso o avanço funciona e o arquivo não é copiado inteiro antes.

| Arquivo | Função |
|---|---|
| [`Tv.java`](philips-app/src/br/tvphilips/Tv.java) | Descoberta, teclas e comandos DLNA |
| [`MediaServer.java`](philips-app/src/br/tvphilips/MediaServer.java) | Servidor que entrega o arquivo à TV |
| [`CastService.java`](philips-app/src/br/tvphilips/CastService.java) | Envio em segundo plano |
| [`MainActivity.java`](philips-app/src/br/tvphilips/MainActivity.java) | Telas |

## Privacidade e segurança

- O app só se comunica com a rede local. Nada é enviado para a internet.
- O servidor do celular existe apenas durante o envio, oferece **um único arquivo**, em um endereço aleatório, e só responde ao IP da TV.
- A API da TV **não tem senha nem criptografia**: qualquer aparelho na mesma rede pode controlá-la. É assim de fábrica. Use em redes de confiança e nunca exponha as portas da TV à internet.

## Versão para PC (opcional)

Precisa do [Python 3](https://www.python.org/downloads/).

- [`philips-remote.html`](philips-remote.html): controle remoto que abre direto no navegador; digite o IP da TV.
- [`philips-cast.py`](philips-cast.py): acrescenta o envio de mídia. No Windows, dê dois cliques em `philips-cast.cmd` e coloque os arquivos na pasta `midia`. Em outros sistemas:

```
python philips-cast.py PASTA-COM-MIDIA [IP-DA-TV]
```

> Ao contrário do app, a versão para PC deixa a pasta de mídia visível para **toda a rede local** enquanto está aberta. Use só em casa e feche ao terminar.

## Compilar o APK

O [`build.sh`](philips-app/build.sh) roda no Git Bash do Windows, sem Gradle nem Android Studio. Coloque em `C:\AndroidBuild` (ou na pasta indicada pela variável `ANDROID_BUILD`):

- `jdk17`: [JDK 17](https://adoptium.net/)
- `build-tools`: Android SDK Build-Tools 34
- `platform`: Android SDK Platform 34

Depois rode `bash philips-app/build.sh`. Na primeira vez, ele cria uma chave de assinatura própria. Guarde `chave.p12` e `chave.senha` e nunca os publique. Um APK assinado com a sua chave não instala por cima do oficial: desinstale o anterior antes.

## Licença

[MIT](LICENSE)

---

Projeto independente, sem vínculo com a Philips ou a TP Vision. As marcas pertencem aos seus donos.
