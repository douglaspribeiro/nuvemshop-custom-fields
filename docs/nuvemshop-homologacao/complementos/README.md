# Homologação de Complementos de Produto

Versão inicial do app próprio para a Nuvemshop. O fluxo proposto permite vincular um produto do catálogo como complemento opcional e comprar os dois itens em linhas separadas. A versão de revisão usa as telas Ofertas, Nova oferta, Configurações e Ajuda e suporte.

## Material de revisão

1. [Diagrama de sequência e permissões](01-diagrama-e-escopos.md)
2. [Roteiro do vídeo e instruções de acesso à demo](02-demo-e-acesso.md)
3. [Descrição da ficha, FAQ e guia de instalação](03-ficha-e-faq.md)

## Dados para o Partner Portal

Substitua `<origem-https>` pelo endereço público efetivamente usado no ambiente de revisão.

| Campo | Valor ou decisão |
| --- | --- |
| Nome do app | Complementos de Produto |
| Landing page | `<origem-https>/complementos/` |
| Política de privacidade | `<origem-https>/complementos/privacidade/` |
| Redirecionamento OAuth | `<origem-https>/complements/oauth/callback` |
| URL de login, se solicitada | `<origem-https>`, acompanhada da URL e das instruções de abertura pelo Admin da loja demo |
| Preferências | `<origem-https>/admin/apps/complements/settings` para sessão aberta pelo Admin. Validar a abertura no fluxo de revisão |
| Suporte | `<origem-https>/support/?app=complements` e e-mail de atendimento confirmado |
| Script NubeSDK da vitrine | `<origem-https>/assets/complementos-produto-sdk.js`, com **Uses Nube SDK** ativo |
| Script legado da vitrine | `<origem-https>/assets/complementos-produto-legado.js`, como fallback onde a plataforma o disponibilizar |
| Instalação de teste | `https://www.nuvemshop.com.br/apps/<id-do-app>/authorize` |
| App, país, cobrança e contatos | Confirmar ID do app, países de lançamento, modalidade por país e contatos de suporte. Gratuito é a proposta para esta versão |

No servidor de revisão, configure `APP_BASE_URL`, `COMPLEMENTS_INSTALLATION_CLIENT_ID`, `COMPLEMENTS_INSTALLATION_CLIENT_SECRET`, `LEGAL_OPERATOR_NAME` e `SUPPORT_EMAIL`. Use as credenciais de Complementos nos dois campos da instalação. A instalação registra o evento `app/uninstalled` em `/webhooks/complements`. Registre as URLs dos webhooks de privacidade no Portal após implementar e testar os respectivos handlers.

## Conferência antes da submissão

- [ ] Publicar os dois bundles de vitrine do app próprio e cadastrar os scripts na Nuvemshop. Gere ambos com o build do frontend usando `APP_BASE_URL` do ambiente de revisão. Confirme a associação dos scripts à loja demo e a disponibilidade do legado para um app novo.
- [ ] Validar uma compra em loja com apenas Complementos em cada modo de vitrine disponível. Quando os dois scripts forem carregados, confirmar uma única oferta e uma única inclusão do complemento.
- [ ] Validar OAuth e reabertura pelo Admin na loja demo. Conferir permissões autorizadas, reinstalação e convivência com Campos Personalizados.
- [ ] Implementar e configurar os três webhooks de privacidade do app próprio. Confirmar o responsável legal, o contato e o texto da política publicada.
- [ ] Preencher e revisar os dados da ficha por país. Preparar o ícone e as imagens nas dimensões indicadas pelo Portal, usando capturas da versão demonstrada.
- [ ] Gravar o vídeo com os fluxos aprovados, preencher os dados da demo e transferir a FAQ para o modelo oficial.
- [ ] Em **Dados básicos**, habilitar **Loja de Aplicativos** e solicitar homologação. Após o retorno da Nuvemshop, enviar os artefatos e completar os dados de publicação.

Fontes oficiais disponíveis na [visão geral da homologação](https://nuvemshop.dev/apps/publish/homologation/overview), nos [requisitos da avaliação](https://nuvemshop.dev/apps/publish/homologation/requirements) e nos [requisitos de publicação](https://nuvemshop.dev/apps/publish/app-publication/requirements).

Referências para os scripts de vitrine [Coexistência durante o rollout](https://nuvemshop.dev/apps/nube-sdk/after-migration) e [Perguntas frequentes do NubeSDK](https://nuvemshop.dev/apps/nube-sdk/faq).
