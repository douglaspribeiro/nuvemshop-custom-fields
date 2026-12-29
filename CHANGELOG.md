# Changelog

Gerado por `scripts/changelog.sh` a partir das mensagens de commit.
A versão vem do `pom.xml` e é a mesma da tag git e da imagem Docker.

## [2.2.2] - 2026-12-29

### Correções

- direcionar renovações em atraso ao portal de pagamento da assinatura (`42b96837`)

## [2.2.1] - 2026-12-29

### Correções

- permitir reenvio manual do aviso de falha na renovação (`1669bf3f`)

## [2.2.0] - 2026-12-23

### Features

- lista assinaturas com pendências e facilita o contato com lojistas no backoffice (`6a0a0dc5`)

## [2.1.2] - 2026-12-23

### Correções

- corrige conflito de collations na fila do Avise-me (`44adaeae`)

## [2.1.1] - 2026-12-22

### Correções

- substituir checkout pendente da Dodo a cada nova tentativa (`1fa40736`)

## [2.1.0] - 2026-12-11

### Features

- mede o uso de cada versão do painel no GA4 (`a6ce7577`)
- RC (`3816791b`)
- atualiza as novidades do painel do lojista (`6452b926`)
- notifica a infra ao publicar imagem de staging (`9f627309`)
- abre o painel em nova aba e corrige a navegação Nexo (`46c5ec98`)
- configura campos personalizados por combinação de variante (`e4f887d3`)
- melhora restrições de data e hora e corrige miniaturas de produtos (`e02f50e0`)
- admin links (`e41167da`)
- adiciona campos personalizados de data e hora (NC-22) (#2) (`c01ce004`)
- publish NC staging candidate images (`3a1df36c`)

### Correções

- esclarece a seleção inicial no editor de variantes (`6e6b2a80`)
- usa a rota do catálogo liberada no staging (`65e517a3`)
- exibe miniaturas dos produtos na home do novo painel (`c2388dec`)
- aciona a promoção de staging pelo digest publicado (`edb1bbf6`)
- exporta scripts do Partner no build de staging (`7829df91`)
- respeita o plano manual nos avisos de assinatura (`1fd949ad`)
- evita aviso indevido de pausa ao configurar variantes (`627f6d1e`)
- estabiliza a navegação interna no Nexo (`e6d63bc5`)
- versiona o script de navegação do Nexo (`bc309837`)
- exibe as combinações ao selecionar a configuração por variante (`2ca30797`)
- destaca o acesso ao beta no painel clássico (`e3a191b2`)
- preserva a rota atual ao navegar pelo Nexo (`a05eed62`)
- ajuste produtos com Variantes (`69d398f3`)
- ajustes de endereço (`d90f145e`)
- css de planos (`a93b6954`)
- exibe status manual para lojas com override de plano (`652dae52`)

### Outros

- NC-20/21 — Personalização por variante e preço nativo (#3) (`54ee2411`)

## [2.0.1] - 2026-12-10

### Correções

- css de planos (`4633b5d`)

## [2.0.0] - 2026-12-09

### Manutenção

- deps: migra para Spring Boot 4.2.0 (`8340aa9`)

### Outros

- BREAKING CHANGE: spring-boot 4.2 (`a45e4ab`)

## [1.81.0] - 2026-12-09

### Features

- melhora painel beta do lojista e configuração de campos (#31) (`f339e55`)

## [1.80.0] - 2026-12-09

### Features

- message ro whatzap (`3570a47`)

## [1.79.0] - 2026-12-09

### Features

- message ro whatzap (`6894cbd`)
- integra os campos ao tema da loja e redesenha os complementos (`1d7dd50`)
- aprimora o painel do lojista e salva a versão por loja (`1d10cfd`)
- melhora painel beta do lojista e configuração de campos (`1e69fd9`)
- renova landing com demonstração do pedido e planos por país (`b42acb3`)

### Outros

- Indica preço indisponível na prévia integrada do complemento (`010043f`)
- Adapta ofertas integradas ao tema âmbar e mostra a linha do extra (`9125298`)
- Agrupa a navegação e contextualiza as telas do beta NC (`134a4a7`)
- Restringe ações do catálogo e exemplos do editor à prévia (`9111138`)
- Busca pedidos personalizados pelo número da loja (`4e37314`)
- Estende o padrão visual beta às telas operacionais do lojista (`6011362`)

## [1.78.0.2] - 2026-12-03

### Outros

- Corrige cancelamento de assinatura pendente no Dodo (`6f061a5`)
- Permite cupom de retorno em qualquer plano pago (`c46289e`)

## [1.78.0.1] - 2026-12-03

### Outros

- Adiciona cupom para contratação e retorno (`f3f7efe`)

## [1.78.0] - 2026-12-02

### Features

- exibe os pagamentos recebidos no gráfico financeiro (`43f9e59`)
- consolida a navegação e a home do lojista (NC-56) [skip ci] (#17) (`b6d148a`)
- adiciona novo painel do lojista com liberação gradual e anexos no suporte (`592a026`)

### Outros

- NC-56 — Tema visual por aplicativo (#30) (`846d319`)
- em desenvolvimento o avise me (`1daf24e`)
- Adiciona entrada própria e suporte de Complementos de Produto (`470b7c9`)
- add teste in teste ui (`da0aeb7`)
- Notify validated deploy after publishing an image (`73abde3`)
- Prepara script inativo para o legado V1 da vitrine (`a844d81`)
- Revisa os benefícios dos planos e reposiciona o botão Duplicar campo (`76bcc3e`)

## [1.77.2] - 2026-12-02

### Manutenção

- log level (`6329d16`)

## [1.77.1] - 2026-12-02

### Manutenção

- log level (`8ac0b4e`)

## [1.77.0] - 2026-12-02

### Features

- painel financeiro (`3d63025`)

### Correções

- junit broken (`c9f5998`)

### Outros

- NC-63 — Comparativo diário de pagamentos confirmados (#29) (`7ec5f3e`)
- Melhoria/nc 56 painel apps (#20) (`b0fd679`)

## [1.76.0.2] - 2026-12-01

### Outros

- Distingue falha de consulta de scripts ausentes no backoffice (`8edf679`)

## [1.76.0.1] - 2026-12-01

### Outros

- Aumenta para 15 segundos o timeout de personalização na vitrine (`7d12711`)
- Deduplica telemetria dos scripts legados na vitrine (`40ce1bd`)

## [1.76.0] - 2026-12-01

### Features

- new logo (`f3b0013`)

### Outros

- Fixa período nos testes de exportação do CSV financeiro (`16d32b7`)
- Adiciona visão de uploads dos compradores aos relatórios do backoffice (`a846986`)
- Corrige reconexão OAuth e retomada da sincronização Nuvemshop (`a142b38`)
- Trigger App Custom promotion on image publication (`d698913`)

## [1.75.0.3] - 2026-11-26

### Outros

- add teste in teste ui (`da0aeb7`)
- Notify validated deploy after publishing an image (`73abde3`)
- Prepara script inativo para o legado V1 da vitrine (`a844d81`)

## [1.75.0.2] - 2026-11-23

### Outros

- add teste in teste ui (`935cb96`)

## [1.75.0.1] - 2026-11-23

### Outros

- Revisa os benefícios dos planos e reposiciona o botão Duplicar campo (`76bcc3e`)

## [1.75.0] - 2026-11-23

### Features

- adiciona novo painel do lojista com liberação gradual e anexos no suporte (`592a026`)

### Outros

- add teste in teste ui (`a40e98e`)

## [1.74.1] - 2026-11-19

### Outros

- spring version (`50f4c42`)

## [1.74.0] - 2026-11-19

### Features

- ajusta complementos, tela de aplicativos e métricas (`d6d3188`)
- personaliza o cartão de complementos na vitrine (`00bec35`)

## [1.73.0] - 2026-11-19

### Features

- adiciona filtros de lojas e versão no rodapé (`8c66175`)
- monitora execuções por versão dos scripts (`329184e`)
- adiciona ofertas complementares na vitrine (`c3464fe`)

### Correções

- preserva acesso durante processamento da renovação Efí (`eeed49e`)
- payment page efi (`245bf16`)

## [1.72.1] - 2026-11-18

### Correções

- display none cupom card div (`ce7031a`)

## [1.72.0] - 2026-11-18

### Features

- adiciona Pix agendado da Efí com acesso provisório até D+2 (`c158c3a`)

## [1.71.0] - 2026-11-18

### Features

- adiciona exceções por funcionalidade (`70b4074`)
- restringe menu de aplicativos à hml (`af74629`)

## [1.70.2.1] - 2026-11-18

### Outros

- Add app switcher prototype (`05f63fc`)
- Implement financial settlement agenda (`a2934c0`)
- Implement product complements administration (`0a09b02`)

## [1.70.2] - 2026-11-17

### Correções

- cve java nov 2026 (`547c288`)

## [1.70.1] - 2026-11-17

### Correções

- cve java nov 2026 (`f1ccf15`)

## [1.70.0] - 2026-11-17

### Outros

- Integra cupons Dodo à compra e à reconquista automática (`51187b8`)
- Implementa cupons Efí na primeira mensalidade e revisa fluxos lojistas (`216d022`)

## [1.69.0.1] - 2026-11-17

### Outros

- Melhora layout das opções com quantidade e permite configurar colunas (`90571fb`)

## [1.69.0] - 2026-11-16

### Features

- add option quantities for Pro and Ultra plans (`a6515e2`)
- add minimum and maximum checkbox selections (`097ad98`)

### Correções

- teste quebrado (`9ab24c5`)
- show hourly average requests per second in Grafana (`63cde79`)
- identify subscription renewals in Discord notifications (`f7e5b02`)

### Documentação

- update listing, support tracking and endpoint dashboards (`19fcfce`)

## [1.68.0] - 2026-11-12

### Features

- add backoffice ratings and rate box analytics; fix migration validation (`959e86e`)
- show store storage usage in backoffice and clarify upload news (`1fd1f90`)

## [1.67.0] - 2026-11-12

### Features

- refine color choices and link order files from Nuvemshop admin (`ed878b6`)

### Correções

- teste quebrado (`646b81f`)

## [1.66.0] - 2026-11-12

### Features

- collect merchant ratings with subscription eligibility and reminders (`91b67bf`)

## [1.65.0] - 2026-11-12

### Features

- add named color selections and drag ordering (NC-23) (`701f83e`)
- NC 19 Alterações em lote (`adb12f3`)

### Correções

- notify Creem renewal failures and clarify merchant plan status (`bb068f5`)
- delay transient webhook downgrades during renewal (`e8bc697`)

## [1.64.0] - 2026-11-12

### Features

- release buyer uploads and templates from homologation (`d9a6177`)

## [1.63.0] - 2026-11-12

### Features

- respond to merchant suggestions with status history and email (`f85f4cb`)
- enhance buyer file orders and export personalization as CSV (`373711b`)

### Correções

- teste compatibility (`fb010de`)

### Manutenção

- remove zip file (`21124bb`)

## [1.62.1] - 2026-11-12

### Correções

- simplify subscriber and field configuration screens (`b5c7626`)

## [1.62.0] - 2026-11-12

### Features

- improve plan offers and personalized order presentation (`da97583`)

## [1.61.2] - 2026-11-12

### Correções

- compact buyer file references and recover truncated order uploads (`64669fa`)

## [1.61.1] - 2026-11-12

### Correções

- align buyer upload widget and merchant preview styling (`27f9711`)

## [1.61.0] - 2026-11-12

### Features

- add Ultra multi-file uploads and plan-specific file limits (`de08bc6`)

## [1.60.0] - 2026-11-11

### Features

- improve buyer uploads and order downloads with text limits (`5efab8b`)

### Manutenção

- change hc log info to debug (`5948892`)

## [1.59.0] - 2026-11-11

### Features

- nc 18 templates reutilizaveis (#1) (`e31d0af`)

## [1.58.3] - 2026-11-10

### Outros

- resposta de email de suporte com anexos (`6bb1dda`)

## [1.58.2] - 2026-11-10

### Correções

- melhoria na tela de pedidos. (`3e442a5`)

## [1.58.1] - 2026-11-10

### Correções

- melhoria na tela de pedidos. (`2ab934d`)

### Manutenção

- limpa bundles do frontend no Maven clean (`e1e2063`)

## [1.58.0] - 2026-11-10

### Features

- adiciona chamada discreta para novidades em breve (`8c771da`)

## [1.57.1] - 2026-11-10

### Correções

- melhoria no embreve (`13277f0`)

## [1.57.0] - 2026-11-10

### Features

- apresenta funcionalidades em breve para lojistas (`e7459f7`)

### Correções

- clarify missing uptime data and limit status events to 30 days (`71be88a`)
- correção campos perdendo o focus (`46c11d2`)

## [1.56.1] - 2026-11-06

### Correções

- Corrigido em MysqlMigrationContractIT.java (`7a61097`)

### Outros

- Protege overrides manuais contra eventos de pagamento (`5dd4dc2`)

## [1.56.0] - 2026-11-05

### Features

- add SDK quick-buy personalization and document Patagonia limitations (`693d74d`)

### Correções

- removendo essa merda de sentry que nao funcionou (`a3311fe`)
- alinhamento legado store-sdk (`b2128db`)
- associate cart personalization with line items and show quantities (`b25a41e`)
- retirar bloqueio de personalização no checkout (`53913c7`)

## [1.55.0] - 2026-11-05

### Features

- adicionar histórico de e-mails por loja no backoffice (`62a80a6`)

### Correções

- exibir campos personalizados na compra rápida legada (`7831b07`)

### Outros

- deixando o email mais bonitinho (`faf1164`)

## [1.54.1] - 2026-11-05

### Outros

- entrega de emails (`435d4df`)

## [1.54.0] - 2026-11-05

### Features

- add D11 catch-up, localized email templates and activation metrics (`f925750`)
- add manual SES queue consumption in backoffice (`977f5bd`)

## [1.53.0] - 2026-11-05

### Features

- add SES suppression and hourly queue observability (`0e08cd6`)
- add guarded D3 D7 D11 activation email flow (`0dc0d94`)
- show paused personalization notices and merchant billing alerts (`ca538a6`)
- pause excess Free configurations and notify merchants (`c0a80a0`)
- identify merchant stores in GA4 admin activity (`fd9ffba`)

### Correções

- run configuration plan reconciliation every 12 hours (`7d91f86`)

## [1.52.0] - 2026-11-03

### Features

- recover failed renewals with grace period and email notices (`cd6dfc9`)

### Correções

- prevent duplicate personalization from concurrent legacy scripts (`b9f18ec`)

## [1.51.1] - 2026-11-03

### Outros

- one click buy (`df7bd44`)

## [1.51.0] - 2026-11-02

### Features

- clarify renewal cancellation and collect optional feedback (`154ac0e`)

## [1.50.2] - 2026-10-31

### Correções

- control Patagonia variants in personalization action (`745bfb7`)

## [1.50.1] - 2026-10-30

### Correções

- junit teste (`2605f9e`)
- preserve personalization drafts and guard Patagonia checkout (`88292b3`)

## [1.50.0] - 2026-10-29

### Features

- show product thumbnails in merchant product list (`c720357`)

## [1.49.0] - 2026-10-28

### Features

- backoffice: add user journey audit screen (`bd300dc`)

## [1.48.1] - 2026-10-28

### Correções

- dodo: allow new checkout after terminal subscription failure (`9e9408b`)

## [1.48.0] - 2026-10-28

### Features

- audit: persist merchant user journeys (`10a2d37`)

## [1.47.0] - 2026-10-28

### Features

- reports: add subscription reconciliation V1 (`bf53c5a`)

### Correções

- junit teste (`5b018b8`)

### Manutenção

- grafana: reorganiza indicadores e compara downloads diários (`b851667`)

## [1.46.0.1] - 2026-10-27

### Outros

- Permite enviar e-mail ao administrador da loja pelo backoffice (`f37631b`)

## [1.46.0] - 2026-10-27

### Features

- add global script installation and failure metrics (`e20b277`)

## [1.45.4] - 2026-10-26

### Performance

- metrics: split store counter to cut Prometheus series (`c98ea58`)

## [1.45.3] - 2026-10-23

### Correções

- payments: honor selected plan when replacing pending checkout (`238d811`)

## [1.45.2] - 2026-10-23

### Correções

- payments: close unpaid subscriptions when switching plans (`ced15c2`)

## [1.45.1] - 2026-10-23

### Correções

- payments: allow switching plans with a pending checkout (`652ba13`)

## [1.45.0] - 2026-10-23

### Features

- payments: integrate dLocal Go subscriptions for Argentina (`0c1b86a`)

## [1.44.1] - 2026-10-21

### Performance

- reduce storefront load for stores without usable fields (`b85d68b`)

## [1.44.0] - 2026-10-21

### Features

- melhora notificações de compra com loja e MRR estimado (`dd923d4`)
- grafana: adiciona comparativos diários de tráfego (`b8cb400`)

### Correções

- simplifica retenção GHCR sem captura SSH (`1a8b7b2`)

### Documentação

- registra máscara de WhatsApp adiada em branch (`b9f70f1`)
- registra plano de modelos personalizados em massa (`11dbb4c`)

### Outros

- Reduce routine request and navigation logging (`24dbbf5`)

## [1.43.1] - 2026-10-21

### Correções

- valida formato do WhatsApp no modelo infantil (`fbccd99`)

## [1.43.0] - 2026-10-21

### Features

- adiciona modelo de personalização infantil (`1c2e397`)

## [1.42.4] - 2026-10-21

### Correções

- reconcile personalized sales history and report coverage (`65c6efa`)

## [1.42.3] - 2026-10-21

### Correções

- capture live GHCR protection automatically during publication (`f60251e`)
- reuse Docker login credentials for GHCR cleanup (`964fa93`)
- run GHCR cleanup after every Docker publication (`4575063`)
- retain the latest 20 published GHCR images by default (`346db03`)

## [1.42.2] - 2026-10-21

### Correções

- align personalized sales reports with configured fields (`8ca3eac`)

## [1.42.1] - 2026-10-20

### Correções

- show configured personalization fields in recent orders (`376756e`)

## [1.42.0] - 2026-10-20

### Features

- add optional GHCR image retention cleanup (`7cca4c4`)

### Correções

- pause sales synchronization during deployment shutdown (`2ef2f15`)

## [1.41.1] - 2026-10-20

### Correções

- Struip valitation key (`975fe86`)

## [1.41.0] - 2026-10-20

### Features

- integra Stripe para assinaturas na Argentina (`5d7ed58`)

### Correções

- corrige regressao nos testes de pagamentos (`5caed82`)

## [1.40.7] - 2026-10-20

### Correções

- fall back from disabled Dodo test gateway (`2d6ab00`)

## [1.40.6] - 2026-10-20

### Correções

- show live plans after sandbox subscription (`697d821`)

## [1.40.5] - 2026-10-20

### Correções

- trust validated Dodo catalog at checkout (`f8f37a1`)

## [1.40.4] - 2026-10-20

### Correções

- restart checkout for canceled subscriptions (`789d8da`)

## [1.40.3] - 2026-10-20

### Correções

- allow resubscribe after cancellation (`1570616`)

## [1.40.2] - 2026-10-20

### Correções

- retain validated Dodo purchase after catalog refresh (`07f8625`)

## [1.40.1] - 2026-10-20

### Correções

- reconcile localized Dodo subscriptions (`f832725`)

## [1.40.0.2] - 2026-10-20

### Outros

- Accept opaque Dodo API keys (`db4f648`)
- Permite contratar plano durante cortesia (`256eb1f`)

## [1.40.0.1] - 2026-10-19

### Outros

- Remove integração Paddle (`bb946af`)

## [1.40.0] - 2026-10-16

### Features

- support multiple checkbox selections per field (`fa10090`)

## [1.39.0] - 2026-10-16

### Features

- add checkbox personalization fields (`e43ecf8`)

### Correções

- reflect image settings in field editor preview (`b1887cf`)

## [1.38.0] - 2026-10-16

### Features

- configure mobile image columns and verify MySQL migrations (`02f0ff5`)
- allow hiding image enlargement links per field (`1ef0fec`)

### Outros

- planos (`25eaf83`)

## [1.37.0] - 2026-10-15

### Features

- integra Dodo com preços regionais e catálogo sandbox (`84d930f`)
- adiciona página pública de status com UptimeRobot (`8187032`)

### Correções

- preserva fluxo de upgrade ao verificar provedor Dodo (`82ed076`)

### Outros

- Ajusta granularidade do Grafana e cache de planos para 24h (`51419f8`)

## [1.36.0] - 2026-10-15

### Features

- aprimora relatórios de uso gratuito e pedidos por plano (`4b725c5`)

## [1.35.1] - 2026-10-14

### Correções

- invalidate caches without holding database transactions on reader locks (`bcbac8b`)

## [1.35.0] - 2026-10-14

### Features

- measure average storefront response time by request type (`2ef6207`)

### Testes

- cover product and custom field cache invalidation (`fd7f0b8`)

## [1.34.0] - 2026-10-14

### Features

- cache plan catalog for 30 minutes and storefront for one minute (`3e99063`)

## [1.33.0] - 2026-10-14

### Features

- cache storefront responses with Caffeine for 25 seconds (`cd5d22a`)

## [1.32.0] - 2026-10-08

### Features

- customize select prompts and require product option selection (`bd9685f`)

### Outros

- fix test (`04a40be`)

## [1.31.0] - 2026-10-08

### Features

- support validated deployment and coordinated shutdown (`dd1d121`)

### Correções

- show a selection prompt in product option fields (`9aad089`)

### Outros

- docs (`a2f619b`)

## [1.30.0] - 2026-10-06

### Features

- update international USD pricing and Creem marketing assets (`889989c`)

## [1.29.1] - 2026-10-06

### Correções

- show pending confirmation for accepted Creem upgrades (`2f2de78`)
- expire abandoned checkouts before new subscriptions (`9d20d5b`)

## [1.29.0] - 2026-10-06

### Features

- integrate Creem payments with plan publishing and sandbox restrictions (`c9015dd`)

## [1.28.1] - 2026-10-06

### Outros

- melhorias de infra (`fb4bcf3`)

## [1.28.0] - 2026-10-06

### Features

- melhore a comparação dos planos na página de preços (`62da937`)
- preserve configurações de lojas desinstaladas para diagnóstico (`a331a8c`)

### Correções

- explique os bloqueios no envio de reconquista (`f975526`)

## [1.27.0] - 2026-10-06

### Features

- simplifique a configuração de produtos e atualize a loja de aplicativos (`315709f`)
- show country-specific public prices and support contact (`a412b66`)
- track and display merchant last access (`d4ee88e`)

### Correções

- disable Mercado Pago grace period by default (`597ad28`)

### Documentação

- add app store gallery and buyer image upload roadmap (`5e46d2c`)

### Outros

- melhorias de infra (`3ea7ed2`)

## [1.26.0] - 2026-10-05

### Features

- allow seven-day courtesy plans (`679f37d`)

## [1.25.0] - 2026-10-05

### Features

- show personalization images in cart and checkout (`6e203ff`)
- enforce image option limits by subscription plan (`013548a`)

## [1.24.0] - 2026-10-05

### Features

- add S3 image options and adoption reports (`8eb6fbb`)

## [1.23.0] - 2026-10-03

### Features
- track purchase and upgrade funnels in GA4 (`5d443ef`)
- redesign merchant billing plan comparison (`7271d9c`)

## [1.22.0] - 2026-10-03

### Features

- manage versioned plan limits and improve revenue reports (`cb6a7f5`)

### Correções

- display timestamps in the user's browser timezone (`d2007fb`)

## [1.21.0] - 2026-10-02

### Features

- notify Discord when EFI plan upgrades complete (`b4a6261`)

## [1.20.0] - 2026-10-02

### Features

- manage upgrade coupons and improve merchant upgrade layout (`180c54b`)

## [1.19.0] - 2026-10-02

### Features

- add Ultra upgrades, local homologation and merchant lifecycle tools (`9e90ffb`)

## [1.18.0] - 2026-10-01

### Features

- show sales values and sort configured products (`7892efa`)

### Correções

- align backoffice sales count with personalized orders (`ac50d27`)
- limit sales report to personalized products (`c70b5f7`)

## [1.17.2] - 2026-10-01

### Correções

- restore sales schema expected by application (`1e6d294`)

## [1.17.1] - 2026-10-01

### Correções

- preserve applied Flyway migrations (`8526960`)

## [1.17.0] - 2026-10-01

### Features

- restrict winback flow during testing (`b3fcff2`)
- preserve uninstall history and add winback flow (`add0e0f`)

### Correções

- keep winback properties bindable (`bed3bca`)
- enforce winback allow list before publishing (`07b9256`)

### Documentação

- document SQS SES and Patagonia release steps (`6251864`)

## [1.16.0] - 2026-10-01

### Features

- restrict winback flow during testing (`b3fcff2`)
- preserve uninstall history and add winback flow (`add0e0f`)

### Correções

- keep winback properties bindable (`bed3bca`)
- enforce winback allow list before publishing (`07b9256`)
- treat empty order ranges as no sales (`c431cdc`)

### Documentação

- document SQS SES and Patagonia release steps (`6251864`)

## [1.15.1] - 2026-09-29

### Correções

- assign unique Flyway version to sales migration (`3f9e6f5`)

## [1.15.0] - 2026-09-29

### Features

- prioritize configured products and track sold items (`c67cb48`)

## [1.14.0] - 2026-09-29

### Features

- rank storefront traffic by store and list uninstalled stores (`09807fc`)

## [1.13.0] - 2026-09-29

### Features

- add storefront Grafana traffic metrics (`28a475c`)

### Outros

- investigação patagonia (`1e6d335`)

## [1.12.3] - 2026-09-28

### Correções

- sandbox patagonia (`83cf5ce`)

## [1.12.2] - 2026-09-28

### Correções

- sandbox patagonia (`a4a6968`)

## [1.12.1] - 2026-09-27

### Correções

- preserve localized billing availability messages (`5e14554`)
- hide payment integration errors from merchants (`0fe6a80`)

## [1.12.0] - 2026-09-27

### Features

- manage Efi plan IDs from payment catalog (`676a025`)

## [1.11.1] - 2026-09-27

### Correções

- enable Paddle catalog setup for Brazil (`c11f549`)

## [1.11.0] - 2026-09-27

### Features

- save payment catalog prices without page reload (`f0e3d07`)

### Correções

- allow retry after Paddle checkout setup error (`460a175`)

## [1.10.3] - 2026-09-27

### Correções

- preserve Paddle catalog validation feedback (`bda70e5`)

### Testes

- mark Paddle catalog fixture as validated (`ccd4d59`)

## [1.10.2] - 2026-09-27

_Sem commits com mudança de produto neste range._

## [1.10.1] - 2026-09-27

### Manutenção

- sandbox (`eafc284`)

## [1.10.0] - 2026-09-27

### Features

- add Paddle multigateway routing (`3401a2a`)

### Manutenção

- snadbox (`7f9d45b`)
- paddle (`095e80b`)
- adicionando passo passo (`80c3191`)
- DOCS (`6b89a99`)

## [1.9.2] - 2026-09-25

### Correções

- canal de suporte (`e270cfc`)

## [1.9.1] - 2026-09-25

### Manutenção

- Removendo tag de pagamento efi do texto (`7c46462`)

## [1.9.0] - 2026-09-25

### Features

- adiciona site institucional e visão operacional (`d6b48bb`)

## [1.8.2] - 2026-09-25

### Correções

- expira tentativas pendentes da Efi (`8173675`)

## [1.8.1] - 2026-09-25

_Sem commits com mudança de produto neste range._

## [1.8.0] - 2026-09-25

### Features

- notify confirmed payments and confirm subscription cancellation (`d912b72`)

### Correções

- reconcile pending payments safely and format BRL prices (`6134b83`)

## [1.7.4] - 2026-09-25

### Correções

- reconcile pending payments safely and format BRL prices (`6134b83`)

## [1.7.3] - 2026-09-25

### Correções

- corrige conciliação Efí e orienta primeiro uso (`7c9662f`)

## [1.7.1] - 2026-09-25

### Correções

- conciliar resposta de pagamento da assinatura Efi (`880c16f`)

## [1.7.0] - 2026-09-25

### Features

- versionar CSS e refinar painel e checkout (`78fbef9`)

## [1.6.0] - 2026-09-25

### Features

- Melhoria visual 2.0 (`448beb7`)

### Correções

- Pagamento Via Efi webhook (`811980a`)

## [1.5.3] - 2026-09-24

### Correções

- Pagamento Via Efi layout (`e2e609b`)

## [1.5.2] - 2026-09-24

### Correções

- Pagamento Via Efi layout (`48623c3`)

## [1.5.1] - 2026-09-24

### Correções

- Pagamento Via Efi (`b1973f8`)

## [1.5.0] - 2026-09-24

### Features

- Pagamento Via Efi (`47fffa5`)

## [1.4.1] - 2026-09-23

### Correções

- cancel pending Mercado Pago checkout (`3db0e60`)

## [1.4.0] - 2026-09-23

### Features

- create Mercado Pago checkout without payer email (`f3d2612`)

## [1.3.3] - 2026-09-23

### Correções

- clarify Mercado Pago payer email (`9a15903`)

## [1.3.2] - 2026-09-23

### Correções

- use merchant Mercado Pago email for checkout (`23066e8`)

## [1.3.1] - 2026-09-23

### Correções

- render payment subscription without error (`d6b7b2e`)

## [1.3.0] - 2026-09-23

### Features

- Pagamento Via Mercado Pago (`437bb19`)

## [1.2.0] - 2026-09-23

### Features

- RequestFilter UUID (`d744674`)

## [1.1.0] - 2026-09-23

### Features

- gerador de versao (`fddd66a`)

### Correções

- ajustando o botao de upgrade plano (`2790383`)
