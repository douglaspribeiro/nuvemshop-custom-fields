(() => {
    document.querySelectorAll("#renewal-whatsapp-manual, form[data-renewal-contact]").forEach(form => {
        const input = form.querySelector("input[type=tel]");
        input.addEventListener("input", () => input.setCustomValidity(""));
        form.addEventListener("submit", event => {
            event.preventDefault();
            const value = input.value.trim();
            const brazil = form.dataset.country?.toUpperCase() === "BR";
            let number = value.replace(/[^0-9]/g, "");
            if (brazil && !value.startsWith("+") && /^[1-9][0-9]{9,10}$/.test(number)) {
                number = "55" + number;
            }
            const international = value.startsWith("+") || (brazil && number.startsWith("55"));
            const valid = number.startsWith("55")
                ? /^55[1-9][0-9]{9,10}$/.test(number)
                : /^[1-9][0-9]{7,14}$/.test(number);
            if (!/^\+?[0-9(). -]+$/.test(value) || !international || !valid) {
                input.setCustomValidity("Informe um telefone válido com DDD. Para números internacionais, inclua + e o código do país.");
                input.reportValidity();
                return;
            }
            const url = new URL("https://wa.me/" + number);
            url.searchParams.set("text", form.dataset.message);
            window.open(url.href, "_blank", "noopener,noreferrer");
        });
    });
})();
