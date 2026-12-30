(() => {
    const rows = document.querySelectorAll(".renewal-row");
    const search = document.getElementById("search");
    const filter = document.getElementById("filter");
    function update() {
        let count = 0;
        const query = search.value.trim().toLowerCase();
        for (const row of rows) {
            const matches = !filter.value || [row.dataset.group, row.dataset.status].includes(filter.value)
                || (filter.value === "EXPIRED" && row.dataset.expired === "true");
            row.hidden = !matches || !row.querySelector(".identity").textContent.toLowerCase().includes(query);
            if (!row.hidden) count++;
        }
        document.getElementById("count").textContent = count;
        document.getElementById("empty").hidden = count > 0;
    }
    search.addEventListener("input", update);
    filter.addEventListener("change", update);
    update();
    for (const row of rows) {
        const button = row.querySelector("button[aria-expanded]");
        button?.addEventListener("click", () => {
            const form = row.querySelector("form");
            form.hidden = !form.hidden;
            button.setAttribute("aria-expanded", String(!form.hidden));
            if (!form.hidden) form.querySelector("input").focus();
        });
    }
})();
