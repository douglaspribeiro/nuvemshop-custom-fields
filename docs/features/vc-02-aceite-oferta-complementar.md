# VC-02 · Aceite da oferta complementar

O candidato usa o perfil `local-homolog` da VC-01 e os catálogos fictícios BR e AR. O módulo `vitrine-conversao-sdk.js` usa o slot oficial `before_product_detail_add_to_cart`. A compra principal continua sob controle do tema. A oferta envia uma unidade do complemento em uma operação separada, sem substituir a compra original ou enviar preço ao carrinho.

A instalação real requer cadastro próprio no Partner, OAuth com credenciais separadas, `read_products` e integração do catálogo da instalação. O candidato usa fixtures para catálogo, estoque, preço e rotas de produto. Valide o aceite em loja de teste autorizada após ligar a instalação ao catálogo real e substituir as rotas de exemplo pelas URLs do catálogo. Sem esse ambiente, os casos abaixo são roteiro, não evidência de execução. A migration V124 acrescenta referências opcionais ao complemento no rascunho e na versão publicada. Campanhas anteriores permanecem válidas.

## Roteiro para desktop e celular

1. No editor, selecione o produto principal e um complemento do catálogo, informe a mensagem e alterne a prévia entre desktop e celular. Salve e reabra. Confira foto, nome e preço na prévia. Publique, depois troque o complemento no rascunho e confirme que a vitrine continua com a versão publicada. Publique novamente e pause.
2. Em tema com o slot, confirme que a oferta aparece antes do botão de compra. Percorra por teclado no desktop e por toque e leitor de tela no celular. No complemento com variantes, confirme a ausência de seleção inicial, a correspondência entre variante e preço e que a variante sem estoque está ausente.
3. Selecione uma variante, troque-a e clique duas vezes em adicionar. Confira uma unidade da última variante selecionada. Adicione também o produto principal pelo botão nativo e confira que o carrinho e o checkout usam os valores da plataforma. Em falha ou resposta incerta, confira o aviso para revisar a sacola e que o app não dispara nova inclusão automaticamente.
4. Teste uma oferta que exige seleção nativa. Abra a página do complemento pelo link e confirme que o tema permite selecionar e adicionar a variante. Em tema sem o slot, com perfil incompatível ou com a instalação revogada, confirme que a oferta some e que a compra nativa continua disponível. Confira a explicação no editor.
5. Ative a mesma relação no Complementos e confirme que só aparece a oferta existente. Repita com a integração de Campos Personalizados e com Complementos independente. Confirme que outra combinação de produtos segue elegível.
6. Repita em PT-BR e ES. Registre tema, dispositivo, versão do artefato e evidência do carrinho. Registre separadamente os resultados de Partner, aplicação da migration e compatibilidade dos temas do piloto.

[Slots da vitrine](https://nuvemshop.dev/en-US/apps/nube-sdk/slots/storefront-slots) · [Eventos do carrinho](https://nuvemshop.dev/en-US/apps/nube-sdk/events/cart)
