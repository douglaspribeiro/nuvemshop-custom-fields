(() => {
    const form = document.querySelector("[data-live-preview-form]");
    if (!form) return;

    const picker = form.elements.namedItem("imageId");
    const figure = form.querySelector("[data-live-preview-figure]");
    const image = figure.querySelector("[data-live-preview-image]");
    const area = figure.querySelector("[data-live-preview-area]");
    const status = form.querySelector("[data-live-preview-status]");
    const coordinates = ["left", "top", "width", "height"].map(name => form.elements.namedItem(name));

    function positionArea() {
        const [left, top, width, height] = coordinates.map(input => input.valueAsNumber);
        const fits = [left, top, width, height].every(Number.isInteger)
            && left >= 0 && top >= 0 && width >= 10 && height >= 10 && left + width <= 100 && top + height <= 100;
        area.hidden = !fits;
        if (fits) Object.assign(area.style, {left: left + "%", top: top + "%", width: width + "%", height: height + "%"});
        return fits;
    }

    function showArea() {
        if (figure.hidden) return;
        status.textContent = positionArea() ? "" : status.dataset.invalid;
    }

    function selectImage() {
        const url = picker.selectedOptions[0]?.dataset.imageUrl;
        figure.hidden = true;
        status.textContent = url ? status.dataset.loading : "";
        if (url) image.src = url;
        else image.removeAttribute("src");
    }

    image.addEventListener("load", () => {
        if (!image.hasAttribute("src")) return;
        figure.hidden = false;
        showArea();
    });
    image.addEventListener("error", () => {
        if (!image.hasAttribute("src")) return;
        figure.hidden = true;
        status.textContent = status.dataset.error;
    });
    picker.addEventListener("change", selectImage);
    coordinates.forEach(input => input.addEventListener("input", showArea));
    selectImage();
})();
