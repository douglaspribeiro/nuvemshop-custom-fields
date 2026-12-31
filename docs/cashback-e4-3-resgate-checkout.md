# Cashback E4.3 · Resgate no checkout (etapa 2b)

Mecanismo: cupom absoluto de uso único por reserva (spike 2a), best-effort em camadas.
A plataforma não vincula cupom a comprador/sessão/carrinho nem prova inutilização; as
proteções são código longo secreto (HMAC da reserva, nunca em log/auditoria), validade
curta (TTL padrão 30 min), `min_price`, `combines_with_other_discounts=false`, identidade
por e-mail do checkout igual ao e-mail do saldo, tetos do piloto, rate-limit, janela de
graça antes de liberar o hold e fila REVIEW em qualquer divergência. Baixa só com
evidência do pedido: cupom (código ou `coupon_id`) + e-mail/comprador + valor exato +
`paid_at`. Pedido com cashback continua não gerando novo crédito.

## Flags e escopos

- `cashback.checkout.enabled=false` por padrão (`CASHBACK_CHECKOUT_ENABLED`). Desligada,
  quote/apply respondem `unavailable` e instalações atuais não mudam; conciliação de
  reservas existentes continua rodando (rollback por flag).
- Allowlist piloto: `CASHBACK_CHECKOUT_ALLOWED_STORE_IDS` (IDs separados por vírgula).
  Sem allowlist, ninguém resgata (fail-closed).
- `CASHBACK_CHECKOUT_CODE_SECRET` (≥32 caracteres) obrigatório com a flag ligada.
  Não rotacionar com reservas abertas: o código do cupom deriva dele.
- Conjunto final de escopos do app: `read_orders,read_customers,write_coupons`
  (default de `CASHBACK_OAUTH_EXPECTED_SCOPES`). O Partner Portal precisa estar
  configurado com esse conjunto antes do deploy; instalações antigas só resgatam após
  reautorizar uma vez (o serviço exige `write_coupons` nos escopos gravados).
- Tetos do piloto: `CASHBACK_CHECKOUT_MAX_PER_REDEMPTION` (50.00) e
  `CASHBACK_CHECKOUT_MAX_PER_DAY` (100.00, dia UTC), na moeda da loja.
- Prazos: `CASHBACK_CHECKOUT_RESERVATION_TTL` (30m), `..._QUOTE_TTL` (5m),
  `..._GRACE_PERIOD` (60m), `..._LATE_PAYMENT_WINDOW` (3d),
  `CASHBACK_CHECKOUT_RATE_LIMIT_PER_MINUTE` (30 por loja+e-mail+IP),
  `CASHBACK_CHECKOUT_ALLOWED_ORIGINS` (origens exatas ou `https://*.dominio`;
  default cobre domínios Nuvemshop/Tiendanube — loja com domínio próprio precisa
  entrar na lista).
- Migração aditiva `V151` (quotes, auditoria, colunas de conciliação/review).

## API HTTP (JSON, sem cookies; valores monetários como string decimal)

Todas as respostas têm `Cache-Control: no-store`. Origem fora da lista → 403.
Excesso de chamadas → 429 `{"status":"rate_limited"}` com `Retry-After: 60`.
Sem saldo, sem autorização, fora do piloto, dívida ou widget pausado são
indistinguíveis: `status:"unavailable"` com valores zerados.

### POST /cashback/checkout/quote
Pedido: `{storeId, email, customerId?, cartId, sessionId, currency, eligibleBase}`
(`eligibleBase` = subtotal elegível de produtos, string decimal; `customerId` do SDK,
quando enviado, precisa conferir com o saldo).
Resposta disponível: `{status:"available", quoteId, currency, available, applicable,
remaining, availableMinor, applicableMinor, remainingMinor, expiresAt, widgetColor}`.
`quoteId` é de uso único e expira em `quote-ttl`.

### POST /cashback/checkout/apply
Pedido: `{storeId, quoteId, requestId, email, cartId, sessionId, currency,
eligibleBase, existingCouponPresent, replaceConfirmed}` (`requestId` = UUID gerado
pelo cliente; repetir com o mesmo `requestId` devolve a mesma reserva/cupom).
Respostas: `coupon_issued` (+ `reservationId`, `couponCode` para `coupon:add`,
`discount`, `discountMinor`, `currency`, `expiresAt`), `pending` (emissão incerta;
consultar de novo/repetir com o mesmo `requestId`), `replace_confirmation_required`
(há cupom ativo e falta confirmação; quote não é consumida), `changed` (quote
expirada/consumida/carrinho mudou; refazer quote), `unavailable`, `consumed`.

### POST /cashback/checkout/remove
Pedido: `{storeId, reservationId, email}`. Aposenta o cupom (`valid=false`) e agenda a
liberação do hold após a janela de graça: `{status:"removed_pending_release",
reservationId, releaseAfter}`. Também `removed`, `consumed`, `not_found` (uniforme
para reserva inexistente ou de outro e-mail). O frontend remove o cupom do carrinho
via SDK; o saldo volta após a graça + conciliação, nunca na hora.

### POST /cashback/checkout/confirm
Pedido: `{storeId, reservationId, email, applied}`. `applied:true` após
`coupon:add:success` → `confirmed` (correlação/auditoria, não é prova de pagamento).
`applied:false` aposenta o cupom como no remove.

## Baixa, expiração e REVIEW

- Webhooks existentes (`order/created|paid|updated|cancelled`) alimentam a fila; o
  worker associa pedido↔reserva pelo cupom e chama o settlement. Pagamento tardio
  (boleto/Pix) baixa se o pedido nasceu dentro da validade do cupom e pagou dentro da
  janela tardia; fora disso, REVIEW. Cancelamento/void aposenta o cupom e libera após
  a graça. Estorno após baixa segue o fluxo de estornos existente e marca REVIEW.
- Job de conciliação (60s): retenta emissão incerta, varre reservas expiradas de todas
  as gerações (inclusive antigas), aposenta cupom, libera hold só após graça e sem uso
  do cupom; cupom usado sem pedido baixado vira REVIEW (`COUPON_USED_NO_ORDER`).
  Métricas: `cashback.checkout.released`, `cashback.checkout.review`,
  `cashback.checkout.review.aged` (REVIEW aberto há >24h) + log
  `cashback.checkout.review_aged`. Auditoria em `cashback_checkout_events`, sem código
  do cupom e sem e-mail.
- Motivos de REVIEW: `EMAIL_MISMATCH`, `AMOUNT_MISMATCH`, `LATE_PAYMENT`,
  `PAYMENT_DIVERGENCE`, `SETTLEMENT_DIVERGENCE`, `COUPON_USED_NO_ORDER`,
  `PAID_AFTER_RELEASE`, `REFUND_AFTER_CONSUME`, `SETTLEMENT_UNAVAILABLE`,
  `RECONCILIATION_DIVERGENCE`.

## Pendências do drill em loja de teste (spike 2a, itens 1–8)

Confirmar versão/campos da API de cupons (usamos `2025-03`), quando `max_uses` é
consumido, fuso/formato de `end_date`/`end_time`, formato de `coupon`/`coupon_id`/
`contact_email` no pedido, comportamento de `valid=false` com cupom já aplicado e
concorrência do mesmo código. Até o drill, manter flag desligada fora do piloto.
