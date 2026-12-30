(() => {
    const form = document.getElementById("conversion-form");
    const preview = document.getElementById("conversion-preview");
    const modes = document.querySelector("[data-conversion-modes]");
    if (!form || !preview || !modes) return;

    const title = preview.querySelector("[data-preview-title]");
    const message = preview.querySelector("[data-preview-message]");
    const hexColor = /^#[0-9a-f]{6}$/i;
    const update = () => {
        title.textContent = form.elements.title.value.trim() || title.dataset.placeholder;
        message.textContent = form.elements.message.value.trim() || message.dataset.placeholder;
        const background = form.elements.background.value;
        const foreground = form.elements.foreground.value;
        if (hexColor.test(background)) preview.style.setProperty("--preview-bg", background);
        if (hexColor.test(foreground)) preview.style.setProperty("--preview-fg", foreground);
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
