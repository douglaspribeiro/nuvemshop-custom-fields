import { describe, expect, it } from "vitest";
import { balanceLines, comparisonLines, localeFor, texts } from "./presentation";

describe("cashback presentation", () => {
  it("hides zero lines", () => {
    const full = balanceLines("pt-BR", { currency: "BRL", available: 2000n, applicable: 2000n });
    expect(full).toHaveLength(2);
    expect(full.join(" ")).not.toContain("Saldo após");
    const none = balanceLines("pt-BR", { currency: "BRL", available: 2000n, applicable: 0n });
    expect(none).toHaveLength(1);
    expect(none[0]).toContain("Saldo disponível");
    const partial = balanceLines("pt-BR", { currency: "BRL", available: 5000n, applicable: 2000n });
    expect(partial).toHaveLength(3);
  });

  it("compares current coupon vs cashback, skipping an unknown current discount", () => {
    const known = comparisonLines("pt-BR", "BRL", 500n, 2000n).join(" ").replace(/\s/g, " ");
    expect(known).toContain("Cupom atual −R$ 5,00");
    expect(known).toContain("Cashback neste pedido −R$ 20,00");
    expect(comparisonLines("pt-BR", "BRL", undefined, 2000n)).toHaveLength(1);
    expect(comparisonLines("pt-BR", "BRL", 0n, 2000n)).toHaveLength(1);
  });

  it("derives locale from language, using currency only for the region", () => {
    expect(localeFor("es", "BRL")).toBe("es-BR");
    expect(localeFor("pt", "MXN")).toBe("pt-MX");
    expect(localeFor("en", "ARS")).toBe("en-AR");
    expect(localeFor(undefined, "MXN")).toBe("es-MX");
    expect(localeFor("fr", "BRL")).toBe("pt-BR");
    expect(texts("es-BR").use).toBe("Usar cashback");
    expect(texts("en-AR").remove).toBe("Remove cashback");
    expect(texts("pt-MX").remove).toBe("Remover cashback");
  });
});
