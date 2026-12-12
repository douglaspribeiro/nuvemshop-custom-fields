# Auditoria da jornada do lojista

A coleta da NC-32 usa a tabela `user_journey_audit`, criada pela migration V63. A NC-46 acrescenta uma rotina de retenção desligada por padrão.

## Eventos registrados

A navegação e as ações que chegam aos controllers de `/admin/**`, `/oauth/callback` e suporte autenticado são interceptadas automaticamente: entrada OAuth/Nexo, início, dashboard, ajuda, produtos, editor de campos, onboarding/aplicação de template, criação/edição/exclusão de campos, remoção da configuração do produto, estilo, planos, checkout/upgrade/cancelamento, imagens enviadas, sugestões e tickets/mensagens de suporte. Leituras de imagens e polling `/admin/billing/status` são excluídos para não registrar tráfego automático como intenção do lojista.

O evento contém loja, UUID de jornada independente do identificador real da sessão, ator (`MERCHANT` ou `OPERATOR` no modo loja do backoffice), ação `Controller.metodo`, rota parametrizada, método HTTP, IDs de produto/campo quando disponíveis, plano escolhido válido, data de início e fim, resultado e HTTP status. Não armazena URL de checkout, query string, código OAuth, token Nexo, senha, email, IP, user-agent, dados de pagamento, conteúdo do formulário ou mensagem de suporte.

O estado anterior/posterior contém quantidades locais de regras/campos; para ações de um produto, existência da regra, habilitação e IDs/tipos/obrigatoriedade/ordenação dos campos. Textos de labels/opções e valores do comprador não são copiados. Abertura do editor pode criar uma regra vazia: `exists=true` sem campos não comprova configuração concluída, exibição na vitrine ou venda.

Tentativas e conclusão usam transações independentes da operação de negócio. `STARTED` significa sem conclusão registrada; `COMPLETED` significa requisição concluída, não pagamento aprovado ou tarefa comercial concluída; `REJECTED` identifica erro de formulário/flash ou HTTP 4xx; `ERROR` identifica exceção/HTTP 5xx; `ACCESS_REQUIRED` identifica redirecionamento ao acesso embedded. HTTP 200/302 isoladamente não são prova de sucesso de negócio. Falha na auditoria gera aviso técnico sem dados da requisição e não impede o uso do produto; indisponibilidade do banco pode produzir lacunas.

Após OAuth/Nexo, a loja é identificada pela sessão resultante, sem atribuir a ação à loja anterior. Nesses eventos não há estado anterior disponível. Sem identidade de loja não se cria evento. Sessões antigas de lojas já excluídas não recriam auditoria.

## Preservação e exclusão

- Desinstalação (`app/uninstalled`): preserva auditoria.
- Solicitação `store/redact`: preserva auditoria enquanto aguarda a revisão manual existente.
- Ação do operador **Excluir loja**, com as proteções existentes do backoffice: apaga auditoria da loja na mesma transação de exclusão dos demais dados.
- Com a configuração padrão, os eventos permanecem até a exclusão definitiva da loja.

### Retenção por idade (NC-46)

| Classe | Prazo | Exemplos |
| --- | --- | --- |
| Rotina concluída | 30 dias | Visão geral, lista de produtos, ajuda, dashboard, abertura e criação de sessão do painel, verificação de exibição do Rate Box. |
| Importante | 90 dias | Mudanças de configuração, suporte, avaliações enviadas, erros, rejeições e demais ações sem classificação explícita. |
| Pagamento | Sem expiração por idade | Planos escolhidos, cobrança, checkout, assinatura, upgrade, Pix, renovação, estorno, disputa e cupons. A rota e o nome da ação protegem também eventos históricos. |

Os prazos são períodos de 24 horas a partir de `occurred_at`. A rotina calcula os dois cortes em UTC, com precisão de microssegundos. Itens no instante do corte e posteriores são preservados.

A configuração `audit.journey.retention.mode` tem três valores. A instância de processamento em segundo plano executa a primeira rodada uma hora após iniciar. Cada rodada seguinte começa 48 horas após o término da anterior.

| Modo | Efeito |
| --- | --- |
| `OFF` (padrão) | Nenhuma consulta de retenção. |
| `SIMULATE` | Lê até 500 identificadores elegíveis, ordenados por data e ID, e registra os cortes, a quantidade selecionada e o limite. Uma contagem de 500 indica que o lote atingiu o limite. Rodadas de simulação podem contar os mesmos eventos. |
| `DELETE` | Exclui em uma transação somente os IDs selecionados que ainda atendem aos cortes e à classificação. Cada rodada processa no máximo 500 eventos. |

A seleção usa o índice temporal da V63. Se outra execução ou a exclusão definitiva da loja já tiver removido parte do lote, a contagem reflete apenas as linhas efetivamente excluídas. Em falha de banco, a rodada termina, registra o tipo de erro e volta a consultar no próximo agendamento. A exclusão definitiva da loja continua removendo toda a sua auditoria, inclusive eventos recentes.

O log `audit.journey.retention.batch` permite revisar o resultado da simulação pelo corte e pelas contagens, sem registrar eventos ou lojas. As métricas `audit.journey.retention.runs`, `audit.journey.retention.selected` e `audit.journey.retention.deleted` registram resultados de rodadas, seleções acumuladas e exclusões confirmadas. Uma rodada com falha aparece em `audit.journey.retention.failed` e no contador de rodadas com `result=failed`.

A rotina se restringe à tabela da jornada. Revise a simulação antes de ativar `DELETE`.

Na homologação, use eventos sintéticos com idades acima e abaixo dos dois cortes e inclua eventos financeiros mais antigos que 90 dias. Confira a contagem de simulação com os cortes registrados no log. Com mais de 500 elegíveis, a contagem da rodada deve parar em 500.

## Consulta da linha do tempo

```sql
SELECT id, occurred_at, completed_at, journey_id, actor, action,
       route, product_id, field_id, selected_plan, outcome, http_status,
       before_state, after_state
FROM user_journey_audit
WHERE store_id = :store_id
ORDER BY occurred_at, id;
```

Índices por `(store_id, occurred_at, id)` para rastreio e por `occurred_at` para retenção. `occurred_at` é obrigatório e possui default no banco, além da inicialização na entidade.

São observações de requisições ao servidor a partir da implantação, sem retroatividade. Digitação não enviada, fechamento da aba, preview somente no navegador e motivo subjetivo de abandono não são observados. Uma sequência de requisições não informa a razão de quem desistiu sem explicar. Eventos de plataforma, sincronizações e confirmação financeira continuam nos registros e modelos específicos existentes, sem serem atribuídos ao lojista como cliques.

## Validação

Testes MVC usam rotas reais para navegação, rejeição de estilo, criação/edição/exclusão de campos e remoção do produto. Verificam ator operador, ordenação, estado antes/depois, isolamento de dados sensíveis e jornada. Testes de interceptor cobrem OAuth trocando a loja, falhas, acesso exigido, anonimato e exclusão de polling/imagens. Teste transacional verifica sobrevivência ao rollback e preservação de evento com 100 dias; teste de migration executa V63 em H2 MySQL e verifica data automática e loja obrigatória. Teste de ciclo de vida verifica preservação na desinstalação/redact, exclusão manual e sessão antiga após exclusão.

Comando: `mvn -o -q -Dskip.frontend=true test`. Sem alteração visual, commit, push, implantação ou execução de migration em produção nesta etapa.

Resultado final da suíte local: **770 testes, zero falhas, zero erros, 1 ignorado**. Maven terminou com código 0; `git diff --check` passou.

## Tela de consulta no backoffice

Rota: `/backoffice/audit`. Acesso pelo menu **Auditoria** na visão geral ou pelo botão **Auditoria da jornada** no detalhe da loja, já com o ID preenchido.

Filtros combináveis por ID da loja, resultado e autor (lojista/operador). Paginação de 50 eventos, ordenação decrescente por data e ID para desempate, com filtros preservados ao trocar de página. Consulta protegida pela sessão do operador, com `Cache-Control: no-store`, sem gerar novos eventos.

Cada evento mostra data/hora de São Paulo, loja, ação em português, resultado, produto/campo/plano quando registrados e resumo da configuração antes/depois. Os detalhes expansíveis mostram conclusão, jornada, rota, método HTTP, ação técnica e os dados estruturais originais, formatados e escapados. Estados ausentes permanecem explícitos; nenhuma inferência de pagamento, uso da vitrine ou motivo subjetivo é adicionada.

Nenhuma alteração na coleta ou retenção; sem migration nova. Evidências visuais locais em `docs/evidence/audit-ui/`.

Validação da tela: suíte completa com **795 testes, zero falhas/erros, 1 ignorado**; apresentação conferida em Chrome desktop e celular e no estado sem resultados. Sem commit, push ou implantação nesta etapa.
