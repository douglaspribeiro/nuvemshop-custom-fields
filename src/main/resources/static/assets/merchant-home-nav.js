(() => {
    // Skip link target on every merchant page, including templates whose
    // <main> has no id yet.
    if (!document.getElementById("merchant-home-main")) {
        const main = document.querySelector("main");
        if (main) {
            main.id = "merchant-home-main";
            if (!main.hasAttribute("tabindex")) main.setAttribute("tabindex", "-1");
        }
    }
    const button = document.querySelector("[data-merchant-home-toggle]");
    const panel = document.getElementById("merchant-home-menu");
    if (!button || !panel || typeof window.matchMedia !== "function") return;

    const narrow = window.matchMedia("(max-width: 1020px)");
    const sidebar = panel.closest(".merchant-sidebar");
    if (!sidebar) return;

    function showMenu(open) {
        if (!open && panel.contains(document.activeElement)) button.focus();
        panel.hidden = !open;
        button.setAttribute("aria-expanded", String(open));
    }

    function syncLayout() {
        if (narrow.matches) {
            button.hidden = false;
            showMenu(false);
        } else {
            showMenu(true);
            if (document.activeElement === button) {
                const destination = panel.querySelector("[aria-current='page']") ?? panel.querySelector("a");
                destination?.focus();
            }
            button.hidden = true;
        }
    }

    button.addEventListener("click", () => showMenu(panel.hidden));
    sidebar.addEventListener("keydown", event => {
        if (event.key !== "Escape" || !(event.target instanceof Element)) return;
        const disclosure = event.target.closest("details[open]");
        if (disclosure) {
            disclosure.open = false;
            disclosure.querySelector("summary")?.focus();
        } else if (narrow.matches && !panel.hidden && (panel.contains(event.target) || event.target === button)) {
            showMenu(false);
        } else {
            return;
        }
        event.preventDefault();
        event.stopPropagation();
    });
    narrow.addEventListener("change", syncLayout);
    syncLayout();
})();
