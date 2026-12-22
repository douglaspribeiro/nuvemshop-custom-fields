# Cashback E2.3 · Eventos de pedido e retomada

O candidato parte da instalação aprovada no PR #35. A E2.3 recebe sinais de pedido, grava o recebimento e consulta o estado atual pela API em segundo plano. O fluxo conserva somente metadados operacionais e o estado observado do pedido. Créditos, estornos financeiros e descontos são tratados nas respectivas etapas do candidato acumulado.

## Configuração de homologação

- Confira o SHA acumulado, a sequência Flyway e as migrações V124 e V125 no MySQL. As rotas e o processador exigem `CASHBACK_OAUTH_ENABLED=true` e `CASHBACK_WEBHOOKS_ENABLED=true`; ambos ficam desativados por padrão. O processamento agendado também segue a configuração de tarefas de segundo plano do produto.
- A instalação de teste usa `read_orders` e os demais escopos expressamente aprovados. A ação do usuário é autorizar a instalação pelo link do Cashback. Após aplicar a V125, instalações de teste criadas só com a V124 precisam de nova autorização para obter rota e fila de inscrições.
- Cada autorização enfileira, na mesma transação, o provisionamento dos tópicos `order/created`, `order/paid`, `order/updated` e `order/cancelled`. O processador usa a credencial efetiva do Cashback e cria as inscrições ausentes da URL da geração. Na reinstalação, confirma a nova rota antes de remover inscrições de rotas anteriores registradas pelo Cashback. A prova em Partner precisa confirmar que uma entrega já iniciada conserva a URL da inscrição original. O corpo de pedido documentado fornece loja, evento e pedido. [Webhooks da Nuvemshop](https://nuvemshop.dev/en-US/api/resources/2025-03/webhook)

## Casos da matriz brasileira

| Caso | Evidência a colher |
| --- | --- |
| AC-01 · Inscrições | Após instalar, aguardar a situação `READY` em backoffice antes de emitir o primeiro pedido. Conferir uma inscrição por tópico para a rota atual. Repetir o processamento e reinstalar para observar o reaproveitamento da inscrição já confirmada, a criação da rota nova e a retirada das rotas antigas do Cashback. |
| AC-02 · Recebimento | O retorno válido responde 204 após confirmar no banco a fila e o recibo. Em falha de persistência responde 503. Assinatura inválida, outro app/loja, rota antiga e corpo acima do limite não registram evento. |
| AC-02 · Duplicidade e ordem | Usar o mesmo pedido pendente e depois pago. Entregar `paid` e `updated` repetidos, além do sinal pendente atrasado. Há um trabalho por app, loja, geração e pedido. A leitura de uma revisão antiga conserva o estado observado mais novo. As contagens de recebimento separam os tópicos. |
| AC-04 · Cancelamento | Confirmar que a leitura conciliada reflete o estado atual do mesmo pedido. Se houver duas respostas divergentes com o mesmo horário de atualização, a fila tenta novamente dentro do limite. A apuração financeira aguarda a E3.4. |
| AC-09 · Limite e retomada | Exercitar indisponibilidade transitória e 429. Conservar o maior intervalo entre espera local, `Retry-After` e o limite documentado da API. Na mesma instalação, simular um 429 da leitura de pedido após a listagem de inscrições e um 429 do provisionador após a reserva de um pedido. Confirmar que a pausa já registrada adia novas consultas, criações e remoções, libera a reserva sem consumir tentativa e permite retomar após o prazo. Confirmar cinco tentativas automáticas por ciclo e a fila de falhas quando esgotadas. |
| AC-09 · Concorrência e isolamento | Após reinstalar, enviar um sinal à rota anterior e observar um trabalho já enfileirado na geração antiga. Ele perde acesso à credencial vigente. Em processamento concorrente, só a reserva vigente pode concluir o trabalho. Confirmar persistência e bloqueios no MySQL. |

[Limites da Admin API](https://nuvemshop.dev/en-US/api/getting-started) · [Pedidos da Admin API](https://nuvemshop.dev/en-US/api/resources/2025-03/order)

## Reprocessamento

O GET em `/backoffice/cashback/{loja}/{geração}/webhooks` mostra a situação das inscrições, até 50 falhas de pedido e o valor do cabeçalho `X-CSRF-Token`. A conta de backoffice pode reenfileirar uma falha de pedido pelo POST em `{trabalho}/reprocess` ou uma falha de inscrição pelo POST em `registration/reprocess`, relativos à mesma rota. O campo `reason` aceita `PROVIDER_RECOVERED`, `CONFIGURATION_CORRECTED` ou `OPERATOR_REVIEW`. A auditoria guarda a conta autenticada, o motivo, o horário, a quantidade de tentativas e o motivo anterior. A conta de backoffice da base pode ser compartilhada. Essa trilha identifica a conta usada. A retomada reinicia o limite do trabalho e preserva a pausa da instalação.

Registre app, loja, geração, ID sintético do pedido, estado, tentativas, horário, resultado e SHA. Omita token, assinatura, corpo e URL privada completa. Os unitários usam JDBC e respostas HTTP simulados. MySQL, inscrições e entregas reais aguardam a homologação autorizada na mesma rodada da matriz.
