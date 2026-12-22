# VC-06 · Confiança, informação e captação

No painel local da Vitrine de Conversão, abra **Confiança e informações do produto** e escolha um produto fictício. Cada componente guarda seu rascunho por instalação, produto e tipo. Salve para ver a prévia individual. **Simular publicação** copia o rascunho para a prévia da vitrine. Alterações posteriores aparecem na prévia da vitrine somente após nova simulação. **Desligar na simulação** oculta apenas o componente escolhido.

## Componentes e origem

| Componente | Recorte local | Condição para uso em loja |
| --- | --- | --- |
| Selo e política | Controles independentes, texto da condição e link HTTPS para a fonte. | Conferir que a condição, a política e a comprovação se aplicam ao produto e ao país. |
| FAQ e tabela de medidas | Perguntas expansíveis, tabela em centímetros com cabeçalhos e seleção por produto. | Revisar respostas e medidas com o lojista. Validar layout, teclado e leitura de tabela no tema alvo. |
| Avaliações | Link HTTPS para consultar a origem indicada pela loja, com rótulo fixo. A simulação omite o componente quando falta um endereço válido. | Confirmar um provedor aprovado, vínculo com produto e comprovação da compra antes de mostrar nota, texto de avaliação ou indicação de compra verificada. |
| Cupom e roleta | Rascunhos e prévias separados. Cada um mostra a finalidade, a política de privacidade, o benefício planejado e suas condições. O consentimento e o acionamento aparecem desabilitados na prévia. | Confirmar demanda, provedor, consentimento aplicável, elegibilidade e validade de cada benefício. Autorizar captação e distribuição em etapa própria. |

`MerchantRateBoxService` e a NC-59 atendem o lojista que avalia o aplicativo. A identidade, a nota e o link desse fluxo pertencem à avaliação do aplicativo, portanto ficam nesse contexto. `ActivationEmailJob`, `WinbackCampaignService` e `UpgradeCouponService` tratam comunicação e descontos de assinatura do aplicativo. O fluxo de `restock` coleta contato para aviso de reposição, com outra finalidade. A VC-06 preserva essas integrações e mantém a captação em prévia até a aprovação de um provedor para compradores de loja. Avisos de compra ficam indisponíveis enquanto não houver fonte real aprovada.

## Aceite

1. Em um produto fictício, crie selo, política, FAQ, medidas e fonte de avaliações. Reabra os rascunhos e confira todas as prévias em PT-BR e espanhol. Use conteúdo como texto e confronte as condições com a fonte declarada. Confira que a avaliação é identificada como origem indicada pela loja e que a prévia distingue essa origem de uma compra comprovada.
2. Simule a publicação de dois componentes. Edite um rascunho e confira que a vitrine simulada mantém a versão publicada até nova simulação. Desligue um componente e confira o outro e os registros de outro produto. Verifique sessão, instalação, revisão e expiração do acesso. Aplique a V127 em MySQL apenas na etapa autorizada para verificar chave composta, releitura e exclusão por instalação.
3. Prepare rascunhos de cupom e roleta com finalidades, política e condições diferentes. Confira que os controles de consentimento e benefício ficam desabilitados e que a chamada direta de publicação é recusada. Na etapa real autorizada, teste consentimento positivo e recusa, repetição de tentativa, revogação e minimização de dados. Valide elegibilidade, validade e resgate do benefício na plataforma antes de liberar cada opção.
4. Execute o aceite em temas e dispositivos representativos com teclado e leitor de tela. Compare acessibilidade, impacto na compra e desempenho. O vínculo com Partner, as fontes reais, a demanda por componente e o piloto seguem pendentes.
