# Cashback E2.2 · Seletor e painel

O painel compartilhado da NC-56 identifica o Nuvem Cashback no seletor, no cabeçalho e no menu com ícone de retorno, verde e indicação do aplicativo atual. A entrada também aparece na navegação clássica. O painel mostra a instalação conectada e o resgate desativado.

## Acesso no candidato

- A entrada usa uma sessão de lojista do painel compartilhado. A URL `/admin/apps/cashback` faz a mesma verificação de acesso usada pelo seletor. A loja vem da sessão.
- A instalação do app Cashback deve estar vigente, com leitura de pedidos. O acesso exige uma assinatura sintética para o mesmo ID de app, loja e geração, dentro da vigência. A revogação, a troca de loja ou a reinstalação invalidam o acesso anterior. Outro app e a sessão de operador não concedem acesso.
- A entrada fica desligada por padrão. Para a homologação autorizada, o ambiente de teste precisa da instalação própria da E2.1 e da configuração de uma assinatura sintética. Exemplo com identificadores fictícios e validade futura em relação à prova:

```yaml
cashback:
  panel:
    enabled: true
    test-subscriptions:
      991:
        client-id: "721"
        generation: 1
        valid-until: "2027-01-31T23:59:59Z"
```

A configuração de teste não contrata um plano. A fonte de assinatura real é a E7.2. A entrada independente no painel de Parceiros e a operação com lojas reais seguem para homologação autorizada. A instalação OAuth continua com registro e autorização próprios, conforme E2.1.

## AC-01 · Homologação cumulativa

1. Numa loja sintética com sessão de lojista, instalação válida e assinatura de teste vigente, abrir o seletor em desktop e celular. Conferir o nome, o ícone, o contraste, o foco por teclado e a indicação de seleção. Alternar de app, abrir a URL direta e recarregar. Repetir o fluxo na interface clássica e conferir as mensagens em PT e ES.
2. Abrir a mesma URL em outra loja, com sessão de operador ou com a autorização de teste vencida. Conferir que o seletor oculta o Cashback e que a rota recusa o acesso sem mostrar informações da instalação. Numa falha transitória ao consultar a instalação, conferir o estado de erro na rota e a ausência do link no seletor.
3. Após reinstalar, conferir que a autorização da geração anterior já não permite a entrada. Usar a autorização sintética da nova geração e confirmar a volta da entrada. Registrar loja, app e geração sintéticos e omitir credenciais.
4. Conferir que o painel do Cashback não apresenta o plano de Campos Personalizados e que o resgate permanece desativado. As inscrições de pedidos da AC-01 são verificadas pelo roteiro da E2.3.
