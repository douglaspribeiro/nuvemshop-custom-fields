# Cashback E4.2 · Reserva e cupom sob demanda

A E4.2 recebe uma intenção de uso verificada pelo provedor do checkout. A intenção fixa a plataforma, o app, a loja, a geração da instalação, o comprador, o carrinho, a sessão, a moeda e o valor cotado. Referências externas podem ser opacas. O adaptador de persistência legado traduz somente os identificadores numéricos da Nuvemshop.

## Reserva e recuperação

- A reserva e as alocações ficam na mesma transação. O bloqueio da instalação precede a leitura dos créditos e vale também para estorno e troca de geração. A disponibilidade desconta reservas existentes. Os créditos mais próximos do vencimento são usados primeiro. A V140, incorporada na E4.1, acrescenta metadados às tabelas da V129 depois da V138 e da V139 e preserva dados anteriores.
- Para um carrinho elegível de R$ 100, teto de 20% e saldo de R$ 50, o serviço aceita o valor cotado de R$ 20 e exige subtotal elegível de ao menos R$ 100. O cupom tem um uso e vence no primeiro prazo entre 24 horas e a validade dos créditos alocados.
- A transação confirma a reserva antes do pedido de emissão. A chave de emissão identifica plataforma, app, loja, geração e solicitação. O provedor precisa aplicar essa chave de forma idempotente mesmo após timeout. A repetição com prova vigente usa a mesma reserva. A conciliação interna por chave consulta o provedor sem criar cupom.
- O saldo permanece reservado em caso de resposta incerta ou inválida. A liberação exige confirmação de que o cupom está inutilizável, que a emissão futura está bloqueada e que inexiste pagamento pendente associado. O prazo é conferido após os bloqueios do banco e antes de devolver o cupom, inclusive em uma solicitação repetida.

## Unitários e homologação

- `CashbackCouponReservationsTest` verifica teto e mínimo, saldo insuficiente, expiração, loja/app/plataforma, repetição e concorrência, identidade, falta de capacidade, timeout, resposta inválida, falha definitiva e revogação durante a emissão.
- `NuvemshopCashbackReservationStoreTest` verifica a ordem dos bloqueios, convivência com as reservas anteriores, recusa a geração inválida e rollback se a gravação de uma alocação falhar.
- A E4.3 trata a recotação e a troca em um carrinho alterado. A E4.4 trata a baixa, pagamento tardio, abandono e execução periódica da recuperação. Até essa etapa, a conciliação da E4.2 pode ser acionada por chave em código.
- Concessão e resgate permanecem desligados. O candidato usa provedores simulados e não expõe rota de emissão. A E8.2 verifica a migração V140 e a concorrência no MySQL, a autorização do comprador, o vínculo e o limite de uso do cupom, a base mínima, a expiração, a idempotência do provedor e a prova de que cupom e pagamento estão encerrados antes de liberar o saldo.

A V130 pertencia ao rascunho anterior da E4.2. Antes de atualizar um banco de ensaio, conferir seu histórico Flyway. Se a V130 já foi aplicada, avaliar a transição com o CTO / PO antes de executar a V140, pois ambas contêm o mesmo SQL.
