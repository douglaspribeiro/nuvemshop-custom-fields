# Revisão da RC 2.2.1

A revisão compara a RC com a versão 2.1.0, confrontando os caminhos de código e os testes com o escopo dos PRs. A validação local usa dados sintéticos. O aceite de loja, gateway, armazenamento e operação continua em homologação.

## Entregas

| PR | Resultado da revisão |
| --- | --- |
| #18 · NC-46 | A implementação anterior aplicava 90 dias a todos os eventos e rodava a cada hora. A RC agora separa rotina concluída (30 dias), eventos importantes (90 dias) e pagamentos (sem expiração automática). Primeira rodada após 1 hora, nova rodada após 48 horas e modo padrão OFF. |
| #25 · E16-EVO | Contas nominais são do backoffice interno. Suporte tem leitura dos chamados do Campo Personalizado. Administração, cobrança e alterações exigem perfil Admin, e escritas exigem origem própria. O corte exige um Admin provisionado e o teste de revogação em duas instâncias. |
| #8 · NC-53 | O relatório associa evidências a loja, provedor, ambiente e cobrança. A exportação respeita o mesmo escopo da consulta e identifica lacunas de dados. |
| #24 · NC-53 | A triagem preserva contestações e reembolsos como movimentos individuais. O relatório exibe o histórico disponível sem inferir o desfecho da disputa. |
| #9 · NC-41 | A prévia e o vínculo sintético do Mercado Pago exigem o perfil de homologação local e um banco local. O código fica fora dos perfis de produção. |
| #21 · NC-23 | As opções de cor no SDK mantêm o nome acessível e o estado de seleção, inclusive quando o rótulo visual está oculto. |
| #14 · NC-44 | Os filtros por próxima cobrança ou última sincronização usam limites inclusivos. A listagem e o CSV partilham a seleção, preservam as moedas e deixam explícitas as datas ou valores ausentes. |
| #13 · SYNC-ISSUE P0 | O backoffice distingue uma cobertura parcial de um total consolidado. A atualização só entrega à Produção pedidos obtidos pela própria sincronização. |
| #4 · NC-24/25 | A fila Ultra usa a linha do pedido como identidade. Revisões, imagens, anexos e exportações mantêm o vínculo com a loja e o item. A entrada do lojista usa a sessão já aberta pela Nuvemshop, com acesso à fila condicionado a Ultra. |
| #10 · NC-57 | O upload do comprador aceita HEIC/HEIF, WebP e SVG conforme tipo permitido, valida a estrutura e conserva as restrições do plano. O campo e o editor informam os mesmos formatos aceitos. |
| #15 · NC-28 | A prévia de texto tem sinalizador de homologação e autorização por loja. O painel configura a composição e o SDK lê a configuração da variante selecionada. |
| #16 · NC-28 | Múltiplas faces, estilos e texto curvo preservam os grafemas. A V118 segue a V114 na RC. |
| #6 · NC-61 | A reserva por loja e tipo bloqueia duplicidade concorrente e também vale no transporte. A V119 recupera o histórico de envios. Mensagens deliberadamente por evento e envios manuais mantêm seu comportamento. |
| #7 · NC-62 | A adesão ao Pix agendado valida o estado do checkout. A troca para cartão e a conciliação preservam o vínculo do pagamento e lidam com uma tentativa anterior ainda pendente. |
| #11 · NC-59 | A avaliação pública de cinco estrelas escolhe o destino Nuvemshop BR ou Tiendanube conforme a loja. Os textos em espanhol foram revisados junto com os testes. |
| #12 · NC-60 | Novas adesões ao Pix agendado exigem loja BR. A liberação global fica desativada. O cancelamento da adesão pendente valida a recorrência antes de alterar o estado. |
| #23 · NC-28 | A confirmação registra a composição e os arquivos por item. A Produção confere loja, pedido e linha antes de exibir ou baixar a arte. A V120 e a V121 aplicam o schema depois da V119. |
| #26 · NC-28 | A prévia seleciona a imagem da variante e preserva os nomes e a ordem das faces. |
| #27 · NC-28 | A foto JPG/PNG do comprador entra na composição confirmada. A validação verifica os arquivos de todas as faces antes de confirmar a compra. |
| #28 · NC-28 | As imagens de opções entram na composição com referência ao campo e à variante. A compra também valida as faces que o comprador ainda não abriu. |
| #19 · NC-20 P2 | A condição liga uma seleção a um texto no mesmo produto e escopo de variante. O legado exclui respostas ocultas da compra. A compra SDK ainda bloqueia a configuração condicional quando não consegue correlacionar a solicitação com segurança. A V122 evita a colisão com a V103 existente. |
| #22 · NC-49 | Complementos independentes usam a credencial e as permissões da própria instalação. O webhook verifica o app e revoga a instalação correspondente. A homologação externa precisa confirmar instalação, reinstalação, coexistência e revogação na plataforma. |

## Operação

- Manter `audit.journey.retention.mode=OFF` até conferir a seleção histórica em simulação. Cada rodada considera até 500 eventos. O volume elegível precisa caber na cadência antes de ligar a exclusão.
- Manter `FEATURES_LIVE_PREVIEW_HOMOLOGATION=false` fora do piloto. Em homologação, testar a compra no tema da loja, trocar variante, incluir fotos e opções em várias faces e confirmar dois itens da mesma variante até a impressão e o download da arte.
- Manter `FEATURES_SCHEDULED_PIX_GLOBAL_BR=false`. Validar a adesão, o cancelamento, o callback e a troca de meio de pagamento com a Efí em homologação antes de ampliar o público.
- Manter `field-conditions` fora da lista de lojas autorizadas até validar a compra completa nos temas e nos caminhos SDK aplicáveis.
- Manter `PRODUCTION_OPERATOR_ACCESS_ENABLED=false`. Quem já entra pelo painel da Nuvemshop usa a própria sessão. O plano Ultra continua sendo exigido para a Produção.
- Manter Complementos independentes fora da distribuição geral até a homologação no Partner Portal. Em lojas de teste, conferir que cada instalação usa a credencial e o script correspondentes.
- Antes de promover a RC, comparar o histórico Flyway do destino e provisionar um Admin nominal. O fluxo de recuperação e as permissões do backoffice estão em [Contas nominais do backoffice](../backoffice-operadores.md).
