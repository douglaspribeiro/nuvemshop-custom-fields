(function () {
    "use strict";

    const script = document.currentScript;
    const clientId = script && script.dataset.clientId ? script.dataset.clientId : "";
    const mode = script && script.dataset.mode ? script.dataset.mode : "page";
    const debug = script && script.dataset.debug === "true";
    // Textos vem do template: o installer roda antes de existir loja em sessao, entao o
    // idioma e resolvido no servidor (Accept-Language) e injetado como data-attribute.
    const errorConnect = (script && script.dataset.errorConnect) || "";
    const errorSession = (script && script.dataset.errorSession) || "";
    const parentWindow = window.parent;
    const embedded = parentWindow && parentWindow !== window;
    const handlers = [];

    function log(message, payload) {
        if (debug) {
            console.debug("[nexo]", message, payload || "");
        }
    }

    function dispatch(type, payload) {
        if (!embedded) {
            return;
        }
        const message = payload === undefined ? { type } : { type, payload };
        log("dispatch", message);
        parentWindow.postMessage(message, "*");
    }

    function subscribe(type, callback) {
        const handler = function (message) {
            if (message && message.type === type) {
                log("receive", type === "app/auth/sessionToken" ? { type } : message);
                callback(message.payload || {});
            }
        };
        handlers.push(handler);
        return function () {
            const index = handlers.indexOf(handler);
            if (index > -1) {
                handlers.splice(index, 1);
            }
        };
    }

    function connect(timeout) {
        if (!embedded) {
            return Promise.reject(new Error("Not embedded"));
        }
        return new Promise(function (resolve, reject) {
            const timer = window.setTimeout(function () {
                unsubscribe();
                reject(new Error("Nexo connection timeout"));
            }, timeout || 3000);
            const unsubscribe = subscribe("app/connected", function () {
                window.clearTimeout(timer);
                unsubscribe();
                resolve();
            });
            dispatch("app/connected");
        });
    }

    function asyncAction(type, payload, timeout) {
        return new Promise(function (resolve, reject) {
            const timer = window.setTimeout(function () {
                unsubscribe();
                reject(new Error(type + " timeout"));
            }, timeout || 5000);
            const unsubscribe = subscribe(type, function (response) {
                window.clearTimeout(timer);
                unsubscribe();
                resolve(response || {});
            });
            dispatch(type, payload);
        });
    }

    function merchantEntryPath(payload) {
        const rawPath = payload.path || payload.pathname;
        if (typeof rawPath !== "string" || !rawPath) return null;

        try {
            const url = new URL(rawPath, window.location.origin);
            const isMerchantPage = url.pathname === "/admin" || url.pathname.startsWith("/admin/");
            if (url.origin !== window.location.origin || !isMerchantPage
                    || url.pathname === "/admin/embedded" || url.pathname.startsWith("/admin/nexo/")) {
                return null;
            }
            return url.pathname + url.search + url.hash;
        } catch (invalid) {
            return null;
        }
    }

    function showBootstrapError(message) {
        const status = document.querySelector("[data-nexo-status]");
        const installLink = document.querySelector("[data-nexo-install-link]");
        if (status && message) {
            status.textContent = message;
        }
        if (installLink) {
            installLink.hidden = false;
        }
    }

    function bootstrapSession() {
        let entryPath;
        let unsubscribe = function () {};
        if (script?.dataset.app !== "restock") {
            unsubscribe = subscribe("app/navigate/sync", function (payload) {
                const path = merchantEntryPath(payload);
                if (path) {
                    entryPath = path;
                    unsubscribe();
                }
            });
        }
        dispatch("app/ready");
        asyncAction("app/auth/sessionToken", undefined, 7000)
            .then(function (response) {
                if (!response.token) {
                    throw new Error("Missing Nexo session token");
                }
                return fetch(script?.dataset.app === "restock" ? "/avise-me/sessao" : "/admin/nexo/session", {
                    method: "POST",
                    credentials: "same-origin",
                    headers: {
                        "Content-Type": "application/json"
                    },
                    body: JSON.stringify({ token: response.token })
                });
            })
            .then(function (response) {
                if (!response.ok) {
                    throw new Error("Nexo session rejected");
                }
                return response.json();
            })
            .then(function (body) {
                // Links de administrador resolvidos pelo servidor têm prioridade sobre a rota do iframe.
                const redirect = body.redirect || "/admin";
                window.location.replace(redirect === "/admin" && entryPath ? entryPath : redirect);
            })
            .catch(function (error) {
                log("bootstrap failed", error.message);
                showBootstrapError(errorSession);
            })
            .finally(unsubscribe);
    }

    function bindOpenTab() {
        const button = document.querySelector("[data-nexo-open-tab]");
        if (!button) return;
        const error = document.querySelector("[data-nexo-open-tab-error]");
        button.hidden = false;
        button.addEventListener("click", async function () {
            error.hidden = true;
            const tab = window.open("about:blank", "_blank");
            if (!tab) {
                error.hidden = false;
                return;
            }
            button.disabled = true;
            try {
                tab.opener = null;
                const { token } = await asyncAction("app/auth/sessionToken", undefined, 7000);
                if (tab.closed) return;
                if (!token) throw new Error("Missing Nexo session token");
                const form = tab.document.createElement("form");
                form.action = new URL(button.dataset.nexoOpenTab, window.location.origin).href;
                form.method = "post";
                const input = tab.document.createElement("input");
                input.type = "hidden";
                input.name = "token";
                input.value = token;
                form.append(input);
                tab.document.body.append(form);
                form.submit();
            } catch (failure) {
                tab.close();
                error.hidden = false;
            } finally {
                button.disabled = false;
            }
        });
    }

    window.addEventListener("message", function (event) {
        if (event.source !== parentWindow) return;
        handlers.slice().forEach(function (handler) {
            handler(event.data);
        });
    });

    if (!clientId) {
        log("missing client id");
    }

    connect()
        .then(function () {
            if (mode === "bootstrap") {
                bootstrapSession();
            } else {
                // As páginas têm navegação e histórico nativos. Cada carregamento
                // sinaliza que a página está pronta sem reabrir a sincronização da rota inicial.
                dispatch("app/ready");
                bindOpenTab();
            }
        })
        .catch(function (error) {
            log("connection failed", error.message);
            if (mode === "bootstrap") {
                showBootstrapError(errorConnect);
            }
        });
})();
