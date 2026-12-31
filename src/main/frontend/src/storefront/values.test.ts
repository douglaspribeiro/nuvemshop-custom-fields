import { describe, expect, it } from "vitest";
import type { PersonalizationField } from "../shared/config";
import { hasAnyValue, keyOf, toCartProperties, validate } from "./values";

function field(overrides: Partial<PersonalizationField> = {}): PersonalizationField {
	return {
		label: "Nome",
		fieldType: "TEXT",
		required: false,
		maxLength: null,
		placeholder: null,
		validationPattern: null,
		propertyName: "Nome",
		options: [],
		...overrides,
	};
}

describe("keyOf", () => {
	it("cai no label quando propertyName vem vazio", () => {
		expect(keyOf(field({ propertyName: "" }))).toBe("Nome");
	});
});

describe("validate", () => {
	it("aceita campo opcional vazio", () => {
		expect(validate([field()], {})).toEqual([]);
	});

	it("reprova obrigatorio vazio ou so espacos", () => {
		expect(validate([field({ required: true })], {})).toHaveLength(1);
		expect(validate([field({ required: true })], { Nome: "   " })).toHaveLength(1);
	});

	it("reprova acima do maxLength", () => {
		expect(validate([field({ maxLength: 3 })], { Nome: "Ana" })).toEqual([]);
		expect(validate([field({ maxLength: 3 })], { Nome: "Anna" })).toHaveLength(1);
	});

	it("valida NUMBER", () => {
		const numeric = field({ fieldType: "NUMBER", propertyName: "Numero" });
		expect(validate([numeric], { Numero: "10" })).toEqual([]);
		expect(validate([numeric], { Numero: "10,5" })).toEqual([]);
		expect(validate([numeric], { Numero: "dez" })).toHaveLength(1);
	});

	it("valida SELECT contra as opcoes", () => {
		const select = field({ fieldType: "SELECT", required: true, options: ["P", "M", "G"] });
		expect(validate([select], {})).toHaveLength(1);
		expect(validate([select], { Nome: "   " })).toHaveLength(1);
		expect(validate([select], { Nome: "M" })).toEqual([]);
		expect(validate([select], { Nome: "XG" })).toHaveLength(1);
	});

	it("aceita SELECT opcional sem escolha, sem inventar dado no pedido", () => {
		const select = field({ fieldType: "SELECT", required: false, options: ["P", "M", "G"] });
		expect(validate([select], {})).toEqual([]);
		expect(validate([select], { Nome: "" })).toEqual([]);
		expect(toCartProperties([select], {})).toEqual({});
	});

	it("aplica regex do lojista", () => {
		const masked = field({ validationPattern: "^[A-Z]{3}$" });
		expect(validate([masked], { Nome: "ABC" })).toEqual([]);
		expect(validate([masked], { Nome: "abc" })).toHaveLength(1);
	});

	it("ignora regex invalida em vez de bloquear a compra", () => {
		const broken = field({ required: true, validationPattern: "[" });
		expect(validate([broken], { Nome: "qualquer" })).toEqual([]);
	});

    it.each([
        ["^Ana\\sMaria$", "Ana\u00A0Maria", true],
        ["^Ana[+\\s]Maria$", "Ana\uFEFFMaria", true],
        ["^Ana\\sMaria$", "Ana\u0085Maria", false],
        ["^Ana[\\S]Maria$", "Ana\u0085Maria", true],
        ["^Ana\\SMaria$", "Ana\u00A0Maria", false],
        ["^Ana[^\\s]Maria$", "Ana\u00A0Maria", false],
        ["^Ana\\\\sMaria$", "Ana\\sMaria", true],
        ["^Ana\\wMaria$", "AnaéMaria", false],
        ["^[A-Z&&\\s]+$", "A&B", true],
        ["^[A-Z&&\\s]+$", "ANA MARIA", true],
        ["^[A-Z&&\\s]+$", "A!B", false],
        ["^[^&&]+$", "A&B", false],
        ["^[\\]&&]+$", "]&", true],
        ["^[\\]&&]+$", "A", false],
        ["^[A-Z[&&]+$", "A[&B", true],
        ["^[A-Z[&&]+$", "a", false],
        ["^[A-Z]+&&[A-Z]+$", "A&&B", true],
        ["^[A-Z]+&&[A-Z]+$", "A&B", false],
    ])("valida %s contra %j com a mesma regra da confirmação", (validationPattern, value, accepted) => {
        expect(validate([field({validationPattern})], {Nome: value})).toHaveLength(accepted ? 0 : 1);
    });
});

describe("toCartProperties", () => {
	it("monta objeto, nao array, e descarta vazios", () => {
		const fields = [field(), field({ label: "Numero", propertyName: "Numero" })];
		const properties = toCartProperties(fields, { Nome: " Ana ", Numero: "" });

		expect(Array.isArray(properties)).toBe(false);
		expect(properties).toEqual({ Nome: "Ana" });
	});

	it("hasAnyValue reflete o resultado", () => {
		expect(hasAnyValue({})).toBe(false);
		expect(hasAnyValue({ Nome: "Ana" })).toBe(true);
	});
});

it('requires checkbox confirmation only when mandatory and omits unchecked answers', () => {
    const checkbox = field({fieldType: 'CHECKBOX', required: true, maxLength: 1, validationPattern: '^ABC$'});
    expect(validate([checkbox], {})).toHaveLength(1);
    expect(validate([checkbox], {Nome: 'false'})).toHaveLength(1);
    expect(validate([checkbox], {Nome: 'Sim'})).toEqual([]);
    expect(validate([checkbox], {Nome: 'Sí'}, 'es-AR')).toEqual([]);
    expect(validate([{...checkbox, required: false}], {})).toEqual([]);
    expect(toCartProperties([checkbox], {})).toEqual({});
    expect(toCartProperties([checkbox], {Nome: 'Sim'})).toEqual({Nome: 'Sim'});
});

it('validates checkbox groups and serializes every choice in configured order', () => {
    const group = field({fieldType:'CHECKBOX',required:true,options:['Azul, claro','Verde','Azul'],maxLength:1,validationPattern:'^X$'});
    expect(validate([group], {})).toHaveLength(1);
    expect(validate([group], {Nome:[]})).toHaveLength(1);
    expect(validate([group], {Nome:['Azul, claro','Azul']})).toEqual([]);
    expect(validate([group], {Nome:['Outra']})).toHaveLength(1);
    expect(validate([group], {Nome:'Sim'})).toHaveLength(1);
    expect(validate([{...group,required:false}], {Nome:[]})).toEqual([]);
    expect(toCartProperties([group], {Nome:['Azul','Azul, claro','Azul']})).toEqual({Nome:'Azul, claro, Azul'});
    expect(toCartProperties([group], {Nome:[]})).toEqual({});
});

// Numeric choices are distinct flowers; repeated values cannot satisfy the minimum.
it.each(['pt-BR','es-AR'])('enforces exact selection count and rejects duplicates/unknowns (%s)', locale => {
    const flowers=field({fieldType:'CHECKBOX',options:Array.from({length:40},(_,i)=>String(i+1)),minSelections:7,maxSelections:7});
    const chosen=flowers.options.slice(0,7);
    expect(validate([flowers],{},locale)).toHaveLength(1);
    expect(validate([flowers],{Nome:chosen.slice(0,6)},locale)[0].message).toContain('7');
    expect(validate([flowers],{Nome:chosen},locale)).toEqual([]);
    expect(validate([flowers],{Nome:flowers.options.slice(0,8)},locale)[0].message).toContain('7');
    expect(validate([flowers],{Nome:Array(7).fill('1')},locale)).toHaveLength(1);
    expect(validate([flowers],{Nome:[...chosen,'999']},locale)).toHaveLength(1);
    expect(toCartProperties([flowers],{Nome:chosen})).toEqual({Nome:'1, 2, 3, 4, 5, 6, 7'});
    expect(validate([{...flowers,minSelections:null}],{},locale)).toEqual([]);
    expect(validate([{...flowers,maxSelections:null}],{Nome:flowers.options.slice(0,8)},locale)).toEqual([]);
    expect(validate([{...flowers,minSelections:0,required:true}],{},locale)).toHaveLength(1);
});

describe("temporal fields", () => {
    it("validates civil dates, inclusive bounds, and ISO weekdays in Portuguese and Spanish", () => {
        const date = field({ fieldType: "DATE", id: 42, required: true, temporalMin: "2028-02-29",
            temporalMax: "2028-03-07", temporalDays: "2" });
        expect(validate([date], {}, "pt-BR")).toHaveLength(1);
        expect(validate([date], { Nome: "31/02/2028" }, "pt-BR")[0].message).toContain("formato indicado");
        expect(validate([date], { Nome: "2028-02-28" }, "es-AR")[0].message).toContain("límites");
        expect(validate([date], { Nome: "2028-03-01" }, "es-AR")[0].message).toContain("día");
        expect(validate([date], { Nome: "29/02/2028" }, "pt-BR")).toEqual([]);
        expect(validate([date], { Nome: "07/03/2028" }, "es-AR")).toEqual([]);
        expect(toCartProperties([date], { Nome: "29/02/2028" })).toEqual({
            Nome: "29/02/2028", _ncf_temporal_42: "2028-02-29",
        });
    });

    it("keeps date-time and time local when no time zone applies", () => {
        const time = field({ fieldType: "TIME", id: 43, temporalMin: "12:00", temporalMax: "23:59" });
        const dateTime = field({ fieldType: "DATE_TIME", id: 44 });
        expect(validate([time], {}, "pt-BR")).toEqual([]);
        expect(toCartProperties([time], {})).toEqual({});
        expect(validate([time], { Nome: "24:00" }, "pt-BR")).toHaveLength(1);
        expect(validate([time], { Nome: "11:59" }, "pt-BR")).toHaveLength(1);
        expect(toCartProperties([time], { Nome: "23:59" })).toEqual({ Nome: "23:59", _ncf_temporal_43: "23:59" });
        expect(toCartProperties([dateTime], { Nome: "29/02/2028 09:00" })).toEqual({
            Nome: "29/02/2028 09:00", _ncf_temporal_44: "2028-02-29T09:00",
        });
    });

    it("rejects skipped and repeated wall times and stores an unambiguous instant", () => {
        const zoned = field({ fieldType: "DATE_TIME", id: 41, temporalZone: "America/New_York" });
        expect(validate([zoned], { Nome: "2028-03-12T02:30" }, "pt-BR")).toHaveLength(1);
        expect(validate([zoned], { Nome: "2028-11-05T01:30" }, "pt-BR")).toHaveLength(1);
        expect(validate([zoned], { Nome: "05/11/2028 02:30" }, "pt-BR")).toEqual([]);
        expect(toCartProperties([zoned], { Nome: "05/11/2028 02:30" })).toEqual({
            Nome: "05/11/2028 02:30 (America/New_York)", _ncf_temporal_41: "2028-11-05T07:30:00.000Z",
        });
    });
});
