# Cashback E6.3 · Transporte SES e supressão (etapa 2c)

Implementa o que faltava da etapa 2c do plano de ativação: transporte real
(desligado por padrão), escrita da lista de supressão e descadastro. Nenhum
e-mail é enviado sem todas as flags e credenciais abaixo.

## Transporte

- `CashbackNotificationSesTransport` implementa
  `CashbackNotificationDelivery.Transport` com um `JavaMailSenderImpl`
  **dedicado** — não reutiliza o `TrackedMailSender` do e-mail da loja
  (histórico/guarda anti-duplicado são por loja e misturariam comprador e
  lojista). STARTTLS obrigatório, timeouts limitados (conexão 5s, leitura/
  escrita 10s, configuráveis).
- Headers: `X-SES-CONFIGURATION-SET` (configuration set próprio do cashback),
  `X-SES-MESSAGE-TAGS: cashback_event=<id>`, `List-Unsubscribe` +
  `List-Unsubscribe-Post: List-Unsubscribe=One-Click` (RFC 8058).
- Classificação de uma submissão (a fila dona do retry/backoff de 1/2/4 min,
  máx. 4 tentativas — inalterado):
  - SMTP 4xx, conexão recusada/DNS/TLS antes da submissão →
    `TEMPORARY_REJECTION` (rejeição provada, pode repetir);
  - SMTP 5xx, falha de autenticação, mensagem inválida →
    `PERMANENT_REJECTION` (terminal `FAILED`);
  - timeout ou falha sem prova de rejeição → `UNKNOWN` (terminal
    `UNCERTAIN`, **nunca reenvia**).
- Destinatário, assunto, corpo e credencial nunca vão para log; só
  `event_id`, resultado, tipo de erro e código SMTP.

## Supressão (escrita e consulta)

- `CashbackNotificationSuppressions` escreve em
  `cashback_notification_suppressions` (consulta sob trava já existia na
  fila). Endereço normalizado em minúsculas, lista **global entre lojas**,
  primeiro motivo vence, replay idempotente. V151 adiciona `reason`
  (`BOUNCE`/`COMPLAINT`/`UNSUBSCRIBE`) e a tabela de tokens de descadastro.
- `CashbackNotificationSesFeedback` ingere eventos SES pela fila SQS
  existente (`SesEventConsumer`): só age em eventos com o configuration set
  do cashback **e** a tag `cashback_event`; bounce só suprime se
  `Permanent`; complaint e opt-out de `Subscription` suprimem; destinatário
  precisa ser o destino único da mensagem marcada.
- Descadastro: token aleatório de 256 bits, só o SHA-256 é persistido
  (commitado antes do SMTP, em transação própria, para o link não morrer num
  rollback pós-aceite). `GET /cashback/notifications/unsubscribe` só confirma
  (scanner não descadastra); `POST` suprime. O endpoint fica registrado mesmo
  com notificações desligadas, para links já entregues continuarem válidos.

## Configuração (tudo desligado/vazio por padrão)

| Env | Uso |
|---|---|
| `CASHBACK_NOTIFICATIONS_SES_ENABLED` | cria o transporte (fail-fast se incompleto) |
| `CASHBACK_NOTIFICATIONS_SES_HOST` / `_PORT` | endpoint SMTP do SES na região da identidade |
| `CASHBACK_NOTIFICATIONS_SES_USERNAME` / `_PASSWORD` | credencial SMTP dedicada ao cashback |
| `CASHBACK_NOTIFICATIONS_SES_CONFIGURATION_SET` | configuration set com eventos Bounce/Complaint/Subscription → SQS |
| `CASHBACK_NOTIFICATIONS_PUBLIC_ORIGIN` | origem HTTPS pública p/ link de descadastro |
| `CASHBACK_NOTIFICATIONS_SENDER_BR` (`_MX`, `_AR`, `_CO`, `_CL`, `_PE`) | remetente verificado por mercado |
| `CASHBACK_NOTIFICATIONS_ENABLED` + `CASHBACK_NOTIFICATIONS_SUPPRESSION_READY` | ligam o agendador (só após transporte+supressão provados) |

Pré-requisitos operacionais antes de `suppression-ready=true`: identidade/
domínio verificado por mercado com DKIM/SPF/DMARC, saída do sandbox, quota
compatível, configuration set publicando na fila SQS consumida
(`AWS_SES_EVENTS_*`) e drill em staging (bounce/complaint/descadastro
suprimindo o próximo envio; SES fora sem duplicar).

## Pendente de decisão do João

- Remetente/marca: plataforma ou loja, um por país ou global (o código já
  suporta um por mercado; falta a identidade verificada).
- Credencial SES dedicada + configuration set (não reutilizar a do e-mail
  da loja sem decisão explícita).
- Base legal (transacional × marketing), retenção do e-mail do comprador e
  dos tokens de descadastro, e templates padrão por gatilho/idioma com
  rodapé de identificação (hoje dependem da preferência salva pelo lojista).
