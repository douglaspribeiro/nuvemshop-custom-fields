const button = document.querySelector('[data-key]');
button.addEventListener('click', async () => {
    button.disabled = true;
    const message = document.querySelector('[role=status]');
    try {
        if (await Notification.requestPermission() !== 'granted') throw new Error();
        const scope = '/avise-me/browser/' + button.dataset.id + '/';
        const registration = await navigator.serviceWorker.register(scope + 'worker.js', {scope});
        const worker = registration.installing || registration.waiting;
        if (!registration.active && worker) await new Promise((resolve, reject) => {
            worker.addEventListener('statechange', () => {
                if (worker.state === 'activated') resolve();
                if (worker.state === 'redundant') reject();
            });
        });
        const key = button.dataset.key.replace(/-/g, '+').replace(/_/g, '/');
        const subscription = await registration.pushManager.getSubscription() || await registration.pushManager.subscribe({
            userVisibleOnly: true, applicationServerKey: Uint8Array.from(atob(key), c => c.charCodeAt(0))
        });
        const result = await fetch('/avise-me/ativar', {method: 'POST', headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({token: new URLSearchParams(location.search).get('token'), endpoint: subscription.endpoint})});
        if (!result.ok) throw new Error();
        message.textContent = 'Pronto! Você também receberá o aviso neste navegador.';
    } catch {
        message.textContent = 'O navegador não foi ativado. Seu aviso por e-mail continua cadastrado.';
        button.disabled = false;
    }
});
