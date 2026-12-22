# BAL-01 | Contratos de backup e restauração

A prova local exercita captura e restauração em Java 25 com dados fictícios de Brasil e México (PT-BR/BRL e ES-MX/MXN). O módulo fica em `br.com.nuvemcustomfields.backup`. O México representa o recorte em espanhol neste ensaio. O aceite externo permanece **previsto** por país, entidade e operação.

- `BackupPlatform` representa a instalação efetiva e as operações da plataforma. IDs externos são textos opacos. Plataforma, app, loja, geração da instalação e mercado delimitam a captura e a restauração.
- `BackupCapture` registra versão, data, contagens, campos, vínculos, URLs e SHA-256 dos arquivos. Interrupções impedem o uso do snapshot até a retomada. Uma captura pode finalizar com cobertura parcial ou entidades indisponíveis.
- `BackupRestore` apresenta o estado atual e a versão desejada antes da confirmação. A atualização exige um alvo verificado. A recriação exige ausência verificada. Cada gravação exige comparar atomicamente a revisão ou ausência do destino, as revisões dos vínculos e a ocupação de handles, SKUs ou códigos aplicáveis. Após releitura, o fluxo registra o ID e a URL observados e usa o novo ID para preparar a próxima dependência.
- `NuvemshopBackupContract` registra rotas documentadas e escopos candidatos. A documentação consultada não demonstra proteção atômica por operação. A configuração derivada desses contratos mantém a escrita indisponível.

A prova usa uma implementação fictícia da interface em memória, que simula uma plataforma com proteção de concorrência. A captura e a operação de restauração mantêm seus estados na instância do ensaio. A persistência para retomada após reinício e o adaptador de transporte real são etapas posteriores. Nenhum componente web, job ou cliente HTTP é habilitado por este código.

## Matriz BR e ES-MX

| Entidade | Leitura e escrita modeladas | Cobertura a confirmar na API |
| --- | --- | --- |
| Categoria | Nome, descrição, handle e vínculo com a categoria pai. Produtos apontam para a categoria de destino. | Ordem efetiva entre irmãs, efeito em URLs e indisponibilidade em ciclos de hierarquia. |
| Produto | Nome, descrição, handle, visibilidade e categorias. Atualização por ID e recriação com releitura. | URL pública e redirecionamento, variantes geradas automaticamente e efeito em cascata ao retirar o original. |
| Variante | SKU, atributos, preço, estoque, produto e referência à foto. Reconciliação de variante automática em rota simulada. | Garantia para atualização individual, SKU ambíguo, associação da foto, estoque por local e limites de preço/estoque em lote. |
| Foto de produto | Binário, hash, posição e vínculo com o produto. O ID observado pode mudar. | URL efetiva, associação com variante e eventual transformação pelo CDN. Um binário diferente é relatado como parcial. |
| Página | Nome, conteúdo e handle. Colisão impede a confirmação. | URL efetiva. A API documenta páginas sempre publicadas, portanto o contrato não considera visibilidade gravável. |
| Cupom | Código, tipo, valor, vigência, teto de uso e referências elegíveis. O contador histórico de usos fica fora da restauração. | Restrições por produto/categoria, vigência por fuso e política de código duplicado. |
| Foto de categoria | Cenário admite leitura, arquivo, hash e vínculo com categoria quando o adaptador fictício anuncia essa cobertura. | Rota, leitura e escrita efetivas. O contrato Nuvemshop retorna indisponível. |
| Campo personalizado nativo | Cenário admite valor e vínculo com proprietário recriado quando o adaptador fictício anuncia essa cobertura. | Definição, leitura, escrita, vínculo, entidades, escopos e restrições. O contrato Nuvemshop retorna indisponível. |

Escopos candidatos: `read_products` / `write_products` para catálogo, `read_content` / `write_content` para páginas e `read_coupons` / `write_coupons` para cupons. Registrar os escopos concedidos por instalação na prova externa. [Produtos](https://tiendanube.github.io/api-documentation/resources/product) · [Variantes](https://tiendanube.github.io/api-documentation/resources/product-variant) · [Fotos](https://tiendanube.github.io/api-documentation/resources/product-image) · [Categorias](https://tiendanube.github.io/api-documentation/resources/category) · [Páginas](https://tiendanube.github.io/api-documentation/resources/page) · [Cupons](https://tiendanube.github.io/api-documentation/resources/coupon)

## Reexecutar

```sh
mvn25 -B -ntp -Dtest=BackupContractTest test
```

A matriz parametrizada percorre leitura, atualização e recriação das seis entidades principais em ambos os mercados. Há casos adicionais para escopo e disponibilidade, isolamento, ID opaco de outra plataforma, reentrega, paginação, interrupção, integridade, espera de `429` e reconciliação de resposta perdida. As simulações de concorrência alteram o destino, a categoria vinculada ou o dono de uma chave tanto antes da releitura quanto entre a releitura e a escrita. A condição precisa recusar sem sobrescrever os itens alterados.

Para homologação autorizada, usar lojas descartáveis A e B em cada mercado, com instalações diferentes e aliases iguais. Registrar método e rota, versão da API, escopos, limites e identificador sanitizado da resposta. Registrar o resultado de releitura, IDs, URL pública e vínculos, inclusive de dependentes. Delimitar o que é comprovado, parcial ou indisponível por operação e mercado. [Roteiro e critérios da BAL-01](https://github.com/douglaspribeiro/roadmap/blob/main/produtos/backup-automatico-loja/roadmap.md) · [Card BAL-01](https://trello.com/c/ZPgdDxLE)
