# Cashback E3.1 · Regras e cálculo

A E3.1 grava versões das regras e calcula valores a partir de entradas confirmadas pelo servidor. A entrega prepara os dados para a razão de saldo e mantém o resgate desligado.

## Versões e valores

- A V126 cria o histórico por app, loja e geração da instalação. Cada gravação exige uma instalação vigente e usa o bloqueio dessa instalação para ordenar versões concorrentes. Uma reinstalação começa sem regra ativa para a nova geração. As versões anteriores continuam registradas.
- Uma versão registra percentual, pedido mínimo, carência em dias, validade em dias, teto percentual de resgate e a política de cálculo. A primeira política exclui frete e juros e bloqueia nova concessão em compra com Cashback. Alterações são prospectivas. A avaliação de um pedido pago busca a versão vigente em `paid_at`, em UTC, e devolve a versão aplicada junto ao resultado.
- A entrada monetária é o total dos produtos menos os descontos atribuídos aos produtos. Frete, juros e descontos de frete ficam fora da base. A adaptação do pedido deve fornecer descontos discriminados, sem duplicar desconto que já esteja no preço dos produtos. Atribuição de Cashback desconhecida gera zero e fica distinguível no resultado.
- Pedido pago com data e estado aberto ou fechado pode gerar crédito. Pedido sem regra vigente, abaixo do mínimo, cancelado, sem pagamento integral, com moeda divergente ou com Cashback usado gera zero. Um resultado arredondado a zero também fica identificado.
- A base e o saldo usam a moeda da operação e seu número de casas decimais. Sem conversão. O valor de entrada deve caber na unidade mínima da moeda, e os percentuais derivados são arredondados para baixo. BRL, ARS, MXN e COP têm duas casas no cálculo. CLP usa unidades inteiras. [ISO 4217](https://www.six-group.com/en/products-services/financial-information/market-reference-data/data-standards.html)
- O teto calculado é o menor valor entre o saldo disponível e a trava aplicada à base após descontos, respeitando o pedido mínimo. Para um desconto fixo, o mínimo resultante usa o arredondamento para cima da base exigida pela trava e respeita o pedido mínimo configurado. O teto é um cálculo. A autorização, reserva e baixa do resgate ficam no fluxo E4.

## Casos para o aceite conjunto E8.2

| Caso | Dados sintéticos | Resultado esperado |
| --- | --- | --- |
| AC-02, antes e depois do pagamento | R$ 100 em produtos, R$ 10 de desconto dos produtos, R$ 15 de frete, R$ 5 de juros e regra de 5% | Base de R$ 90. Zero enquanto pendente e R$ 4,50 após confirmação. E3.2 registra o crédito uma vez. |
| AC-05, teto e mínimo | Saldo de R$ 50, base de R$ 100, trava de 20% | Teto de R$ 20, mínimo de R$ 100 para esse valor e saldo projetado de R$ 30 após baixa. Base de R$ 90 comporta até R$ 18. Compra com Cashback gera zero. |
| AC-05, centavos | Saldo de R$ 50, base de R$ 99,99, trava de 20% | Teto de R$ 19,99 e saldo projetado de R$ 30,01 após baixa. |
| AC-07, regra prospectiva | Mudar o percentual de 5% para 8%, mantendo a base em R$ 90 | Pedido pago antes da vigência calcula R$ 4,50, mesmo se chegar atrasado. Pagamento na nova vigência calcula R$ 7,20. |

## Próximas etapas

- E3.2 usa o pagamento observado pela fila, consulta e valida os dados monetários do pedido, vincula a versão ao crédito e grava a concessão idempotente. Confirmar em loja a discriminação dos descontos e a atribuição do resgate antes de usar os campos para conceder crédito. [Admin API de pedidos](https://nuvemshop.dev/docs-api/resources/2026-11/order)
- E3.3 aplica carência e validade ao ciclo do crédito, incluindo referência temporal e fuso. E3.4 trata estornos e limita o total revertido ao crédito original. E5.2 disponibiliza a edição das regras ao lojista. Os valores dos exemplos servem como massa sintética.
- Unitários usam valores e banco simulados. Homologação conjunta inclui executar a V126 no MySQL, conferir bloqueio e histórico sob concorrência e repetir os cenários com a versão e a moeda da loja de desenvolvimento.
