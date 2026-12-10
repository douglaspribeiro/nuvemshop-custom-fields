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
                log("receive", message);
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

    function bindRouteSync() {
        subscribe("app/navigate/sync", function (payload) {
            const path = payload.path || payload.pathname;
            if (!path) {
                return;
            }
            // O painel reflete de volta o mesmo sync que acabamos de enviar. Sem estes dois
            // guards, o eco navegava para o proprio endereco atual e recarregava a pagina,
            // duplicando toda chamada de API do request original.
            if (path === lastSyncedPath || samePage(path, currentPath())) {
                return;
            }
            lastSyncedPath = path;
            window.location.assign(path);
        });
    }

    function ready() {
        dispatch("app/ready");
        syncCurrentPath();
        bindRouteSync();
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

    window.addEventListener("message", function (event) {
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
            }
        })
        .catch(function (error) {
            log("connection failed", error.message);
            if (mode === "bootstrap") {
                showBootstrapError(errorConnect);
            }
        });
})();
