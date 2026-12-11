(() => {
    const form = document.querySelector("[data-live-preview-form]");
    if (!form) return;

    const faces = form.querySelector("[data-faces]");
    const addFaceButton = form.querySelector("[data-add-face]");
    const status = form.querySelector("[data-composition-status]");
    const faceTemplate = form.querySelector("[data-face-template]");
    const variantImageTemplate = form.querySelector("[data-variant-image-template]");
    const areaTemplate = form.querySelector("[data-area-template]");
    const {maxFaces = "4", maxAreas = "4", faceLabel = "Face", invalid, loading, error, maxCompositionBytes, tooLarge} = form.dataset;
    const coordinates = ["left", "top", "width", "height"];
    const areaNumbers = [...coordinates, "size", "rotation", "curve"];
    const defaults = {left: 20, top: 40, width: 60, height: 20, font: "SANS", color: "#ffffff",
        size: 7, alignment: "CENTER", rotation: 0, curve: 0};

    // Match Java String.strip() for the size estimate, including its treatment of non-breaking spaces.
    const faceNamePadding = /^[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]+|[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]+$/g;

    function input(container, name) {
        return container.querySelector(`[name="${name}"]`);
    }

    function measure(area) {
        return Object.fromEntries(areaNumbers.map(name => [name, input(area, name).valueAsNumber]));
    }

    function fits({left, top, width, height}) {
        return [left, top, width, height].every(Number.isInteger)
            && left >= 0 && top >= 0 && width >= 10 && height >= 10 && left + width <= 100 && top + height <= 100;
    }

    function drawAreas(face) {
        const overlay = face.querySelector("[data-areas-overlay]");
        overlay.replaceChildren();
        for (const area of face.querySelectorAll("[data-area]")) {
            const geometry = measure(area);
            if (!fits(geometry)) continue;
            const outline = document.createElement("span");
            for (const name of coordinates) outline.style[name] = geometry[name] + "%";
            Object.assign(outline.style, {position: "absolute", boxSizing: "border-box",
                border: "2px dashed white", boxShadow: "0 0 0 1px #232323", pointerEvents: "none"});
            overlay.append(outline);
        }
    }

    function updateAreaButtons(face) {
        const areas = face.querySelectorAll("[data-area]");
        face.querySelector("[data-add-area]").disabled = areas.length >= Number(maxAreas);
        for (const area of areas) area.querySelector("[data-remove-area]").disabled = areas.length === 1;
        drawAreas(face);
    }

    const photoOptions = {position: "photoPosition", scale: "photoScale", crop: "photoCrop", rotate: "photoRotate"};

    function photoSettings(area) {
        const field = input(area, "fieldId");
        const option = field.selectedOptions[0];
        if (!option?.hasAttribute("data-preview-photo")) return undefined;
        const permissions = Object.fromEntries(Object.entries(photoOptions).map(([key, name]) => [key, input(area, name).checked]));
        if (option.dataset.previewPhoto === "option") permissions.optionImage = true;
        return permissions;
    }

    function addArea(face, value = {}) {
        const area = areaTemplate.content.firstElementChild.cloneNode(true);
        face.querySelector("[data-areas]").append(area);
        for (const [name, setting] of Object.entries({...defaults, ...value})) {
            const editor = input(area, name);
            if (editor) editor.value = setting ?? "";
        }
        const photoControls = area.querySelector("[data-preview-photo-settings]");
        if (photoControls) {
            const textControls = area.querySelector("[data-preview-text-settings]");
            const field = input(area, "fieldId");
            for (const [key, name] of Object.entries(photoOptions)) input(area, name).checked = value.photo?.[key] === true;
            const syncControls = () => {
                const isPhoto = field.selectedOptions[0]?.hasAttribute("data-preview-photo") === true;
                photoControls.hidden = photoControls.disabled = !isPhoto;
                textControls.hidden = isPhoto;
                for (const control of textControls.querySelectorAll("select,input")) control.disabled = isPhoto;
            };
            field.addEventListener("change", syncControls);
            syncControls();
        }
        area.addEventListener("input", () => {
            input(area, "width").setCustomValidity("");
            drawAreas(face);
        });
        area.querySelector("[data-remove-area]").addEventListener("click", () => {
            area.remove();
            updateAreaButtons(face);
            face.querySelector("[data-add-area]").focus();
        });
        updateAreaButtons(face);
        return area;
    }

    function updateFaceButtons() {
        const items = [...faces.children];
        addFaceButton.disabled = items.length >= Number(maxFaces);
        items.forEach((face, index) => {
            face.querySelector("[data-face-title]").textContent = `${faceLabel} ${index + 1}`;
            face.querySelector("[data-remove-face]").disabled = items.length === 1;
        });
    }

    function addFace(value = {}) {
        const face = faceTemplate.content.firstElementChild.cloneNode(true);
        faces.append(face);
        const name = input(face, "faceName");
        name.value = value.name ?? "";
        const picker = input(face, "imageId");
        picker.value = value.imageId ?? "";
        const figure = face.querySelector("[data-live-preview-figure]");
        const image = face.querySelector("[data-live-preview-image]");
        const imageStatus = face.querySelector("[data-image-status]");
        function selectImage(imagePicker = picker) {
            const url = imagePicker.selectedOptions[0]?.dataset.imageUrl || picker.selectedOptions[0]?.dataset.imageUrl;
            if (url && image.getAttribute("src") === url && !figure.hidden) return;
            figure.hidden = true;
            imageStatus.textContent = url ? loading : "";
            if (url) image.src = url;
            else image.removeAttribute("src");
        }
        image.addEventListener("load", () => {
            if (!image.hasAttribute("src")) return;
            figure.hidden = false;
            imageStatus.textContent = "";
            drawAreas(face);
        });
        image.addEventListener("error", () => {
            if (!image.hasAttribute("src")) return;
            figure.hidden = true;
            imageStatus.textContent = error;
        });
        picker.addEventListener("change", () => selectImage());
        const addVariantButton = face.querySelector("[data-add-variant-image]");
        if (addVariantButton) {
            const bindings = face.querySelector("[data-variant-images]");
            function updateVariantChoices() {
                const variants = [...bindings.querySelectorAll('[name="previewVariantId"]')];
                const used = new Set(variants.map(select => select.value).filter(Boolean));
                for (const select of variants) {
                    for (const option of select.options) {
                        option.disabled = option.value !== select.value && used.has(option.value);
                    }
                }
                addVariantButton.disabled = variants.length >=
                    variantImageTemplate.content.querySelector('[name="previewVariantId"]').options.length - 1;
            }
            function addVariantImage(setting = {}) {
                const row = variantImageTemplate.content.firstElementChild.cloneNode(true);
                bindings.append(row);
                const variant = input(row, "previewVariantId");
                const variantImage = input(row, "previewVariantImageId");
                variant.value = setting.variantId ?? "";
                variantImage.value = setting.imageId ?? "";
                variant.addEventListener("change", updateVariantChoices);
                variantImage.addEventListener("change", () => selectImage(variantImage));
                row.querySelector("[data-remove-variant-image]").addEventListener("click", () => {
                    row.remove();
                    updateVariantChoices();
                    selectImage();
                    addVariantButton.focus();
                });
                updateVariantChoices();
                return variant;
            }
            (value.variantImages ?? []).forEach(addVariantImage);
            addVariantButton.addEventListener("click", () => addVariantImage().focus());
        }
        face.querySelector("[data-add-area]").addEventListener("click", () => {
            input(addArea(face), "fieldId").focus();
        });
        face.querySelector("[data-remove-face]").addEventListener("click", () => {
            const neighbor = face.nextElementSibling ?? face.previousElementSibling;
            face.remove();
            updateFaceButtons();
            input(neighbor, "faceName").focus();
        });
        const areas = value.areas?.length ? value.areas : [{}];
        areas.slice(0, Number(maxAreas)).forEach(area => addArea(face, area));
        updateFaceButtons();
        selectImage();
        return name;
    }

    try {
        const initial = JSON.parse(form.dataset.model || '{"faces":[]}').faces;
        if (!Array.isArray(initial)) throw new TypeError("invalid composition");
        initial.slice(0, Number(maxFaces)).forEach((face, index) => addFace({...face, name: face.name || `${faceLabel} ${index + 1}`}));
    } catch {
        faces.replaceChildren();
        status.textContent = invalid;
    }
    if (faces.children.length === 0) addFace();
    form.querySelector("[data-face-actions]").hidden = false;
    addFaceButton.addEventListener("click", () => addFace().focus());
    form.addEventListener("submit", event => {
        const items = [];
        for (const face of faces.children) {
            const areas = [];
            for (const area of face.querySelectorAll("[data-area]")) {
                const geometry = measure(area);
                if (!fits(geometry)) {
                    event.preventDefault();
                    const width = input(area, "width");
                    width.setCustomValidity(invalid);
                    width.reportValidity();
                    return;
                }
                areas.push({...geometry, fieldId: Number(input(area, "fieldId").value),
                    font: input(area, "font").value, color: input(area, "color").value,
                    alignment: input(area, "alignment").value, photo: photoSettings(area)});
            }
            const variantImages = [...face.querySelectorAll("[data-variant-image]")].map(row => {
                const picker = input(row, "previewVariantImageId");
                return {variantId: Number(input(row, "previewVariantId").value), imageId: Number(picker.value),
                    imageUrl: picker.selectedOptions[0]?.dataset.imageUrl};
            });
            const picker = input(face, "imageId");
            items.push({name: input(face, "faceName").value, imageId: Number(picker.value),
                imageUrl: picker.selectedOptions[0]?.dataset.imageUrl, areas,
                ...(variantImages.length ? {variantImages} : {})});
        }
        // The catalog URLs are included only in the size estimate. The server resolves them independently.
        const estimatedFaces = items.map(face => ({...face, name: face.name.replace(faceNamePadding, "")}));
        if (new Blob([JSON.stringify({faces: estimatedFaces})]).size > Number(maxCompositionBytes)) {
            event.preventDefault();
            status.textContent = tooLarge;
            return;
        }
        status.textContent = "";
        input(form, "composition").value = JSON.stringify({faces: items.map(({imageUrl, variantImages, ...face}) => ({
            ...face,
            ...(variantImages ? {variantImages: variantImages.map(({variantId, imageId}) => ({variantId, imageId}))} : {}),
        }))});
    });
})();
