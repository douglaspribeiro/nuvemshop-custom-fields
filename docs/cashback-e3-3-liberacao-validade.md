# Cashback E3.3 · Liberação e validade

A regra vigente no pagamento determina os dois horários do crédito. A carência começa no instante de `paid_at`. A validade começa no horário previsto de liberação. Cada dia equivale a 24 horas, com armazenamento e comparação em UTC e precisão de microssegundos. Mudanças de fuso, novas versões da regra, reprocessamentos e atrasos da fila preservam os prazos gravados.

## Ciclo e trilha

- O crédito fica pendente até `available_at`, inclusive para pagamentos recebidos com atraso. Entre `available_at` (inclusive) e `expires_at` (exclusive), o job pode liberá-lo e grava `RELEASE` com valor zero no extrato. O lançamento registra a mudança de estado sem conceder saldo novamente.
- Em `expires_at`, o saldo restante vence. O job zera o restante e registra `EXPIRATION` com o valor vencido negativo. Um crédito pendente cujo prazo inteiro passou enquanto a fila estava parada vai direto para vencido.
- O job seleciona créditos somente da instalação vigente do mesmo app e loja. Cada transição bloqueia o crédito e grava estado e movimento na mesma transação. Falha ou interrupção desfaz ambas as gravações. O prazo gravado continua elegível no próximo ciclo. A chave de movimento por app, loja, tipo e pedido reforça a unicidade. A V128 preenche os horários dos créditos existentes pela versão original da regra.
- O job usa a mesma configuração de concessão, que começa desligada. Uma pausa na configuração suspende o processamento sem mover os prazos. A retomada aplica as transições vencidas.

## Crédito reservado no vencimento

O resgate futuro deve considerar utilizável apenas o saldo disponível na janela original do crédito, inclusive quando o job estiver atrasado. A reserva e a validade do cupom devem terminar até o menor `expires_at` dos créditos alocados. No vencimento, o saldo alocado sai da disponibilidade e encerrar a reserva jamais devolve saldo vencido à carteira. A E4.2 aplica o limite na emissão. A E4.4 concilia, com prova do horário de pagamento, a baixa de um pedido pago dentro da validade cuja confirmação chegue depois. A prova de validade e a reconciliação do cupom fazem parte do aceite do resgate.

## Roteiro AC-03 para a homologação conjunta

1. Com V124 a V128, observar um crédito de teste pago às 23h30 em UTC−03:00, com sete dias de carência e 30 de validade. Conferir hora UTC e os limites imediatamente anterior e igual à liberação e ao vencimento. Repetir com dados em fuso com horário de verão e atravessar a mudança de horário mantendo os intervalos de 24 horas.
2. Repetir o job no mesmo prazo e com duas instâncias. Conferir um único lançamento de liberação e, ao vencer, apenas um lançamento pelo saldo restante. Com uma instalação de teste revogada ou substituída, conferir ausência de transição pela geração anterior.
3. Interromper o processo entre atualizar o crédito e escrever o movimento. Na retomada, conferir a atomicidade da transação e a ausência de duplicata. Simular uma pausa superior à janela inteira e conferir vencimento direto de um pendente, sem lançar liberação.
4. Na prova conjunta com E4.2/E4.4, reservar antes do vencimento e confirmar que a reserva termina até o limite mais próximo. Conferir a devolução de saldo ainda vigente e o tratamento de um pagamento tempestivo confirmado depois do vencimento.

Os unitários usam relógio controlado e simulam JDBC. A execução da V128, a concorrência no MySQL e a prova de reserva em loja seguem para E8.2.
