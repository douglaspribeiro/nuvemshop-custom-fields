# Identidade nominal para ajustes de carteira Cashback

O painel usa a instalação ativa para autorizar a consulta da carteira e a edição de regras. O Nexo identifica a loja autenticada e o OAuth do Cashback identifica a instalação. O ajuste exige também uma credencial individual provisionada pelo responsável autorizado. A identidade registrada tem a forma `cashback:<identificador>` e é interpretada junto com o app, a loja e a geração gravados no ajuste. Reserve o identificador para o mesmo operador durante todo o histórico dessa instalação.

## Provisionamento

1. Confirme o operador, sua autorização para ajustar saldo e o app, loja e geração ativos. Habilite `wallet_adjustments` no entitlement da loja somente durante a janela autorizada (ver [cashback-entitlement.md](cashback-entitlement.md)).
2. Gere para cada operador 32 bytes aleatórios com um gerador criptográfico do gerenciador de senhas. Codifique em Base64 URL sem preenchimento, com 43 caracteres. Use chaves independentes, mantenha-as no gerenciador e entregue cada chave exclusivamente ao titular por canal seguro.
3. Calcule o SHA-256 do texto ASCII da chave, em hexadecimal minúsculo e sem acrescentar quebra de linha ao valor. Na configuração protegida da aplicação, preencha `cashback.panel.operators.<loja>.credentials.<identificador>.digest` e `cashback.panel.operators.<loja>.credentials.<identificador>.valid-until` com um instante UTC. Use identificadores de até 48 caracteres, começando por letra minúscula ou dígito e usando apenas minúsculas, dígitos, hífen e sublinhado. A configuração guarda somente o resumo SHA-256 e o vencimento. A aplicação rejeita resumos duplicados na mesma instalação.
4. Com a sessão da loja aberta em HTTPS, o operador entra na seção de ajustes com seu identificador e sua chave. O acesso nominal dura no máximo 15 minutos, limitado também pelo vencimento da credencial e da autorização da instalação. O operador pode encerrar somente sua sessão de ajuste. A consulta e as regras continuam disponíveis nessa sessão da loja.

## Proteções e recuperação

- O formulário de entrada, saída e ajuste exige o token CSRF da sessão da loja. Entrada e saída renovam o identificador da sessão e o token CSRF. Cada formulário de ajuste fica vinculado ao acesso nominal que o gerou.
- A entrada confirma a chave e o identificador provisionados para a loja, com entitlement ativo e ajustes habilitados. O app confere a geração vigente, o entitlement, o vencimento e a versão da credencial nas próximas requisições. Uma sessão que apenas identifica a loja não autoriza ajustes. A entrada aceita cinco tentativas por sessão em um minuto. Esse limite é por sessão, sem contagem global distribuída. A chave deve ser aleatória e ter 256 bits.
- Em perda ou suspeita de compartilhamento, remova a credencial da configuração efetiva em todas as instâncias, gere outra chave e provisione-a para o mesmo identificador. A troca invalida sessões de ajuste vinculadas à chave anterior nas instâncias que já aplicaram a configuração. Em revogação do operador, retire a entrada; em reinstalação, confirme de novo os operadores antes de provisionar novas chaves para a geração nova.
- O registro de ajuste e o movimento do saldo são gravados na mesma transação. Repetir a solicitação original não cria outro ajuste. Use um novo ajuste justificado para corrigir um ajuste anterior. A V144 bloqueia `UPDATE` e `DELETE` na tabela de auditoria. O usuário Flyway precisa de permissão `TRIGGER`. Confirme a aplicação das migrations no MySQL da homologação autorizada.
- O responsável autorizado provisiona e revoga as credenciais fora do painel. O fluxo não cria contas por autocadastro e não envia recuperação por e-mail.

[Identificação de loja no Nexo](https://tiendanube.github.io/devhub-apps/en/docs/applications/native/) · [Gerenciamento de sessões HTTP](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html)
