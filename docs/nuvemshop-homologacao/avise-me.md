# Avise-me — instalação e aceite da NC-51

O comprador cadastra um aviso para a variante selecionada. O e-mail é o primeiro canal. Após o cadastro, ele pode ativar o aviso no Chrome ou cancelar o pedido. A inscrição no navegador vale para aquele pedido. A lojista acompanha a demanda por variante, o resultado de cada canal e os chamados do Avise-me.

## Configuração do app próprio

| Campo | Valor no ambiente de revisão |
| --- | --- |
| Página pública e privacidade | `/avise-me` e `/avise-me#privacidade` |
| Entrada no Admin | `/avise-me/admin` |
| Callback OAuth | `/restock/oauth/callback` |
| Escopos para revisão | Leitura de produtos e perfil da loja |
| Script de produto NubeSDK | `/assets/avise-me-sdk.js` |
| Script legado de produto | `/assets/avise-me-legado.js` |
| Suporte | `/support/?app=restock` |
| Privacidade da loja, exclusão de comprador e relatório | `/webhooks/restock/privacidade/loja`, `/webhooks/restock/privacidade/cliente`, `/webhooks/restock/privacidade/dados` |

Use a origem HTTPS desse ambiente em todas as URLs e em `APP_BASE_URL` no build e no servidor. Configure `RESTOCK_CLIENT_ID` e `RESTOCK_CLIENT_SECRET` com as credenciais próprias. A instalação registra os eventos de produto e desinstalação com o token do Avise-me. O retorno pelo Admin autentica a loja com Nexo. Cadastre os webhooks obrigatórios de privacidade no Partner. [Documentação de webhooks da plataforma](https://tiendanube.github.io/api-documentation/resources/webhook)

No piloto pela instalação do Campos Personalizados, acrescente `ID_DA_LOJA:restock` a `FEATURES_ALLOWED`, mantendo as concessões existentes. Disponibilize os artefatos de piloto `/assets/avise-me-nc-sdk.js` e `/assets/avise-me-nc-legado.js` no Partner autorizado. Com as duas instalações, o script do piloto tem preferência para que o formulário apareça uma única vez. Os dois caminhos usam a mesma fila por loja. A reconciliação consulta periodicamente os pedidos pendentes, inclusive quando o evento de produto não chega.

## Canais e retenção

- O e-mail usa o remetente e o SMTP SES de `notifications.ses`. Configure-os no ambiente de revisão antes de habilitar a loja. Um aceite SMTP aparece no painel como **Aceito pelo serviço**.
- O Push opcional no Chrome usa `RESTOCK_PUSH_PUBLIC_KEY` (chave pública P-256 não comprimida, Base64URL), `RESTOCK_PUSH_PRIVATE_KEY` (chave EC privada PKCS#8 DER, Base64 convencional) e `RESTOCK_PUSH_SUBJECT` (contato VAPID, por exemplo um URI mailto). Os dois campos de chave devem corresponder ao mesmo par. A página de ativação precisa estar em HTTPS. O worker recebe um sinal sem conteúdo e consulta o produto correspondente ao pedido antes de exibir a notificação.
- O vínculo de navegador expira em 15 minutos. Um resultado incerto não produz um segundo disparo automático. O serviço tenta novamente quando o provedor Push responde com limitação temporária ou erro de servidor, até quatro tentativas ao todo.
- O padrão técnico do piloto para `RESTOCK_RETENTION_DAYS` é 90. A limpeza diária remove pedidos e solicitações de dados expirados e os registros de e-mail do Avise-me que atingiram o prazo. A área de privacidade no painel apresenta à loja os dados solicitados em um webhook assinado.

## Aceite em loja demo

1. Instalar pelo Partner e reabrir pelo Admin em outra sessão. Conferir o acesso ao painel e ao suporte da mesma loja.
2. Criar Azul M e Azul G. Esgotar as duas, selecionar Azul M e cadastrar um endereço de teste autorizado. Confirmar um único pedido ativo ao repetir o cadastro. Trocar a variante e verificar que a mensagem exibida acompanha a seleção.
3. Ativar o aviso no Chrome, permitir notificações e fechar a aba da loja. Repor somente Azul G. Azul M deve continuar aguardando.
4. Repor Azul M e repetir o evento. Conferir um e-mail e uma notificação, abrir os links e verificar o produto e a variante. Conferir a contagem de pedidos e o histórico no painel.
5. Esgotar novamente. Repetir recusando a permissão, cancelando um segundo pedido e removendo uma variante com pedido pendente. Conferir os estados por canal. Repetir o cenário principal no tema legado e no NubeSDK.
6. Testar a recuperação após um evento perdido, os webhooks de privacidade, as duas ordens de desinstalação na loja com piloto e a separação entre lojas. Guardar as evidências de revisão, a gravação dos fluxos e a decisão do Partner.
