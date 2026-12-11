# Contas nominais do backoffice

| Perfil | Acesso |
| --- | --- |
| Admin | Operações existentes, modo loja, gestão das contas e auditoria. |
| Suporte | Lista, filtros, histórico e anexos dos chamados do Campo Personalizado. A tela usa apenas o ID da loja. |

Cada login dura até oito horas e expira após 30 minutos de inatividade. Redefinir senha, mudar perfil ou situação e revogar sessões invalida a versão de acesso nas próximas requisições. Sair encerra a sessão do operador naquele navegador.

## Provisionamento e recuperação

A primeira versão com contas nominais deixa as credenciais compartilhadas sem efeito. Agende a aplicação da V109 e o provisionamento em homologação, em janela controlada. Prepare um Admin nominal e confirme o canal restrito de recuperação antes de retirar as credenciais legadas do ambiente. A aplicação fica com o acesso de operador fechado se nenhuma conta for provisionada.

1. No terminal restrito de recuperação, use o Java da aplicação e as classes compiladas do candidato. Digite a senha nominal longa quando o terminal pedir. Use um gerenciador de senhas e proteja a saída como material de credencial.

   ```bash
   java -cp target/classes br.com.nuvemcustomfields.backoffice.OperatorPasswords nome.operador
   ```

2. Pelo canal administrativo do banco, use parâmetros vinculados para o nome nominal normalizado e o hash gerado. Na mesma transação, faça o provisionamento inicial e a auditoria. Use este caminho para a primeira conta após confirmar que ainda não existe um Admin. Nas operações seguintes, use a tela Operadores.

   ```sql
   INSERT INTO backoffice_operators (username, password_hash, role)
   VALUES (?, ?, 'ADMIN');

   INSERT INTO backoffice_operator_audit (operator_id, action, target, outcome)
   VALUES (NULL, 'OPERATOR_BOOTSTRAP', CONCAT('operator:', LAST_INSERT_ID()), 'SUCCESS');
   ```

3. Se o Admin perder a credencial e nenhum outro Admin puder redefini-la, confirme a identidade pelo canal restrito, registre o responsável e a autorização no controle de incidente e gere um novo hash para a conta. Na mesma transação, bloqueie a linha pelo ID confirmado, confira o perfil ativo, atualize exatamente uma linha e registre o alvo. Vincule o ID verificado nas três instruções. Se não for um Admin ativo ou a atualização não afetar uma linha, reverta a transação e acione o responsável pela recuperação.

   ```sql
   SELECT id FROM backoffice_operators
   WHERE id = ? AND role = 'ADMIN' AND active = TRUE FOR UPDATE;

   UPDATE backoffice_operators
   SET password_hash = ?, access_version = access_version + 1
   WHERE id = ? AND role = 'ADMIN' AND active = TRUE;

   INSERT INTO backoffice_operator_audit (operator_id, action, target, outcome)
   VALUES (NULL, 'OPERATOR_RECOVERY', CONCAT('operator:', ?), 'SUCCESS');
   ```

   O limite de tentativas ainda vigente expira automaticamente. Confirme o login novo e a recusa da sessão e da senha anteriores. O responsável de operação define a retenção da auditoria antes do corte.

## Homologação do candidato

1. Em HTTPS, confirme o acesso nominal do Admin e de Suporte em navegadores separados. Antes de provisionar o Admin, confira que a autenticação fica fechada com a tabela vazia. Confira que uma sessão antiga com login compartilhado perdeu acesso.
2. Crie chamados sintéticos no Campo Personalizado e em outro app, com anexos em dois chamados diferentes. Como Suporte, filtre por situação, assunto e ID. Compare a lista, o detalhe e a ausência de plano, atalhos de lojista, respostas e gestão. Por URL direta, confirme a recusa para outro app, anexo de outro chamado, escrita, relatórios, cobrança, modo loja, exportação e gestão de contas.
3. Como Admin, confira leitura e resposta no suporte existente, relatórios e modo loja. Confira que uma escrita com origem diferente é recusada. No proxy de homologação, confira que apenas o próprio proxy fornece os cabeçalhos encaminhados e que formulários e AJAX do backoffice enviam `Origin` ou `Referer` da própria origem.
4. Abra a mesma sessão de Admin em duas instâncias com JDBC compartilhado e entre no modo loja. Revogue em outro Admin. Na requisição seguinte a cada instância, confira que o acesso termina, incluindo modo loja. Na mesma sequência, autentique um lojista por OAuth/Nexo e confira que o contexto legítimo continua disponível.
5. Confira respostas genéricas e limitação por usuário e origem, expiração por inatividade e duração total, logout e recuperação de Admin. Na auditoria, localize o acesso por `ticket:<id>` e a mudança de operador por `operator:<id>` e a alteração de flag por `flag:<chave>`. Confira horário, ator e resultado.
6. Use apenas um candidato de reversão compatível com contas nominais e sessões revogadas. A validação e o corte dependem de autorização própria.

## Flyway

V109 é aditiva. Antes da integração, confira o histórico e os checksums das versões aplicadas e a numeração dos PRs concorrentes. A V98 de produção concorre com a de instalações de Complementos. A V100 de prévia concorre com a de Avise-me. As referências locais também contêm V96 com preferência de interface e campos temporais, V97 com anexos e personalização por variante e V99 com app do chamado e deduplicação de e-mail. Confirme se essas versões ainda concorrem nos candidatos que entrarem na integração. Preserve nomes e checksums dos scripts já aplicados.
