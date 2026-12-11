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
    let connected = false;
    let lastSyncedPath = null;
    const lastPageKey = "ncf.nexo.last-page";
    const startupSyncWindowMs = 1500;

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
                connected = true;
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

    function currentPath() {
        return window.location.pathname + window.location.search + window.location.hash;
    }

    function syncCurrentPath() {
        lastSyncedPath = currentPath();
        if (mode === "page") {
            try {
                window.sessionStorage.setItem(lastPageKey, lastSyncedPath);
            } catch (error) { /* O iframe pode bloquear storage. */ }
        }
        dispatch("app/navigate/sync", { pathname: lastSyncedPath });
    }

    /** Compara so pathname+search: divergencia de hash nao justifica recarregar a pagina. */
    function samePage(left, right) {
        try {
            const a = new URL(left, window.location.origin);
            const b = new URL(right, window.location.origin);
            return a.pathname === b.pathname && a.search === b.search;
        } catch (error) {
            return left === right;
        }
    }

    function previousAppPage() {
        if (mode !== "page") return null;
        let storedPath;
        try {
            storedPath = window.sessionStorage.getItem(lastPageKey);
        } catch (error) { /* O Referer ainda pode identificar a página anterior. */ }
        for (const candidate of [document.referrer, storedPath]) {
            if (!candidate) continue;
            const page = new URL(candidate, window.location.origin);
            if (page.origin === window.location.origin && !samePage(page, currentPath())) {
                return page;
            }
        }
        return null;
    }

    function bindRouteSync(previousPage) {
        const startupUntil = Date.now() + startupSyncWindowMs;
        let republished = false;
        subscribe("app/navigate/sync", function (payload) {
            const rawPath = payload.path || payload.pathname;
            if (typeof rawPath !== "string" || !rawPath) return;
            let path;
            try {
                path = new URL(rawPath, window.location.origin);
            } catch (invalid) {
                return;
            }
            if (path.origin !== window.location.origin) return;
            if (samePage(path, currentPath())) return;
            // O ready pode gerar um eco da rota anterior mesmo depois da confirmação
            // da rota atual. O bloqueio vale só para essa rota e durante o início.
            const echoesPrevious = previousPage && (samePage(path, previousPage)
                || (path.pathname === previousPage.pathname && path.pathname !== window.location.pathname));
            if (echoesPrevious && Date.now() < startupUntil) {
                if (!republished) {
                    republished = true;
                    syncCurrentPath();
                }
                return;
            }
            previousPage = null;
            const next = path.pathname + path.search + path.hash;
            if (next === lastSyncedPath) return;
            lastSyncedPath = next;
            if (payload.replace === true) window.location.replace(next);
            else window.location.assign(next);
        });
    }

    function ready() {
        const previousPage = previousAppPage();
        bindRouteSync(previousPage);
        if (previousPage) syncCurrentPath();
        dispatch("app/ready");
        if (!previousPage) syncCurrentPath();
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
                window.location.replace(body.redirect || "/admin");
            })
            .catch(function (error) {
                log("bootstrap failed", error.message);
                showBootstrapError(errorSession);
            });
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

    window.addEventListener("popstate", function () {
        if (connected) {
            syncCurrentPath();
        }
    });

    if (!clientId) {
        log("missing client id");
    }

    connect()
        .then(function () {
            ready();
            if (mode === "bootstrap") {
                bootstrapSession();
            } else {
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
