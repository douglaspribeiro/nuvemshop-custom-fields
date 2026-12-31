/**
 * Mensagens que o COMPRADOR le. O idioma vem do servidor no payload de config
 * (campo `locale`, derivado do pais da loja em GET /store): o script roda em Web
 * Worker e nao tem DOM nem navigator para inspecionar.
 */
export type Lang = "pt" | "es";

type Dictionary = {
    personalizeProduct: string;
    personalizationPaused: string;
    livePreviewTitle: string;
    livePreviewImage: string;
    livePreviewGuide: string;
    livePreviewFace: string;
    livePreviewEmptyFace: string;
    livePreviewEmpty: (label: string) => string;
    livePreviewPhoto: {empty: (label: string) => string; emptyOption: (label: string) => string; loading: string; pdf: string; error: string;
        retry: string; wait: string; x: string; y: string; zoom: string; crop: string; rotation: string};
    quantityInvalid: string;
    quantityMin: (min: number) => string;
    quantityMax: (max: number) => string;
    quantityCount: (count: number, max?: number | null) => string;
    quantityRange: (min: number, max?: number | null) => string;
    minSelections: (min: number) => string;
    maxSelections: (max: number) => string;
    selectionCount: (count: number, max?: number | null) => string;
	required: string;
	requiredLegend: string;
	optional: string;
	maxLength: (max: number) => string;
	number: string;
    temporal: Record<"format" | "range" | "day" | "zone", string>;
	select: string;
	pattern: string;
	checkoutTitle: string;
};

const PT: Dictionary = {
    personalizeProduct: "Personalize seu produto",
    livePreviewTitle: "Prévia da personalização",
    livePreviewImage: "Imagem-base da prévia",
    livePreviewGuide: "A prévia é ilustrativa.",
    livePreviewFace: "Face da prévia",
    livePreviewEmptyFace: "Preencha os campos de texto para ver a personalização.",
    livePreviewEmpty: label => `Preencha “${label}” para ver o texto na imagem.`,
    livePreviewPhoto: {
        empty: label => `Envie um JPG ou PNG em “${label}” para ver a imagem na prévia.`,
        emptyOption: label => `Escolha uma opção em “${label}” para ver a imagem na prévia.`,
        loading: "Carregando a imagem…", pdf: "O PDF será enviado à loja para produção.",
        error: "Não foi possível exibir a imagem.", retry: "Recarregar imagem", wait: "Confira a imagem em todas as faces. Aguarde a prévia ou tente recarregá-la antes de comprar.",
        x: "Posição horizontal (%)", y: "Posição vertical (%)", zoom: "Escala (%)",
        crop: "Preencher a área com recorte", rotation: "Rotação (°)",
    },
    quantityRange: (min,max) => max != null ? (min === max ? `Escolha ${max} unidades.` : min > 0 ? `Escolha de ${min} a ${max} unidades.` : `Escolha até ${max} unidades.`) : min > 0 ? `Escolha pelo menos ${min} unidades.` : "",
    quantityInvalid: "Informe quantidades inteiras a partir de zero nas opções disponíveis.",
    quantityMin: min => `Escolha pelo menos ${min} unidades no total.`,
    quantityMax: max => `Escolha no máximo ${max} unidades no total.`,
    quantityCount: (count, max) => max != null ? `${count} de ${max} unidades` : `${count} unidades`,
    minSelections: min => `Selecione pelo menos ${min} opções.`,
    maxSelections: max => `Selecione no máximo ${max} opções.`,
    selectionCount: (count, max) => max != null ? `${count} de ${max} selecionadas` : `${count} selecionadas`,
    personalizationPaused: "A personalização deste produto está temporariamente indisponível. Após a compra, envie as informações de personalização diretamente à loja, informando o número do pedido.",
	required: "Campo obrigatório.",
	requiredLegend: "* Campo obrigatório",
	optional: "(opcional)",
	maxLength: (max) => `Use no máximo ${max} caracteres.`,
	number: "Informe um número válido.",
    temporal: {
        format: "Informe uma data ou hora válida no formato indicado.",
        range: "Informe um valor dentro dos limites permitidos.",
        day: "Selecione um dia da semana permitido.",
        zone: "Escolha um horário que ocorra uma única vez no fuso da loja.",
    },
	select: "Selecione uma opção válida.",
	pattern: "Formato inválido.",
	checkoutTitle: "Itens Personalizados",
};

const ES: Dictionary = {
    personalizeProduct: "Personaliza tu producto",
    livePreviewTitle: "Vista previa de la personalización",
    livePreviewImage: "Imagen base de la vista previa",
    livePreviewGuide: "La vista previa es ilustrativa.",
    livePreviewFace: "Cara de la vista previa",
    livePreviewEmptyFace: "Completá los campos de texto para ver la personalización.",
    livePreviewEmpty: label => `Completá “${label}” para ver el texto en la imagen.`,
    livePreviewPhoto: {
        empty: label => `Subí un JPG o PNG en “${label}” para ver la imagen en la vista previa.`,
        emptyOption: label => `Elegí una opción en “${label}” para ver la imagen en la vista previa.`,
        loading: "Cargando la imagen…", pdf: "El PDF se enviará a la tienda para producción.",
        error: "No pudimos mostrar la imagen.", retry: "Volver a cargar la imagen", wait: "Revisá la imagen en todas las caras. Esperá la vista previa o volvé a cargarla antes de comprar.",
        x: "Posición horizontal (%)", y: "Posición vertical (%)", zoom: "Escala (%)",
        crop: "Rellenar el área con recorte", rotation: "Rotación (°)",
    },
    quantityRange: (min,max) => max != null ? (min === max ? `Elegí ${max} unidades.` : min > 0 ? `Elegí de ${min} a ${max} unidades.` : `Elegí hasta ${max} unidades.`) : min > 0 ? `Elegí al menos ${min} unidades.` : "",
    quantityInvalid: "Ingresá cantidades enteras desde cero en las opciones disponibles.",
    quantityMin: min => `Elegí al menos ${min} unidades en total.`,
    quantityMax: max => `Elegí como máximo ${max} unidades en total.`,
    quantityCount: (count, max) => max != null ? `${count} de ${max} unidades` : `${count} unidades`,
    minSelections: min => `Seleccioná al menos ${min} opciones.`,
    maxSelections: max => `Seleccioná como máximo ${max} opciones.`,
    selectionCount: (count, max) => max != null ? `${count} de ${max} seleccionadas` : `${count} seleccionadas`,
    personalizationPaused: "La personalización de este producto está temporalmente no disponible. Después de la compra, envía la información de personalización directamente a la tienda, indicando el número de pedido.",
	required: "Campo obligatorio.",
	requiredLegend: "* Campo obligatorio",
	optional: "(opcional)",
	maxLength: (max) => `Usá como máximo ${max} caracteres.`,
	number: "Ingresá un número válido.",
    temporal: {
        format: "Ingresá una fecha u hora válida en el formato indicado.",
        range: "Ingresá un valor dentro de los límites permitidos.",
        day: "Seleccioná un día de la semana permitido.",
        zone: "Elegí un horario que ocurra una sola vez en la zona horaria de la tienda.",
    },
	select: "Seleccioná una opción válida.",
	pattern: "Formato inválido.",
	checkoutTitle: "Ítems Personalizados",
};

export function langOf(locale: string | null | undefined): Lang {
	return typeof locale === "string" && locale.toLowerCase().startsWith("pt") ? "pt" : "es";
}

export function messages(locale: string | null | undefined): Dictionary {
	return langOf(locale) === "pt" ? PT : ES;
}
