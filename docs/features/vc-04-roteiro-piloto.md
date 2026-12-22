# VC-04 · Roteiro do piloto fechado

## Preparação local

- Use o candidato da VC-04 sobre a VC-03 aprovada no PR #50, commit `276d5e02`. Selecione apenas as lojas fictícias do ambiente local autorizado. Em **Campanhas**, abra **Resultados** de uma campanha e escolha o período no fuso da loja.
- Alterne entre campanhas, produtos e lojas. Confira período vazio, intervalo inválido e ausência de resultados de outra loja. Uma exibição corresponde à primeira renderização da campanha na visita à página. O clique na ação da oferta é contado uma vez por visita. Para a faixa, a navegação confirma o destino publicado e registra o clique com o mesmo identificador em repetições.
- Simule a adição aceita, recusada e um evento alheio. Só a confirmação correlacionada com a variante e a linha da oferta incrementa **Adições confirmadas ao carrinho**. Repetir a confirmação mantém o contador. Bloqueie apenas a rota de medição e confira a ação e o carrinho nativo, inclusive com a oferta nativa de seleção de variantes. Repita com tema sem o espaço necessário.
- Em **Assinatura de teste**, simule solicitação, confirmação, cancelamento e fim do período. Antes de confirmar ou após o término, os resultados e a tela de estado seguem disponíveis e novas publicações ficam bloqueadas. O cancelamento do período ativo preserva a faixa e a oferta até o fim. A simulação local usa um mês de calendário no fuso da loja. A prévia sem assinatura existe apenas nas instalações fictícias.
- A V126 precisa ser aplicada e conferida em MySQL em etapa autorizada. Compare o contador antes e depois de repetir o mesmo identificador e verifique a exclusão dos eventos ao apagar a campanha. Confira em tema real a confirmação de navegação externa dos links da faixa. [Comportamento do Link no NubeSDK](https://nuvemshop.dev/apps/nube-sdk/components/link)

## Critérios do piloto autorizado

| Item | Evidência |
| --- | --- |
| Público | Cinco lojas de moda, acessórios ou cosméticos, com catálogo complementar e campanhas recorrentes, durante 30 dias. |
| Primeira oferta | Pelo menos três das cinco lojas publicam em até 10 minutos no uso acompanhado. Cronometre da abertura do editor até a confirmação da oferta na página do produto. |
| Permanência | Pelo menos três lojas mantêm campanha ativa no dia 14 e no dia 30. Registre as contagens em ambos os marcos. |
| Medição | Exibições, cliques e adições confirmadas aparecem no período correto. Repita os eventos e force a recusa de uma adição. Faça uma compra nativa com a medição indisponível. |
| Desempenho | Compare a mediana de LCP, tempo até o maior conteúdo ficar visível, com e sem o aplicativo na mesma página, tema, dispositivo e condições de rede. A diferença máxima aceita é de 200 ms. Registre as amostras e condições. |
| Resultados observados | Compare ticket médio e adições com a linha de base equivalente de cada loja. Identifique períodos, volume e fonte. Atribuição de vendas exige vínculo verificável com o pedido. |

Referência aprovada de R$ 59 por mês e por loja, sem comissão por venda. A referência de preço não inicia contratação. A seleção de lojas e a ativação do piloto dependem de autorização específica.

## Ativação, desativação, reinstalação e suporte

1. **Ativação.** Quando autorizada, confirme instalação própria no Partner, permissões de catálogo, tema e espaço disponíveis, configuração em PT-BR/ES e isolamento por loja. Valide editor, oferta, faixa e métricas antes de incluir uma loja. Registre a linha de base e confirme a compra nativa.
2. **Desativação.** Pause campanhas, confira a remoção na vitrine e a continuidade da compra nativa. Valide separadamente cancelamento, acesso durante o período pago e fim de acesso. Em desligamento definitivo, confirme a revogação, o descarte previsto de dados e a invalidação da sessão.
3. **Reinstalação.** Na etapa autorizada, verifique que uma nova instalação exige autorização própria e que credenciais e sessões revogadas não voltam a valer. Confira o vínculo da nova instalação com campanhas e métricas conforme a política aprovada. Reconciliar eventual assinatura prévia sem duplicar cobrança é um requisito do provedor. O simulador local de VC-01 rejeita reentrada na instalação fictícia revogada.
4. **Suporte.** Registre loja pelo identificador interno, campanha, horário e fuso, tema, dispositivo, cenário e sintomas. Encaminhe falhas de medição sem incluir dados de compradores ou pedidos. Escale divergência de cobrança ou acesso antes de alterar a assinatura.

## Gates

A aplicação local prepara a assinatura própria e o acesso por instalação com estados simulados. O serviço de cobrança já existente trabalha sobre a assinatura do produto principal identificada por loja e não deve ser acionado para a Vitrine. A integração depende de identificação de produto e preço no provedor aprovado, isolamento do contrato, confirmação de renovação e cancelamento, regras de inadimplência e reinstalação e autorização específica. Partner, MySQL, tema/dispositivo reais, implantação, cobrança e piloto externo permanecem pendentes.
