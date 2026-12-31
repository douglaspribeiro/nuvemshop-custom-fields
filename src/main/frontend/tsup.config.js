import { defineConfig } from "tsup";

// APP_ORIGIN e resolvido em build time: o script roda na loja do lojista e precisa
// saber onde buscar a config. Sem isso o bundle de staging aponta para producao.
const APP_ORIGIN = process.env.APP_BASE_URL ?? "https://campos-personalizados.wzhub.pro";
const BUILD_TIME = process.env.NCF_SCRIPT_BUILD_TIME ?? new Date().toISOString().replace(/\D/g, "").slice(0, 14);

const sdk = {
  entry: {
    "avise-me-nc-sdk": "src/restock/nc-sdk.ts",
    "avise-me-sdk": "src/restock/sdk.tsx",
    "complementos-produto-sdk": "src/complements-app/sdk.tsx",
    "vitrine-conversao-sdk": "src/conversion/sdk.tsx",
    "nuvemshop-storefront-sdk": "src/storefront/main.tsx",
    // Nome novo de proposito: nao colide com /assets/nuvemshop-checkout.js, que esta
    // em producao. A troca no Partner Portal e um passo deliberado, nao efeito de build.
    "nuvemshop-checkout-sdk": "src/checkout/main.tsx",
    "nuvemshop-cashback-checkout-sdk": "src/cashback-checkout/main.tsx",
    "cashback-widget-preview": "src/cashback-checkout/preview.ts",
  },
  format: ["esm"],
  target: "esnext",
  clean: false,
  minify: true,
  bundle: true,
  sourcemap: false,
  splitting: false,
  skipNodeModulesBundle: false,
  define: {
    __APP_ORIGIN__: JSON.stringify(APP_ORIGIN),
    __SCRIPT_BUILD_TIME__: JSON.stringify(BUILD_TIME),
    // Cashback resgate (etapa 2b): desligado por padrao (fail-closed).
    // Habilitar exige rebuild com as tres variaveis:
    //   CASHBACK_CHECKOUT_ENABLED=true
    //   CASHBACK_APP_ID=<id do app cashback no Partner>
    //   CASHBACK_API_BASE=https://<origem da API>  (sem barra final)
    __CASHBACK_CHECKOUT_ENABLED__: JSON.stringify(process.env.CASHBACK_CHECKOUT_ENABLED === "true"),
    __CASHBACK_APP_ID__: JSON.stringify(process.env.CASHBACK_APP_ID ?? ""),
    __CASHBACK_API_BASE__: JSON.stringify(process.env.CASHBACK_API_BASE ?? ""),
  },
  esbuildOptions(options) {
    options.alias = {
      "@tiendanube/nube-sdk-jsx/dist/jsx-runtime": "@tiendanube/nube-sdk-jsx/jsx-runtime",
    };
  },
  // Nome estavel: a URL do script fica cadastrada no Partner Portal.
  outExtension: () => ({ js: ".js" }),
};

export default defineConfig([sdk, {
  ...sdk,
  entry: { "avise-me-nc-legado": "src/restock/nc-legacy.ts", "avise-me-legado": "src/restock/legacy.ts", "complementos-produto-legado": "src/complements-app/legacy.ts", "nuvemshop-patagonia": "src/storefront/patagonia-entry.ts", "buyer-upload-dom": "src/storefront/buyer-upload-dom-entry.ts", "buyer-upload-widget": "src/storefront/buyer-upload-widget.ts",
      "buyer-photo-widget": "src/storefront/buyer-photo-widget.ts" },
  format: ["iife"],
}]);
