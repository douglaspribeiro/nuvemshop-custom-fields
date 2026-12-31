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
    const banner = preview.querySelector("[data-preview-banner]");
    const bannerFields = form.querySelector("[data-banner-fields]");
    const hexColor = /^#[0-9a-f]{6}$/i;
    const contrastWarning = document.getElementById("conversion-contrast-warning");
    // Same WCAG luminance/contrast rule the storefront SDK applies at render time.
    const luminance = hex => [1, 3, 5].reduce((sum, index, channel) => {
        const srgb = Number.parseInt(hex.slice(index, index + 2), 16) / 255;
        const linear = srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
        return sum + [0.2126, 0.7152, 0.0722][channel] * linear;
    }, 0);
    const readableForeground = (background, foreground) => {
        const bg = luminance(background);
        const fg = luminance(foreground);
        const ratio = (Math.max(bg, fg) + 0.05) / (Math.min(bg, fg) + 0.05);
        return ratio >= 4.5 ? foreground : (bg > 0.179 ? "#000000" : "#ffffff");
    };
    const update = () => {
        title.textContent = form.elements.title.value.trim() || title.dataset.placeholder;
        message.textContent = form.elements.message.value.trim() || message.dataset.placeholder;
        const background = form.elements.background.value;
        const foreground = form.elements.foreground.value;
        if (hexColor.test(background)) preview.style.setProperty("--preview-bg", background);
        if (hexColor.test(background) && hexColor.test(foreground)) {
            const readable = readableForeground(background, foreground);
            preview.style.setProperty("--preview-fg", readable);
            if (contrastWarning) contrastWarning.hidden = readable.toLowerCase() === foreground.toLowerCase();
        }
        const selectedParent = form.querySelector('[name="products"]:checked');
        if (parent) parent.textContent = selectedParent?.labels[0]?.textContent.trim() || parent.dataset.placeholder;
        if (banner && bannerFields) {
            const enabled = form.elements.bannerEnabled.checked;
            banner.hidden = bannerFields.hidden = !enabled;
            bannerFields.querySelectorAll("input, textarea").forEach(field => { field.disabled = !enabled; });
            form.elements.bannerStarts.required = form.elements.bannerEnds.required = enabled;
            const link = banner.querySelector("[data-preview-banner-link]");
            link.textContent = form.elements.bannerLabel.value.trim();
            link.hidden = !link.textContent || !/^https:\/\//i.test(form.elements.bannerUrl.value.trim());
            const end = banner.querySelector("[data-preview-banner-end]");
            const endValue = form.elements.bannerEnds.value;
            end.hidden = !form.elements.bannerCountdown.checked || !endValue;
            end.textContent = end.hidden ? "" : `${end.dataset.label} · ${endValue.replace("T", " ")}`;
            const shipping = banner.querySelector("[data-preview-shipping]");
            const condition = form.elements.shippingCondition.value.trim();
            shipping.hidden = !condition;
            shipping.textContent = condition ? `${shipping.dataset.label} · ${condition}` : "";
        }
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
