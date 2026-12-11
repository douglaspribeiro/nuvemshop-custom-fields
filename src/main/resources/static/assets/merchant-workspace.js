(() => {
    const normalize = text => text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().trim();
    const finder = document.querySelector('.merchant-finder');
    const opener = document.querySelector('[data-open-finder]');
    if (finder && opener && typeof finder.showModal === 'function') {
        const query = finder.querySelector('[data-find-query]');
        const results = finder.querySelector('[data-find-results]');
        const destinations = [...document.querySelectorAll('.merchant-sidebar-nav a[href]')];
        function filter() {
            results.replaceChildren();
            function addLink(label, href) {
                if (!normalize(label).includes(normalize(query.value))) return;
                const link = document.createElement('a');
                link.href = href;
                link.textContent = label.trim();
                results.append(link);
            }
            for (const destination of destinations) addLink(destination.textContent, destination.href);
            let sectionTitle;
            for (const heading of document.querySelectorAll('main h2')) {
                if (!heading.getClientRects().length || !heading.textContent.trim() ||
                        !normalize(heading.textContent).includes(normalize(query.value))) continue;
                if (!sectionTitle) {
                    sectionTitle = document.createElement('strong');
                    sectionTitle.textContent = finder.dataset.sections;
                    results.append(sectionTitle);
                }
                if (!heading.id) {
                    let n = 1;
                    while (document.getElementById('merchant-section-' + n)) n++;
                    heading.id = 'merchant-section-' + n;
                }
                heading.tabIndex = -1;
                addLink(heading.textContent, '#' + encodeURIComponent(heading.id));
            }
            finder.querySelector('[data-find-empty]').hidden = results.childElementCount > 0;
        }
        opener.hidden = false;
        opener.addEventListener('click', () => {
            query.value = '';
            filter();
            finder.showModal();
            query.focus();
        });
        query.addEventListener('input', filter);
        results.addEventListener('click', () => finder.close());
    }
    const modelFilter = document.querySelector('[data-model-filter]');
    if (modelFilter) {
        const cards = [...document.querySelectorAll('.template-grid .template-card')];
        modelFilter.hidden = !cards.length;
        modelFilter.addEventListener('input', event => {
            const term = normalize(event.target.value);
            for (const card of cards) {
                const copy = [...card.querySelectorAll('h3,p,li')].map(node => node.textContent).join(' ');
                card.hidden = !normalize(copy).includes(term);
            }
            document.querySelector('[data-model-empty]').hidden = cards.some(card => !card.hidden);
        });
    }
    const colors = document.querySelector('.color-settings-form');
    if (colors) {
        function update() {
            for (const picker of colors.querySelectorAll('[type=color]')) {
                const clear = colors.elements['clear' + picker.name[0].toUpperCase() + picker.name.slice(1)];
                const preview = picker.name === 'productTextColor' ? document.querySelector('#merchant-preview-label') :
                    document.querySelector('[data-color-preview="' + picker.name + '"]');
                if (preview) preview.style.color = clear.checked ? '' : picker.value;
                const caption = picker.parentElement.querySelector('.muted');
                if (caption && !clear.checked) caption.textContent = picker.value.toUpperCase();
                if (caption && clear.checked) caption.textContent = colors.dataset.automatic;
            }
        }
        colors.addEventListener('input', update);
        colors.addEventListener('change', update);
        update();
    }
    for (const button of document.querySelectorAll('[data-copy-order]')) {
        if (!navigator.clipboard?.writeText) continue;
        button.hidden = false;
        button.addEventListener('click', async () => {
            const order = button.closest('.merchant-order');
            const status = button.nextElementSibling;
            const lines = [order.querySelector('strong').textContent];
            for (const item of order.querySelectorAll('.merchant-order-item')) {
                lines.push('', item.querySelector('.merchant-order-item-header').innerText.trim());
                for (const field of item.querySelectorAll('.merchant-order-field')) {
                    const values = [...field.querySelectorAll('p,li > span')].map(node => node.textContent);
                    lines.push(field.querySelector('h3').textContent + ': ' + values.join(', '));
                }
            }
            try {
                await navigator.clipboard.writeText(lines.join('\n'));
                status.textContent = status.dataset.copyOk;
            } catch {
                status.textContent = status.dataset.copyError;
            }
        });
    }
})();
