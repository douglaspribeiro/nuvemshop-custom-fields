import { describe, expect, it } from "vitest";
import { langOf, messages } from "./i18n";
import { validate } from "../storefront/values";
import type { PersonalizationField } from "./config";

const field = (overrides: Partial<PersonalizationField> = {}): PersonalizationField => ({
	label: "Nome",
	fieldType: "TEXT",
	required: true,
	maxLength: null,
	placeholder: null,
	validationPattern: null,
	propertyName: "nome",
	options: [],
	...overrides,
});

describe("langOf", () => {
	it("trata apenas pt como portugues", () => {
		expect(langOf("pt-BR")).toBe("pt");
		expect(langOf("pt")).toBe("pt");
		expect(langOf("PT-br")).toBe("pt");
	});

	// Loja fora do Brasil e o caso comum na Latam: espanhol e o fallback, nao portugues.
	it("cai em espanhol para qualquer outro locale", () => {
		expect(langOf("es")).toBe("es");
		expect(langOf("es-AR")).toBe("es");
		expect(langOf(null)).toBe("es");
		expect(langOf(undefined)).toBe("es");
	});
});

describe("validate", () => {
	it("usa espanhol quando a loja e da Latam", () => {
		const errors = validate([field()], {}, "es");
		expect(errors[0].message).toBe("Campo obligatorio.");
	});

	it("usa portugues quando a loja e brasileira", () => {
		const errors = validate([field()], {}, "pt-BR");
		expect(errors[0].message).toBe("Campo obrigatório.");
	});

	it("localiza todas as mensagens de validacao", () => {
		const es = messages("es");
		expect(validate([field({ maxLength: 3 })], { nome: "abcdef" }, "es")[0].message)
			.toBe(es.maxLength(3));
		expect(validate([field({ fieldType: "NUMBER" })], { nome: "abc" }, "es")[0].message)
			.toBe(es.number);
		expect(validate([field({ fieldType: "SELECT", options: ["A"] })], { nome: "B" }, "es")[0].message)
			.toBe(es.select);
		expect(validate([field({ validationPattern: "^[0-9]+$" })], { nome: "abc" }, "es")[0].message)
			.toBe(es.pattern);
	});

	it("nao deixa nenhuma mensagem em portugues quando o locale e es", () => {
		const pt = messages("pt-BR");
		const es = messages("es");
		// "Formato inválido." is spelled the same in both languages.
		const portugueseMessages = [pt.required, pt.number, pt.select, pt.maxLength(3)]
			.filter((message) => ![es.required, es.number, es.select, es.pattern, es.maxLength(3)].includes(message));
		const produced = [
			...validate([field()], {}, "es"),
			...validate([field({ maxLength: 3 })], { nome: "abcdef" }, "es"),
			...validate([field({ fieldType: "NUMBER" })], { nome: "abc" }, "es"),
			...validate([field({ fieldType: "SELECT", options: ["A"] })], { nome: "B" }, "es"),
			...validate([field({ validationPattern: "^[0-9]+$" })], { nome: "abc" }, "es"),
		].map((error) => error.message);

		expect(produced.filter((message) => portugueseMessages.includes(message))).toEqual([]);
	});
});

it.each(["pt-BR", "es-AR"])("localizes temporal validation for %s", locale => {
    const text = messages(locale).temporal;
    const date = field({ fieldType: "DATE", temporalMin: "2028-02-29", temporalDays: "2" });
    const time = field({ fieldType: "TIME", temporalMin: "09:00" });
    const zoned = field({ fieldType: "DATE_TIME", temporalZone: "America/New_York" });
    expect(validate([date], { nome: "31/02/2028" }, locale)[0].message).toBe(text.format);
    expect(validate([time], { nome: "08:59" }, locale)[0].message).toBe(text.range);
    expect(validate([date], { nome: "2028-03-01" }, locale)[0].message).toBe(text.day);
    expect(validate([zoned], { nome: "2028-03-12T02:30" }, locale)[0].message).toBe(text.zone);
});
