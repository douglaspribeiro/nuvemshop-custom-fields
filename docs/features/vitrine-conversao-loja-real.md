# Vitrine de Conversão em loja real (RC-3.1.0, atrás de flag)

Estado: código pronto para piloto fechado, **desligado por padrão**. Nada aqui expõe
produção sem configuração explícita.

## Gate (fail-closed)

Loja real só acessa painel, endpoints públicos e telemetria com os dois:

1. `CONVERSION_ENABLED=true`
2. grant `<storeId>:conversion-showcase` em `FEATURES_ALLOWED`

Fora disso: painel/entrada 404, endpoints públicos 404, telemetria 404. As lojas fictícias
BR/AR continuam apenas no profile `local-homolog` (nunca `prod`/`production`) com
`local.homologation.enabled=true`.

## Entrada do lojista (app separado, dashboard unificado)

Decisão do João: a Vitrine é um **app separado no Partner**, operado pelo mesmo dashboard.
Loja allowlisted vê a Vitrine no app-switcher mesmo quando ela não é o app atual; dentro
da Vitrine, o switcher continua mostrando os demais aplicativos da loja.

- Preencher `CONVERSION_OAUTH_CLIENT_ID/SECRET` (distintos do app principal) e,
  opcionalmente, `CONVERSION_OAUTH_EXPECTED_SCOPES`. Sem isso, entrada e callback
  respondem 404 — o cadastro no Partner é etapa do João.
- `/conversion/enter` (app-switcher): loja já instalada entra direto no painel, na mesma
  sessão do dashboard; loja ainda não instalada é redirecionada à autorização do app no
  Partner. Callback em `/conversion/oauth/callback` anexa o acesso à sessão existente
  (não derruba o login do dashboard). A allowlist é conferida antes de persistir
  qualquer credencial, e o catálogo é lido só com a credencial própria da Vitrine.
- Webhook `app/uninstalled` em `/webhooks/conversion` (HMAC do secret do app, registrado
  na instalação) revoga instalação, credencial e script. Desinstalar o app principal não
  afeta a Vitrine, e vice-versa.
- Piloto: loja de dev do João, como o cashback — allowlist só com o id dela e
  `CONVERSION_PILOT_FREE_PREVIEW_ENABLED=true` enquanto o billing não existe.

## Script da PDP

Registrar `vitrine-conversao-sdk.js` no Partner Portal e configurar
`CONVERSION_SCRIPT_ID`. A associação à loja é idempotente (na entrada/instalação), exige
`APP_BASE_URL` HTTPS público e falha de associação não bloqueia o painel. Sem script-id,
nenhum script é associado.

## Acesso pago / piloto

`PREVIEW` (sem assinatura) **não** é grátis fora do piloto. Publicar e servir exigem
período ativo, exceto quando `CONVERSION_PILOT_FREE_PREVIEW_ENABLED=true` para lojas
allowlisted (piloto fechado) ou na homologação local. A simulação de assinatura do painel
só funciona na homologação; loja real não ganha período por ela. Billing real ainda não
está ligado: `CONVERSION_BILLING_ENABLED/PROVIDER` são apenas configuração reservada e
não cobram nem liberam acesso.

## Catálogo e oferta reais

Editor busca/pagina o catálogo via API (`CONVERSION_CATALOG_PAGE_SIZE`, padrão 50) e
valida produtos/complemento no servidor ao salvar. A oferta pública resolve preço
(promocional quando válido), variantes, estoque (nulo = sem gestão de estoque), imagem
somente HTTPS e caminho do `canonical_url` somente HTTPS; produto oculto/não publicado
não resolve. Resolução é cacheada por 30s por loja/produto; pausar/publicar continua
imediato (leitura do banco a cada requisição).

## Hardening público

Telemetria com rate-limit por IP+loja e por loja
(`CONVERSION_TELEMETRY_MAX_PER_IP/STORE`, padrão 60/600 por minuto, 429 com
`Retry-After`). Retenção de eventos configurável
(`CONVERSION_TELEMETRY_RETENTION_DAYS`, padrão 180; expurgo diário em lotes, só com o
módulo habilitado; `0` desliga o expurgo).

## Pendências externas (decisão/Partner)

- Cadastro do app separado no Partner (client-id/secret, escopos finais, redirect
  `/conversion/oauth/callback`, webhook `/webhooks/conversion`) e cadastro do script.
- Billing: provedor, preço, prévia gratuita e inadimplência/cancelamento.
- Lojas/temas do piloto e critério de sucesso; fuso real da loja (hoje padrão por país).
- Landing/privacidade próprias e componentes de informação na PDP (fora do v1).
