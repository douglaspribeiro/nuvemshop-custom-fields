# Diagrama de sequência e permissões

## Instalação, painel e desinstalação

Sequência do backend implementado. A abertura pelo Admin, os escopos efetivamente autorizados e o retorno do webhook precisam ser conferidos na loja demo.

```mermaid
sequenceDiagram
    actor Loja as Lojista
    participant NS as Admin e OAuth Nuvemshop
    participant App as Complementos de Produto
    participant API as Admin API
    participant DB as Banco do app
    Loja->>NS: Instala Complementos e autoriza os escopos
    NS->>App: Callback com código de autorização
    App->>NS: Troca o código usando as credenciais de Complementos
    NS-->>App: ID da loja, token e escopos
    opt Primeira instalação para a loja
        App->>API: Consulta o perfil da loja
        App->>DB: Guarda a identidade da loja
    end
    App->>API: Confere e registra app/uninstalled
    App->>DB: Guarda credencial da instalação de Complementos
    App-->>Loja: Abre Ofertas na sessão de Complementos
    Loja->>App: Seleciona produto principal e complemento
    App->>API: Consulta produtos e variantes com o token de Complementos
    App->>DB: Grava a oferta da loja
    Loja->>NS: Desinstala Complementos
    NS->>App: Envia app/uninstalled assinado
    App->>DB: Remove a credencial de Complementos
```

## Vitrine e pedido

Os bundles próprios consultam `/public/complementos/stores/{storeId}/products/{productId}`. O legado aguarda o SDK e remove sua interface quando a oferta do SDK aparece. Se a loja usa a integração de Complementos pelo Campos Personalizados, essa integração tem precedência. O app próprio também cede a página a produtos com campos de personalização ativos, para preservar o fluxo de compra do Campos Personalizados. O checkout segue o fluxo nativo da Nuvemshop. A compatibilidade do fallback com os temas da loja demo e sua ativação em um app novo ainda precisam ser verificadas.

```mermaid
sequenceDiagram
    actor Cliente as Comprador
    participant SDK as NubeSDK na página do produto
    participant App as Complementos de Produto
    participant API as Admin API de catálogo
    participant NS as Carrinho, checkout e pedido Nuvemshop
    Cliente->>SDK: Abre a página do produto principal
    SDK->>App: Consulta ofertas ativas usando o endpoint do app próprio
    App->>API: Confere dados do complemento no catálogo
    App-->>SDK: Retorna a oferta aplicável
    Cliente->>SDK: Seleciona o extra e informa a quantidade
    SDK->>NS: Solicita inclusão do produto principal e do complemento
    NS-->>Cliente: Mostra os itens em linhas separadas
    Cliente->>NS: Conclui a compra
    NS-->>Cliente: Confirma o pedido com os itens e quantidades
```

## Acesso aos dados

- **`read_products`** é o escopo de catálogo proposto para a V1. Permite consultar os produtos e variantes que a lojista pode vincular.
- **`write_products`** permanece fora do recorte proposto. O complemento precisa existir no catálogo. O checkout e o pedido seguem o fluxo da Nuvemshop.
- Confirmar no Portal as permissões da instalação NubeSDK e do webhook de desinstalação. Conferir o token obtido na loja demo antes de declarar os escopos finais.
- Configurar os webhooks de exclusão da loja, exclusão de dados do consumidor e solicitação de dados do consumidor. Validar assinatura e tratamento por instalação, incluindo uma loja que também usa Campos Personalizados. O efeito de cada solicitação deve refletir os dados e o vínculo a que se refere.

Referência [Autenticação, URLs e escopos](https://nuvemshop.dev/api/authentication).
