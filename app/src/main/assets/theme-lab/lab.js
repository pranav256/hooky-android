'use strict';
const themes = window.HOOKY_THEMES;
const storage = {
  read(key, fallback) { try { return JSON.parse(localStorage.getItem(key)) ?? fallback; } catch { return fallback; /* An unavailable or damaged preference should still leave the collection usable. */ } },
  write(key, value) { try { localStorage.setItem(key, JSON.stringify(value)); } catch { document.getElementById('choice-message').textContent = 'This browser could not save your choice. Note the direction name.'; } },
};
let favorites = storage.read('hooky-theme-favorites', []);
let choice = storage.read('hooky-theme-choice', null);
let current = themes[0];
let currentScreen = 'results';
let onlyFavorites = false;
const grid = document.getElementById('theme-grid');
const detail = document.getElementById('detail');
const collection = document.getElementById('collection');
const frame = document.getElementById('preview');

function renderGrid() {
  const shown = themes.filter(theme => !onlyFavorites || favorites.includes(theme.id));
  document.getElementById('collection-count').textContent = onlyFavorites ? `${shown.length} favourites` : 'All 10 directions';
  grid.replaceChildren();
  for (const theme of shown) {
    const article = document.createElement('article');
    article.className = 'theme-card';
    article.innerHTML = `<button class="theme-open" data-theme="${theme.id}" aria-label="Preview ${theme.name}"><div class="theme-shot"><img src="shots/${theme.id}.jpg" alt="${theme.name} studio mockup" loading="lazy"><span class="theme-number">${theme.number}</span><span class="theme-mood">${theme.mood}</span></div><div class="theme-card-copy"><span class="theme-family">${theme.family}</span><h2>${theme.name}<span aria-hidden="true">↗</span></h2><p>${theme.description}</p><small>From Eidova / ${theme.source}</small></div></button><button class="card-favorite" aria-label="Save ${theme.name} as favourite" aria-pressed="${favorites.includes(theme.id)}" data-favorite="${theme.id}">${favorites.includes(theme.id) ? '♥' : '♡'}</button>`;
    if (choice === theme.id) article.classList.add('chosen');
    grid.append(article);
  }
  if (!shown.length) grid.innerHTML = '<p class="no-favorites">Open any direction and save it as a favourite. Your shortlist will appear here.</p>';
}

function updateControls() {
  document.getElementById('direction-title').textContent = `${current.number} / ${current.name}`;
  document.getElementById('direction-origin').textContent = `Eidova · ${current.source}`;
  document.getElementById('direction-description').textContent = current.description;
  const favorite = document.getElementById('favorite');
  favorite.setAttribute('aria-pressed', String(favorites.includes(current.id)));
  favorite.textContent = favorites.includes(current.id) ? '♥ Saved favourite' : '♡ Save favourite';
  document.querySelectorAll('[data-screen]').forEach(button => button.setAttribute('aria-pressed', String(button.dataset.screen === currentScreen)));
  document.getElementById('choose').textContent = choice === current.id ? 'Chosen direction ✓' : 'Choose this direction';
  document.getElementById('choice-message').textContent = choice ? `Your choice: ${themes.find(t => t.id === choice)?.name}. Saved for the next implementation.` : 'Save a favourite to keep your choice on this device.';
}

function showTheme(theme, screen = currentScreen, focus = true) {
  current = theme;
  currentScreen = screen;
  collection.hidden = true;
  detail.hidden = false;
  document.body.classList.add('previewing');
  frame.src = `preview.html?theme=${theme.id}&screen=${screen}`;
  updateControls();
  history.replaceState(null, '', `#${theme.id}/${screen}`);
  if (focus) document.getElementById('back').focus();
}
function toggleFavorite(id) {
  favorites = favorites.includes(id) ? favorites.filter(value => value !== id) : [...favorites, id];
  storage.write('hooky-theme-favorites', favorites);
  updateControls();
  renderGrid();
}

grid.addEventListener('click', event => {
  const favorite = event.target.closest('[data-favorite]');
  if (favorite) { toggleFavorite(favorite.dataset.favorite); return; }
  const button = event.target.closest('[data-theme]');
  if (button) showTheme(themes.find(theme => theme.id === button.dataset.theme));
});
document.getElementById('back').addEventListener('click', () => {
  detail.hidden = true; collection.hidden = false; frame.src = 'about:blank'; document.body.classList.remove('previewing');
  history.replaceState(null, '', location.pathname); renderGrid(); document.querySelector(`[data-theme="${current.id}"]`)?.focus();
});
document.getElementById('shortlist-toggle').addEventListener('click', event => { onlyFavorites = !onlyFavorites; event.currentTarget.setAttribute('aria-pressed', String(onlyFavorites)); renderGrid(); });
document.getElementById('favorite').addEventListener('click', () => toggleFavorite(current.id));
document.getElementById('choose').addEventListener('click', () => { choice = current.id; storage.write('hooky-theme-choice', choice); updateControls(); });
document.getElementById('next-theme').addEventListener('click', () => showTheme(themes[(themes.indexOf(current) + 1) % themes.length]));
document.querySelectorAll('[data-screen]').forEach(button => button.addEventListener('click', () => showTheme(current, button.dataset.screen, false)));
window.addEventListener('message', event => {
  if (event.source !== frame.contentWindow || event.origin !== location.origin) return;
  if (event.data?.close) { document.getElementById('back').click(); return; }
  if (!['import', 'processing', 'results', 'error'].includes(event.data?.screen)) return;
  currentScreen = event.data.screen; updateControls(); history.replaceState(null, '', `#${current.id}/${currentScreen}`);
});
document.addEventListener('keydown', event => { if (event.key === 'Escape' && !detail.hidden) document.getElementById('back').click(); });
renderGrid();
const [initialId, initialScreen] = location.hash.slice(1).split('/');
const initial = themes.find(theme => theme.id === initialId);
if (initial) showTheme(initial, ['import', 'processing', 'results', 'error'].includes(initialScreen) ? initialScreen : 'results', false);
