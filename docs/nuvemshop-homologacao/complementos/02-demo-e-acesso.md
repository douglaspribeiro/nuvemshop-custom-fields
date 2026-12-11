# Vídeo de demonstração e acesso à loja

## Dados para entregar à equipe de homologação

| Informação | Preenchimento antes do envio |
| --- | --- |
| URL do Admin da loja demo | `[URL do Admin]` |
| URL da vitrine | `[URL pública da loja]` |
| URL do produto de teste | `[URL do produto principal]` |
| Aplicativo no Admin | Complementos de Produto |
| Autorização do app | `https://www.nuvemshop.com.br/apps/<id-do-app>/authorize` |
| Vídeo de demonstração | `[link com acesso para revisão]` |
| Acesso à demo | `[instruções de acesso e validade]` |

O aplicativo usa a sessão da Nuvemshop. Demonstre a primeira entrada e a reabertura pelo Admin. Informe na entrega como acessar a loja e compartilhe eventuais credenciais de teste pelo canal privado indicado pela equipe.

## Roteiro para gravar depois da validação

1. **Instalação.** Parta da autorização da Nuvemshop. Selecione a loja demo, mostre as permissões e autorize. Abra Complementos pelo Admin e confirme que a sessão entra direto em Ofertas.
2. **Configuração.** Em Nova oferta, selecione uma agenda como produto principal e vincule um passante já cadastrado. Salve e ative a oferta. Confira a situação da instalação e as permissões em Configurações.
3. **Vitrine.** Abra a página da agenda em uma loja que tenha apenas Complementos instalado. Mostre o extra opcional, selecione duas unidades e confirme a composição no carrinho. Confira preço unitário, quantidade e subtotal. Repita sem selecionar o extra e confira que o carrinho contém apenas a agenda.
4. **Pedido.** Conclua uma compra de teste e abra o pedido no Admin. Mostre as linhas da agenda e do passante. Confira os preços e as quantidades.
5. **Suporte.** Abra Ajuda e suporte por dentro de Complementos. Envie um chamado de teste e confirme o registro com a identificação do app no atendimento.
6. **Desinstalação e reinstalação.** Remova o app da loja demo, confira a retirada da oferta da vitrine e reinstale pela Nuvemshop. Mostre a reabertura do painel e confira a configuração e a oferta antes de encerrar a gravação.

## Validação complementar

- Em loja com apenas Complementos, validar a compra com o SDK ativo e com o legado como fallback onde a Nuvemshop o disponibilizar. Verificar que, com ambos configurados, só uma implementação exibe a oferta e inclui o extra.
- Conferir desktop e celular, complemento sem estoque e clique repetido no botão de compra.
- Em loja de teste com os dois apps, confirmar uma única oferta e uma única inclusão por compra. Validar cada sentido de desinstalação e a continuidade da instalação remanescente.
- Registrar versão, tema, data e ID do pedido de teste. Usar dados de demonstração na gravação.

Referência [Requisitos do vídeo e do acesso à demonstração](https://nuvemshop.dev/apps/publish/homologation/requirements).
