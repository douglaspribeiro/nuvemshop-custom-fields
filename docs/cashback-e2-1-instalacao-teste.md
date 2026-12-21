# E2.1 · Instalação de teste do Nuvem Cashback

A instalação inicia em `<origem HTTPS>/cashback/install`. Esse endereço gera um link de autorização oficial com o ID do app Cashback e um estado de uso único. O retorno cadastrado para o app privado deve ser `<mesma origem HTTPS>/cashback/oauth/callback`. Abra o endereço inicial no navegador em que o lojista fará a autorização. O cookie temporário é necessário durante os cinco minutos da tentativa. Depois de um erro ou expiração, abra novamente o endereço inicial.

## Configuração do ambiente de prova

| Variável | Valor esperado |
| --- | --- |
| `CASHBACK_OAUTH_ENABLED` | `true` durante a prova autorizada. O padrão é `false`. |
| `CASHBACK_OAUTH_PUBLIC_ORIGIN` | Origem HTTPS do candidato, sem caminho. Exemplo sintético `https://cashback.example.test`. |
| `CASHBACK_OAUTH_CLIENT_ID` e `CASHBACK_OAUTH_CLIENT_SECRET` | Credenciais próprias do app privado Cashback no Portal de Parceiros. |
| `CASHBACK_OAUTH_EXPECTED_SCOPES` | Lista separada por vírgulas dos escopos mínimos configurados para a prova no Portal. Vazio espera uma resposta com `scope` vazio. A falta do campo ou escopos diferentes interrompem o registro. |
| `CASHBACK_OAUTH_TOKEN_KEY` | Chave aleatória dedicada de 32 bytes, fornecida em Base64 pelo gestor de segredos do ambiente. Preserve a chave associada aos tokens armazenados. |

Use o proxy HTTPS confiável do ambiente, com o host e a porta externos encaminhados à aplicação. Os logs de acesso do proxy para essas rotas devem excluir os parâmetros de consulta. A origem, as URLs no Portal, os escopos e credenciais são preparados pelo responsável autorizado em ambiente de prova. O usuário precisa apenas abrir o link de instalação e autorizar na loja de desenvolvimento. O ID da loja sai da resposta OAuth. [Autenticação da Nuvemshop](https://nuvemshop.dev/en-US/api/authentication)

## Evidência de instalação

A migração V124 cria as tabelas exclusivas da E2.1. A confirmação de instalação significa que o retorno foi validado, o código foi trocado e a transação gravou a instalação. Em evidência sanitizada, registre ID do app, ID da loja, escopos, horário e geração. Uma reinstalação atualiza a mesma combinação de app e loja, substitui o token e incrementa a geração. O token é cifrado com autenticação e vinculado ao app e à loja. Após falha de troca ou confirmação, inicie outra tentativa. A renovação do token ocorre no provedor, de modo que a credencial anterior pode estar inválida mesmo em caso de falha na gravação local.

A prova deve conferir instalação nova, repetida e reinstalação na loja de desenvolvimento BR. Confirme a independência de outra instalação na mesma loja e a rejeição de um retorno repetido ou iniciado em outro navegador. Antes de aplicar a V124, confira a sequência Flyway com as migrações das demais entregas. A V124 no MySQL e o retorno de navegador com o app privado precisam de homologação. A prova de checkout e a habilitação do resgate têm critérios próprios.
