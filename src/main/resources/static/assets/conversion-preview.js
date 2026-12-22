(() => {
    const form = document.getElementById("conversion-form");
    const preview = document.getElementById("conversion-preview");
    const modes = document.querySelector("[data-conversion-modes]");
    if (!form || !preview || !modes) return;

    const title = preview.querySelector("[data-preview-title]");
    const message = preview.querySelector("[data-preview-message]");
    const parent = preview.querySelector("[data-preview-parent]");
    const offer = preview.querySelector("[data-preview-offer]");
    const image = preview.querySelector("[data-preview-image]");
    const offerName = preview.querySelector("[data-preview-name]");
    const price = preview.querySelector("[data-preview-price]");
    const hexColor = /^#[0-9a-f]{6}$/i;
    const update = () => {
        title.textContent = form.elements.title.value.trim() || title.dataset.placeholder;
        message.textContent = form.elements.message.value.trim() || message.dataset.placeholder;
        const background = form.elements.background.value;
        const foreground = form.elements.foreground.value;
        if (hexColor.test(background)) preview.style.setProperty("--preview-bg", background);
        if (hexColor.test(foreground)) preview.style.setProperty("--preview-fg", foreground);
        const selectedParent = form.querySelector('[name="products"]:checked');
        if (parent) parent.textContent = selectedParent?.labels[0]?.textContent.trim() || parent.dataset.placeholder;
        const selectedOffer = form.elements.complementId?.selectedOptions[0];
        if (!offer) return;
        offer.hidden = !selectedOffer?.value;
        if (offer.hidden) return;
        offerName.textContent = selectedOffer.textContent;
        const imageUrl = selectedOffer.dataset.image;
        image.hidden = !imageUrl;
        if (imageUrl) image.src = imageUrl;
        const format = new Intl.NumberFormat(document.documentElement.lang, {
            style: "currency", currency: preview.dataset.currency,
        });
        price.textContent = selectedOffer.dataset.stock === "true" ?
            format.format(Number(selectedOffer.dataset.price)) : price.dataset.unavailable;
    };

    form.addEventListener("input", update);
    const sizes = modes.querySelectorAll("[data-preview-size]");
    sizes.forEach(button => button.addEventListener("click", () => {
        preview.dataset.size = button.dataset.previewSize;
        sizes.forEach(option => option.setAttribute("aria-pressed", String(option === button)));
    }));
    modes.hidden = false;
    update();
})();
