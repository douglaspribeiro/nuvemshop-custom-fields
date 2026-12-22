# Cashback E4.1 · Consulta e aplicação no checkout

O widget usa componentes do NubeSDK no slot `after_line_items_price`, disponível no início do checkout nativo e na etapa de pagamento. O bundle `nuvemshop-cashback-checkout-sdk.js` tem entrada própria e segue desativado por padrão. [Slots oficiais de checkout](https://nuvemshop.dev/apps/nube-sdk/slots/checkout-slots)

## O que o comprador vê

- Uma cotação autorizada mostra saldo disponível, valor aplicável ao pedido e saldo após o pagamento, em português para BRL e em espanhol para ARS, MXN, COP e CLP. O exemplo AC-05 usa R$ 50 de saldo, R$ 20 aplicáveis e R$ 30 restantes. Os valores chegam em unidades mínimas da moeda e a exibição respeita a precisão local.
- A aplicação depende do botão **Usar cashback**. Com cupom ativo, o comprador escolhe entre mantê-lo e autorizar a substituição. Se o cupom mudar antes da confirmação, a cotação é atualizada e a decisão é solicitada novamente.
- A área mostra consulta, saldo vazio, pedido inelegível, aplicação em andamento, falha e sucesso. Aplicação em andamento bloqueia cliques repetidos no botão do Cashback. Falha ou demora oferecem nova consulta e mantêm o fluxo nativo da compra disponível. A confirmação só aparece quando o provedor confirma o desconto cotado. Os controles usam botões nativos do SDK, texto visível e avisos de sucesso e falha. [Componentes do NubeSDK](https://nuvemshop.dev/apps/nube-sdk/components/overview)

## Entrada no candidato

- O provedor de consulta e aplicação é simulado apenas nos unitários. O contrato usa referências opacas de loja, carrinho, sessão, moeda e cotação. O provedor autorizado precisa verificar comprador, instalação vigente e carrinho no servidor a cada operação. Retornar ausência de autorização oculta o widget. Identificador de comprador, e-mail e subtotal do navegador ficam fora do contrato de autorização.
- A aplicação deve revalidar a cotação e o cupom atual antes de alterar o carrinho e processar a cotação no máximo uma vez. Antes de exibir uma resposta, o widget relê o estado do checkout e descarta resultados de outra sessão, carrinho, loja, moeda ou comprador, mesmo se o evento de atualização chegar depois. O identificador de comprador do SDK serve apenas para descartar a resposta antiga na interface. A interface só reenvia uma aplicação após nova escolha explícita. Emissão e reserva, recálculo com carrinho alterado e baixa no pagamento seguem respectivamente em E4.2, E4.3 e E4.4.
- A E8.2 vai verificar qual rota funciona em loja, entre cupons e Discounts, e comprovar a identidade do comprador. Os eventos de cupom do SDK preveem confirmações e falhas assíncronas. O candidato não registra scripts no Partner, não emite cupons nem ativa concessão ou resgate. [Eventos oficiais de cupom](https://nuvemshop.dev/apps/nube-sdk/events/coupon)

## Roteiro AC-05 e BR-02 a BR-05

1. Em checkout nativo BR com conta autorizada, conferir os valores de R$ 50, R$ 20 e R$ 30. Repetir com saldo zero, pedido sem valor aplicável e conta sem autorização. A conta sem autorização não vê valores.
2. Aplicar com teclado e conferir que cliques repetidos não duplicam a solicitação. Com cupom preexistente, cancelar a substituição e conferir a permanência do cupom. Repetir confirmando a substituição. Trocar o cupom entre o primeiro clique e a confirmação e conferir que é necessário confirmar novamente.
3. Repetir com falha, atraso e resposta antiga após trocar de conta ou carrinho. Nos unitários, trocar a sessão no SDK antes de entregar o evento de atualização. O checkout segue utilizável e o saldo e a confirmação da sessão anterior ficam ocultos. Conferir também a remoção do widget na confirmação do pedido.
4. Confirmar posição, contraste, ordem de foco, leitura dos valores, confirmação de substituição e anúncios de falha e sucesso com teclado e leitor de tela em desktop e celular. Repetir para os mercados previstos na moeda local, incluindo CLP sem centavos. O ensaio em loja e a efetividade do desconto integram a E8.2.
