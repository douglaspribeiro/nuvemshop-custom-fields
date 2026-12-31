# BAL-01 spike de plataforma (RC-3.4.0-a)

O desenho manda spike primeiro, com lojas descartáveis BR/ES-MX. **Este marco não tinha
lojas descartáveis nem credenciais**, então o spike ao vivo **não foi executado** — nada
abaixo é evidência de API real. O que foi feito: fundação + captura/download atrás de
flags desligadas, com o adaptador desenhado para não presumir as respostas do spike.
Ligar captura real antes deste spike é proibido pelo desenho (§8).

## Perguntas que o spike precisa responder (lojas descartáveis BR e ES-MX)

| # | Pergunta | Por que importa | Premissa atual do código |
|---|---|---|---|
| 1 | Variantes/fotos vêm embutidas na listagem de produtos em escala, ou é N+1? | Loja grande: ~60–90 chamadas com bulk × ~20 mil sem | N+1 (`/products/{id}/variants`, `/images`), rate-limit por loja |
| 2 | Rate limit real, formato do 429 e `Retry-After` | Pausa/retomada do job | 429 tipado com Retry-After; sem header, pausa 60 s |
| 3 | `updated_at` existe e muda em toda escrita, por entidade? | Revisão sintetizada | `updated_at + hash(fields/links)` |
| 4 | Escopos `write_products/read_content/write_content/read_coupons/write_coupons` aprovados no Partner? | Captura completa e restore | Captura declara parcial sem escopo; escopo global não foi alterado |
| 5 | Upload de foto: base64 × URL, transformação do CDN, URL nova | Restore de imagem parcial | Não implementado (restore é RC-3.4.1) |
| 6 | DELETE existe e é seguro por entidade? | Undo de recriados | Assumido que não; undo não apaga |
| 7 | POST de produto gera variante automática reconciliável como? | Restore de produto/variante | Núcleo já modela; transporte não escreve |
| 8 | Estoque por local, preço/estoque em lote, SKU ambíguo | Cobertura honesta | Campos modelados; estoque opt-in no restore |
| 9 | Handle/código duplicado: erro, sufixo ou sobrescrita? | Conflito de chave natural | `inspect` conservador: sem prova, guard nulo → CONFLICT |
| 10 | Paginação: Link header confiável em todas as coleções? | Cursor de captura | Link `rel=next`, fallback página cheia |

## Roteiro mínimo do spike ao vivo

1. Semear catálogo BR e ES-MX com colisões propositais (handle, SKU, código de cupom).
2. Capturar com as flags ligadas só para a loja descartável; registrar chamadas por
   entidade, tempos, 429 forçado e retomada por cursor.
3. Conferir manifesto × loja (contagens, hash de mídia, campos localizados).
4. Baixar export cifrado, abrir com a senha, conferir assinatura; senha errada recusa.
5. Registrar método/rota/escopos/limites por operação e mercado neste arquivo,
   separando comprovado × parcial × indisponível.

## Decisões já tomadas (João, 2026-12-31)

- Restore **best-effort** com preview/diff, snapshot pré-restore (undo), restore por
  item e reinspeção, assumindo a janela sem CAS com confirmação explícita do lojista.
- **Download cifrado com senha do lojista já na v1.**
- **Importação em loja nova é v1.1** (migração assistida), fora deste marco.
- Backup de infraestrutura do MySQL é do João e fica fora desta tarefa.
