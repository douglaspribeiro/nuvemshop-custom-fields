const form = document.querySelector('#store');
const nameInput = document.querySelector('#demo-name');
const finishInput = document.querySelector('#demo-finish');
nameInput.addEventListener('input', () => nameInput.setCustomValidity(''));
form.addEventListener('submit', event => {
  event.preventDefault();
  const name = nameInput.value.trim();
  if (!name) {
    nameInput.setCustomValidity(form.dataset.nameRequired);
    form.reportValidity();
    return;
  }
  document.querySelector('#order-name').textContent = name;
  document.querySelector('#order-finish').textContent = finishInput.value;
  document.querySelector('#receipt').focus();
  document.querySelector('#status').textContent = form.dataset.updated;
});
