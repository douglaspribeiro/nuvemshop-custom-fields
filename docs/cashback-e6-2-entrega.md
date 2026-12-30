# Cashback E6.2 · Entrega simulada

- O agendador usa UTC. O aviso pendente sai durante a carência, o de liberação quando o crédito estiver disponível e o de vencimento nas últimas 24 horas. A janela de 24 horas é o padrão inicial.
- A V146 registra um evento por aplicativo, loja, crédito e gatilho. A geração é guardada para bloquear avisos de instalações revogadas. Antes de cada tentativa, a seleção, o estado, a validade e o saldo líquido são conferidos novamente. A fila não escreve na carteira ou no checkout.
- O remetente vem da configuração por código de país, sem remetente emprestado de outro mercado. A supressão consulta a caixa postal em minúsculas, na lista específica do Cashback. Nenhum endereço ou conteúdo é gravado na fila, nos registros de tentativa ou nas métricas. A lista de supressão precisa estar pronta antes de habilitar o agendador.
- Falha na consulta de perfil ou rejeição temporária confirmada pode ser repetida em 1, 2 e 4 minutos. Resposta incerta, interrupção após assumir a tentativa ou falha ao registrar seu resultado sai do fluxo de reenvio. Após cinco minutos, uma tentativa abandonada é marcada como incerta para conferência.
- Em testes, o transporte é simulado. O agendador exige OAuth, as flags `cashback.notifications.enabled` e `cashback.notifications.suppression-ready`, a configuração `cashback.notifications.senders[BR]` (ou o código do mercado aplicável) e um transporte fornecido separadamente. A migração e as flags não foram aplicadas.

## Evidências para homologação autorizada

- Conferir a V146 e a concorrência real no MySQL, incluindo a tomada exclusiva da tentativa, a rechecagem sob trava e a atualização da lista de supressão.
- Validar políticas de remetente, carga da lista de supressão e respostas do SES antes de ligar um transporte real. O adaptador precisa limitar o tempo de chamada e classificar falhas sem prova de rejeição como incertas.
- A métrica `cashback.notification.attempts` conta resultados por gatilho, incluindo aceitação pelo transporte, supressão, falha, reagendamento e incerteza. Aceitação é a confirmação do transporte. Entrega na caixa, devoluções e reclamações dependem da homologação de eventos do provedor.
