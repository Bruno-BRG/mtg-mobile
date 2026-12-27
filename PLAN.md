# ManaForge Mobile: plano até o MVP

Objetivo: um APK Android que a pessoa instala e joga. Com internet, ela entra nas mesas do servidor (multiplayer e bots do servidor). Sem internet, ela joga contra os bots do Forge rodando no próprio aparelho. As imagens das cartas vêm direto do Scryfall, baixadas pelo app com barra de progresso. Decks, partidas, catálogo, regras e o próprio app se atualizam quando há conexão.

Este repositório não copia o código do ManaForge. Ele lê o repositório irmão `../mtg` (motor, Forge e front-end) num commit fixado e guarda aqui só o que é do celular. Veja `docs/ARCHITECTURE.md`.

Legenda: `[x]` feito e testado · `[~]` parcial · `[ ]` a fazer. Cada fase termina com um critério de pronto que dá para verificar.

---

## Decisões já tomadas

| Tema | Decisão | Por quê |
|---|---|---|
| Plataforma | Android primeiro, distribuição por APK (sideload) | O Forge é Java e roda no ART. iOS não roda JVM. A Play Store tende a recusar por causa de propriedade intelectual. |
| Interface | O mesmo React do `mtg`, servido de dentro do app numa WebView | Uma interface só para manter. A mesa já é responsiva e pensada para paisagem. |
| Motor offline | O `engine/` do `mtg` compilado para Android, com um patch pequeno e explícito (`patches/`) | Mesmo motor, mesmas regras e mesmo replay. Nada de regras no TypeScript. |
| Servidor local | Um HTTP mínimo dentro do app (`127.0.0.1`) que fala o mesmo contrato de `docs/API.md` | A interface não sabe se está online ou offline. Só muda quem responde `/api`. |
| Online | O servidor local repassa `/api` ao servidor remoto (proxy com o seu próprio cookie jar) | Mesma origem para a WebView, então cookies, SSE e CSRF funcionam sem CORS. |
| Imagens | Baixadas direto do Scryfall pelo aparelho, nunca hospedadas por nós | Evita redistribuir imagens da Wizards. Respeita os limites do Scryfall (máx. ~10 req/s, User-Agent próprio). |
| Dados no aparelho | SQLite (catálogo, decks, mesas, journal) e arquivos (imagens, recursos do Forge) | O journal precisa ser durável antes de cada escolha avançar o jogo. |
| Regras do Forge | `res/` empacotado, com as cartas dentro de `cardsfolder.zip` (o Forge lê o zip nativamente) | Extrair ~3 mil arquivos em vez de 37 mil na primeira abertura. |
| Atualizações | Três canais: conteúdo (catálogo, regras), interface (bundle web) e app (APK novo) | Cada um muda num ritmo diferente, e só o código Java exige reinstalar. |
| Licença | Código aberto, GPL-3.0, como o Forge | Distribuir o Forge obriga a oferecer o fonte. |

---

## Fase 0. Repositório e ferramentas

- [x] Repositório `mtg-mobile` criado ao lado do `mtg`, com `git init`
- [x] Android SDK (cmdline-tools, platform 36, build-tools, emulador, imagem x86_64 API 35) instalado em `%LOCALAPPDATA%\Android\Sdk`
- [x] Gradle wrapper, build multi-módulo (`engine-port`, `core`, `app`)
- [x] `mtg.dir` e o commit fixado do `mtg` configuráveis em `gradle.properties`
- [x] `README.md`, `docs/ARCHITECTURE.md`, `docs/PERFORMANCE.md`
- [ ] Remoto no GitHub e CI (build do APK, testes JVM) — quando o repositório for publicado

**Pronto quando:** `gradlew build` compila tudo do zero numa máquina com o `mtg` ao lado.

## Fase 1. Motor do ManaForge no Android (prova de viabilidade)

O motor do `mtg` usa APIs do Java 21 que o Android não tem: threads virtuais, `Thread.ofPlatform`, `System.Logger`, `Stream.toList` e `List.getFirst` (essas duas só existem a partir do Android 14/15).

- [x] `engine-port`: copia os fontes de `../mtg/engine` e aplica `patches/engine-android.patch`, que falha alto se o `mtg` mudar as linhas tocadas
- [x] Patch: threads de plataforma no lugar das virtuais, logger simples, `collect(toList())`, `get(0)`
- [x] `MobileEngines`: fábrica pública que monta `ForgeRuntime`, `DeckResolver` e `ForgeMatchEngine` sem Spring
- [x] Empacotamento do `res` do Forge: `forge-res.zip` com `cardsfolder.zip` dentro
- [x] Benchmark JVM (`core`, `Bench`): carga do Forge, partidas bot contra bot, tempo por decisão, memória
- [x] App Android mínimo que extrai os recursos, carrega o Forge e roda o benchmark
- [x] Benchmark medido no emulador (veja `docs/PERFORMANCE.md`)
- [ ] Benchmark num aparelho físico intermediário (ex.: Snapdragon 7-series, 6 a 8 GB)
- [ ] Levar o patch para o `mtg` (motor seguro para Android lá mesmo) e apagar `patches/`

**Pronto quando:** uma partida bot contra bot completa roda no emulador, com os números em `docs/PERFORMANCE.md`.

## Fase 2. Servidor local e a interface dentro do app

- [x] `LocalServer` (NanoHTTPD) em `127.0.0.1`, porta aleatória, serve o SPA e `/api`
- [x] Rotas offline mínimas para jogar:
  - [x] `GET /api/auth/me` (perfil local)
  - [x] `GET /api/health`
  - [x] `GET /api/decks`, `GET /api/decks/{id}` (decks locais)
  - [x] `GET /api/cards/{id}` e `GET /api/cards/{id}/image` (catálogo e cache local)
  - [x] `GET /api/tables`, `POST /api/tables`, `GET /api/tables/{code}`
  - [x] `PUT /api/tables/{code}/seats/{seat}/deck`, `POST /api/tables/{code}/seats/{seat}/bot`
  - [x] `POST /api/tables/{code}/start`
  - [x] `GET /api/tables/{code}/match`, `POST .../choices`, `GET .../options`, `POST .../concede`, `GET .../stream` (SSE)
  - [ ] `GET /api/tables/stream` (SSE do lobby; hoje o lobby recarrega ao voltar)
  - [x] `GET /api/matches`, `GET /api/matches/{id}`, `.../export`, `.../replay` e `.../replay/steps` (histórico e replay locais)
  - [x] `GET /api/cards/translations`, `.../translations/names` e `lang` na busca e na imagem (cartas em português offline)
  - [x] Tutorial (`POST /api/tutorial`) e `/api/drafts...`: draft e selado contra bots, com o mesmo `DraftPod` do servidor (`OfflineDrafts`). Draft com amigos só online.
  - [ ] Edição de decks offline (`POST/PATCH/DELETE /api/decks...`) com a mesma checagem de formato do servidor (`EngineCatalog.formatReport`)
- [x] Journal em SQLite (`SqliteMatchJournal`), durável antes de cada escolha avançar
- [x] Recuperação: fechar o app no meio da partida e reabrir retoma pelo journal
- [x] Testes JVM do servidor local: escolha velha (409), opção não oferecida (422), assento alheio (403), visão sem cartas ocultas, replay do journal
- [x] Build do SPA do `mtg` empacotado no APK (`app/src/main/assets/web`)
- [x] WebView em tela cheia, paisagem, sem barra de navegação, com voltar do Android
- [ ] Rotas que dependem do servidor (assistente de deck, tuner, preços, brawl) respondem `503` com mensagem "precisa de conexão", e a interface mostra isso

**Pronto quando:** sem rede, o app abre, cria uma mesa com um bot, escolhe decks, joga uma partida inteira e sobrevive a fechar e reabrir.

## Fase 3. Imagens do Scryfall

- [x] `ImageCache`: arquivo por `scryfall_id` e tamanho (`normal`, `art_crop`) em `files/images`
- [x] `GET /api/cards/{id}/image`: cache local; se faltar e houver rede, baixa do Scryfall, grava e responde
- [x] `ImageDownloader`: fila com no máximo ~8 req/s, retomável, com `User-Agent` próprio e `Accept`
- [x] `GET /api/mobile/images/missing?scope=decks|all` e `POST /api/mobile/images/download` e `GET /api/mobile/images/progress`
- [x] Tela "Imagens" com o que falta (cartas, MB estimados), botão Baixar, barra de progresso, Pausar
- [x] Aviso na primeira abertura: "Faltam imagens de N cartas dos seus decks. Baixar agora?"
- [ ] Download só no Wi-Fi (opção, ligada por padrão)
- [ ] Limite de espaço e limpeza de imagens de cartas fora dos decks
- [ ] Download em segundo plano com `WorkManager` (continua com o app fechado, notificação de progresso)

**Pronto quando:** de um aparelho sem imagens, a pessoa baixa as imagens dos decks com a barra andando, e a mesa mostra as cartas offline.

## Fase 4. Sincronização com o servidor

Endpoints novos no `mtg` (backend), todos sob `/api/mobile`, com o usuário autenticado:

- [x] `GET /api/mobile/manifest`: o APK mais novo (versão, endereço, SHA-256, versão mínima, notas), lido do último release do GitHub deste repositório, e onde o catálogo está
- [ ] Manifest com versões das regras do Forge e do bundle web (hoje vêm junto com o APK)
- [x] `GET /api/mobile/catalog?after=<id>`: as impressões novas do catálogo, em páginas, a partir do último id que o celular leu
- [ ] `GET /api/mobile/decks?since=<cursor>` e `POST /api/mobile/decks/sync`: decks com `updated_at` e `version`
- [ ] `POST /api/mobile/matches`: sobe o resumo e o log das partidas offline terminadas (só registro, sem ranking)
- [ ] `GET /api/mobile/forge-res/<versão>.zip` e `GET /api/mobile/web/<versão>.zip` e `GET /api/mobile/apk/<versão>.apk`

No app:

- [x] `ConnectivityWatcher`: detecta rede e servidor alcançável (`GET /api/health`)
- [x] O modo segue a conexão sozinho: o callback de rede do Android, uma checagem a cada 15 s e qualquer pedido ao servidor que não conecta passam para offline na hora; a volta passa para online. Mesa criada no aparelho continua no aparelho nos dois modos.
- [x] Sincroniza ao abrir, ao voltar a conexão, ao entrar ou sair da conta (cookie mudou) e a cada 10 min, para os decks já estarem no aparelho quando a rede cair
- [x] Decks da comunidade (`GET /api/decks?scope=public`) copiados para o aparelho: lista "comunidade" offline e decks dos bots offline (comunidade ou starter do formato)
- [x] Painel "Offline play": o que já está no aparelho e um botão que sincroniza e baixa as imagens dos decks (seus e da comunidade) e dos tokens, ou de todas as cartas
- [x] `SyncService`: ao ganhar conexão, roda em ordem: manifest, decks (sobe e desce), partidas offline, catálogo, regras
- [x] Decks: última gravação vence por `version`; um conflito real (os dois mudaram) gera cópia "(conflito)" em vez de perder dado
- [x] Tela "Sincronização": última sincronização, o que mudou, botão Sincronizar agora
- [ ] Login online guardado com segurança (cookie de sessão no `EncryptedSharedPreferences`)
- [ ] Testes de sincronização contra um backend `mtg` real em H2

**Pronto quando:** um deck editado no navegador aparece no celular depois de conectar, e um deck editado offline no celular aparece no navegador.

## Fase 5. Atualizações do app

- [x] `UpdateChecker`: compara o manifest com as versões locais
- [x] Banner "Aparelho de <nome>: há uma atualização para a versão 1.0.1. Atualizar?" com notas da versão
- [x] Catálogo: a cada sincronização online, as impressões novas do servidor entram no catálogo do celular (`CatalogUpdater`)
- [x] Traduções: `TranslationUpdater` copia as cartas em português do servidor (`GET /api/mobile/translations` e `translated-printings`), só as novas, e recomeça quando o servidor as lê de novo
- [ ] Regras do Forge: hoje só mudam com um APK novo
- [ ] Interface (bundle web): baixa para `files/web/<versão>`, confere hash, passa a servir na próxima abertura; volta para a versão do APK se falhar
- [ ] APK: baixa, confere hash e assinatura, chama o instalador do Android (`REQUEST_INSTALL_PACKAGES`)
- [ ] Versão mínima: o manifest pode exigir atualização antes de jogar online

**Pronto quando:** publicar 1.0.1 no servidor faz o 1.0.0 mostrar o aviso, e Atualizar instala sem perder decks nem partidas.

## Fase 6. Telas e proporções

Celulares compridos (20:9, 21:9), tablets (4:3, 16:10) e dobráveis (quase quadrado aberto, comprido fechado).

- [x] Paisagem travada no celular; tablets e dobráveis abertos podem girar
- [x] `viewport-fit=cover` e margens seguras (notch, câmera furada, barras de gesto)
- [x] Teste automático da mesa em 9 proporções com Playwright contra o servidor local no PC (veja `docs/PERFORMANCE.md`)
- [ ] Dobráveis: reagir a abrir e fechar sem recarregar a partida (`configChanges` e `resize`), testado no emulador Pixel Fold
- [ ] Ajuste de densidade: cartas legíveis em 6" (DPI alto) e sem desperdício em 11"
- [ ] Modo dois painéis no dobrável aberto (log ou mão ao lado), se fizer sentido depois de jogar

**Pronto quando:** a mesa passa nos testes de proporção sem cortes nem rolagem e foi jogada num celular e num tablet.

## Fase 7. Desempenho (depois de funcionar)

- [x] Medir: abertura a frio, carga do Forge, tempo por decisão de cada nível de bot, memória, tamanho do APK
- [ ] Carga do Forge em segundo plano enquanto a pessoa navega no lobby (já é assíncrona no motor)
- [x] Cartas lidas sob demanda no celular (`manaforge.forge.lazyCards`); um booster lê só a coleção dele
- [ ] Snapshot do banco de cartas do Forge após a primeira carga, para abrir mais rápido
- [ ] Bots Hard e Expert: limitar o orçamento de busca no celular (outro perfil fixo, documentado para o replay)
- [ ] Ritmo da mesa sem jank em aparelho médio (60 fps nas animações, desligar efeitos caros com `performance.ts`)
- [ ] R8 (minificação) com regras para o Forge, para reduzir o APK

## Fase 8. MVP: entrega

- [x] Assinatura de release: a chave nasce no workflow `Criar chave de assinatura` e fica só nos Secrets do GitHub; o workflow `Publicar APK` assina e publica com as notas de `RELEASE_NOTES.md`
- [ ] Ícone, splash e nome do app
- [x] Troca de assinatura sem perder as imagens: desde a 1.0.12 o app é `com.manaforge.app`, instala ao lado do `com.manaforge.mobile` e copia as imagens dele (`ImageImporter`). A 1.0.12 sai pelo próprio site (`mobile-release/` no repositório mtg)
- [ ] Tela de primeira abertura: nome do jogador, servidor, baixar imagens
- [ ] Decks iniciais offline (os starters do `mtg`) para quem nunca conectou
- [ ] Página "Sobre" com licença GPL e link do fonte, avisos do Forge e do Scryfall
- [ ] Teste de aceitação num aparelho real: instalar o APK, baixar imagens, jogar offline, conectar, sincronizar, jogar online, atualizar
- [x] Publicar o APK (GitHub Releases, `release.sh`) com o `manifest.json` que o servidor lê

**Critério do MVP:** uma pessoa recebe o APK, instala, baixa as imagens, joga offline contra o bot, conecta, vê seus decks do servidor, entra numa mesa online e recebe uma atualização, sem ajuda.

---

## Fora do MVP

- iOS
- Multiplayer local sem servidor (Wi-Fi direto ou Bluetooth)
- Ranking ou estatísticas que contem partidas offline
- Assistente de deck, tuner e preços offline
- Loja ou Play Store
