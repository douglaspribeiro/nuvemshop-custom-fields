# Cashback E2.2 · Seletor e painel

O painel compartilhado da NC-56 identifica o Nuvem Cashback no seletor, no cabeçalho e no menu com ícone de retorno, verde e indicação do aplicativo atual. A entrada também aparece na navegação clássica. O painel mostra a instalação conectada e o resgate desativado.

## Acesso no candidato

- A entrada compartilhada usa a sessão de lojista da NC-56. A URL `/admin/apps/cashback` faz a mesma verificação do seletor e a loja vem dessa sessão.
- Em uma loja que possui somente o Cashback, a autorização OAuth concluída abre uma sessão própria vinculada ao app, loja e geração e redireciona a `/cashback/panel` na origem HTTPS do Cashback. O painel independente não exige cadastro de Campos Personalizados e não oferece navegação aos outros apps. O painel compartilhado e a entrada independente consultam o mesmo entitlement persistido da loja e a instalação vigente (ver [cashback-entitlement.md](cashback-entitlement.md)).
- A instalação do app Cashback deve estar vigente, com leitura de pedidos, e a loja precisa de entitlement ativo (trial, cortesia ou plano). Instalada sem entitlement, a loja vê o paywall no painel e no menu. Reinstalar troca a geração, mas o entitlement é da loja e continua valendo após reautorizar; desinstalar revoga. Outro app e a sessão de operador não concedem acesso.
- A entrada fica desligada por padrão (`CASHBACK_PANEL_ENABLED`). Para a homologação autorizada, o ambiente de teste precisa da instalação própria da E2.1; a primeira instalação abre o trial da loja (`CASHBACK_TRIAL_DAYS`, padrão 14) e lojas já instaladas foram migradas para cortesia legada limitada pela `V153`. A antiga configuração `cashback.panel.test-subscriptions` foi aposentada e é ignorada.

Ainda não há cobrança: cortesia/trial não contratam plano pago, e a fonte de assinatura real segue para a etapa de billing (3b). A entrada independente começa pela autorização OAuth conforme E2.1. Se a sessão expirar, uma nova autorização gera uma nova geração, mas o entitlement da loja preserva o acesso. A abertura embarcada pelo Portal de Parceiros e a prova real seguem para a [homologação conjunta E8.2](https://trello.com/c/CUMzpsk4).

## AC-01 · Homologação cumulativa

1. Numa loja sintética com sessão de lojista, instalação válida e entitlement ativo, abrir o seletor em desktop e celular. Conferir o nome, o ícone, o contraste, o foco por teclado e a indicação de seleção. Alternar de app, abrir a URL direta e recarregar. Repetir o fluxo na interface clássica e conferir as mensagens em PT e ES.
2. Abrir a mesma URL em outra loja, com sessão de operador ou com o entitlement vencido. Conferir que a loja instalada sem entitlement vê o paywall (sem informações de saldo/instalação) e que sessão sem instalação é recusada. Numa falha transitória ao consultar a instalação, conferir o estado de erro na rota e a ausência do link no seletor.
3. Após reinstalar, conferir que a sessão da geração anterior já não permite a entrada, mas que reautorizar restaura o painel sem nova concessão (entitlement é da loja). Registrar loja, app e geração sintéticos e omitir credenciais.
4. Conferir que o painel do Cashback não apresenta o plano de Campos Personalizados e que o resgate permanece desativado. As inscrições de pedidos da AC-01 são verificadas pelo roteiro da E2.3.
5. Em um navegador sem sessão de lojista e uma loja de teste sem outros apps, concluir a autorização do Cashback. Confirmar o redirecionamento para `/cashback/panel`, abrir a URL novamente e verificar que o painel usa apenas a identidade dessa autorização. Repetir com a sessão removida, com autorização de outra geração e em uma origem HTTPS diferente. Conferir o bloqueio sem mostrar informações de outros apps.
