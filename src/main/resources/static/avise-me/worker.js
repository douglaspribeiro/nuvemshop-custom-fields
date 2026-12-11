self.addEventListener('push', event => {
    event.waitUntil((async () => {
        const product = new URL('produto', self.registration.scope);
        const item = await fetch(product, {cache: 'no-store'}).then(response => response.ok ? response.json() : null)
            .catch(() => null);
        await self.registration.showNotification('Voltou ao estoque', {
            body: item?.label || 'Confira a disponibilidade na loja.',
            tag: self.registration.scope,
            data: {url: item?.url || new URL('abrir', self.registration.scope).href}
        });
    })());
});
self.addEventListener('notificationclick', event => {
    event.notification.close();
    const url = event.notification.data?.url;
    if (url && new URL(url).protocol === 'https:') event.waitUntil(clients.openWindow(url));
});
