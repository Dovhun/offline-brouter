'use strict';

const fs = require('fs');
const assert = require('assert');

// 1. Verify index.html script load order & real DOM attributes
const indexHtml = fs.readFileSync('app/src/main/assets/web/index.html', 'utf8');
const i18nIdx = indexHtml.indexOf('src="i18n.js"');
const modalsIdx = indexHtml.indexOf('src="i18n-modals.js"');
assert.ok(i18nIdx > 0 && modalsIdx > i18nIdx, 'i18n-modals.js must load after i18n.js in index.html');
assert.ok(indexHtml.includes('data-i18n="[data-browse]trackasroute.browse"'), 'custom-file-label data-browse attribute must exist');
assert.ok(indexHtml.includes('id="loadedittrack"') && indexHtml.includes('id="loadNogos"'));

function mkEl(text, attrs = {}) {
    const map = Object.assign({}, attrs);
    return {
        textContent: text,
        checked: true,
        type: attrs.type || '',
        onclick: null,
        getAttribute: k => (Object.prototype.hasOwnProperty.call(map, k) ? map[k] : null),
        setAttribute: (k, v) => { map[k] = String(v); },
    };
}

// Build mock DOM elements for #loadedittrack and #loadNogos
const elements = {
    '#loadedittrack .modal-title': mkEl('Load Track as Route'),
    '#loadedittrack label[data-i18n="trackasroute.file"]': mkEl('Trackfile'),
    '#loadedittrack label[data-i18n="trackasroute.tracklayer"]': mkEl('Track Layer'),
    '#loadedittrack label[data-i18n="trackasroute.explaintracklayer"]': mkEl('(show Track as separate Layer)'),
    '#loadedittrack label[data-i18n="trackasroute.showpois"]': mkEl("POI's"),
    '#loadedittrack label[data-i18n="trackasroute.explainpoi"]': mkEl("(show waypoints as POI's)"),
    '#bt_manual_collapse': mkEl('Tuning'),
    '#loadedittrack label[for="simplify_tolerance"]': mkEl('Fuzziness'),
    '#msg_busy': mkEl('Please wait!'),
    '#loadedittrack .modal-footer button[data-dismiss="modal"]': mkEl('Close'),
    '#submitLoadEditTrack': mkEl('Load Track as Route'),
    '#loadNogos .modal-title': mkEl('Load no-go areas'),
    '#loadNogos legend[data-i18n="loadNogos.source"]': mkEl('Source'),
    '#loadNogos label[for="nogoURL"]': mkEl('URL'),
    '#loadNogos p[data-i18n="modal.or"]': mkEl('or'),
    '#loadNogos label[data-i18n="loadNogos.file"]': mkEl('File (.geojson)'),
    '#loadNogos legend[data-i18n="loadNogos.defaultProperties"]': mkEl('Default properties'),
    '#loadNogos label[for="nogoWeight"]': mkEl('No-go weight (-1 means impassable):'),
    '#loadNogos label[for="nogoRadius"]': mkEl('No-go radius for points (in meters):'),
    '#loadNogos label[for="nogoBuffer"]': mkEl('Buffer no-go areas (in meters):'),
    '#loadNogos .modal-footer button[data-dismiss="modal"]': mkEl('Close'),
    '#submitNogos': mkEl('Load'),
};

const trackFileInput = mkEl('', { type: 'file', id: 'loadedittrackFile' });
const trackToggle = mkEl('', { type: 'checkbox', id: 'cb_showtracklayer' });
let submitClicks = 0;
elements['#submitLoadEditTrack'].onclick = () => { submitClicks++; };

const trackFileLabel = mkEl('carpathians.gpx', { 'data-browse': 'Browse' });
const nogoFileLabel = mkEl('', { 'data-browse': 'Browse' });
const closeBtn1 = mkEl('×', { 'aria-label': 'Close' });
const closeBtn2 = mkEl('×', { 'aria-label': 'Close' });
const nogoError = mkEl('');

const bodyClasses = new Set();
const bodyEl = {
    classList: {
        contains: c => bodyClasses.has(c),
        add: c => bodyClasses.add(c),
        remove: c => bodyClasses.delete(c),
    },
};

const modalNodes = { loadedittrack: { id: 'loadedittrack' }, loadNogos: { id: 'loadNogos' }, nogoError };
const observers = [];
let takeRecordsCount = 0;
let modalOpenCalls = [];
let lang = 'uk';
let anyModalShown = false;

global.window = global;
global.MutationObserver = function (cb) {
    const inst = {
        cb,
        target: null,
        observe(target) { this.target = target; },
        takeRecords() { takeRecordsCount++; return []; },
    };
    observers.push(inst);
    return inst;
};
const jqHandlers = {};
let jqModalHideCalls = 0;
let jqModalAvailable = true;
global.$ = sel => ({
    on(events, _sel, fn) {
        events.split(/\s+/).forEach(ev => { (jqHandlers[ev] = jqHandlers[ev] || []).push(fn); });
    },
    modal: jqModalAvailable
        ? action => { if (sel === '.modal.show' && action === 'hide') jqModalHideCalls++; }
        : undefined,
});
global.i18next = { on() {} };
let fallbackDismissClicks = 0;
let fallbackCloseClicks = 0;
let fallbackHasDismiss = true;
const mockOpenModalEl = {
    querySelector: sel => {
        if (sel === '[data-dismiss="modal"]' && fallbackHasDismiss) return { click: () => { fallbackDismissClicks++; } };
        if (sel === '.close') return { click: () => { fallbackCloseClicks++; } };
        return null;
    },
};
global.document = {
    readyState: 'complete',
    body: bodyEl,
    getElementById: id => modalNodes[id] || null,
    querySelector: sel => {
        if (sel === '.modal.show') return anyModalShown ? mockOpenModalEl : null;
        return elements[sel] || null;
    },
    querySelectorAll: sel => {
        if (sel.includes('.custom-file-label')) return [trackFileLabel, nogoFileLabel];
        if (sel.includes('button.close')) return [closeBtn1, closeBtn2];
        return [];
    },
};
global.AndroidBridge = {
    getAppLanguage: () => lang,
    openLanguagePicker: () => {},
    setWebModalOpen: open => { modalOpenCalls.push(open); },
};

eval(fs.readFileSync('app/src/main/assets/web/i18n.js', 'utf8'));
eval(fs.readFileSync('app/src/main/assets/web/i18n-modals.js', 'utf8'));

// 2. Ukrainian localization on initial load
assert.strictEqual(elements['#loadedittrack .modal-title'].textContent, 'Завантажити трек як маршрут');
assert.strictEqual(elements['#loadedittrack label[data-i18n="trackasroute.file"]'].textContent, 'Файл треку');
assert.strictEqual(elements['#loadedittrack label[data-i18n="trackasroute.tracklayer"]'].textContent, 'Шар треку');
assert.strictEqual(elements['#loadedittrack label[data-i18n="trackasroute.explaintracklayer"]'].textContent, '(показувати трек окремим шаром)');
assert.strictEqual(elements['#loadedittrack label[data-i18n="trackasroute.showpois"]'].textContent, 'Точки інтересу (POI)');
assert.strictEqual(elements['#loadedittrack label[data-i18n="trackasroute.explainpoi"]'].textContent, '(показувати шляхові точки як POI)');
assert.strictEqual(elements['#bt_manual_collapse'].textContent, 'Тонке налаштування');
assert.strictEqual(elements['#loadedittrack label[for="simplify_tolerance"]'].textContent, 'Допуск спрощення');
assert.strictEqual(elements['#msg_busy'].textContent, 'Зачекайте!');
assert.strictEqual(elements['#loadedittrack .modal-footer button[data-dismiss="modal"]'].textContent, 'Закрити');
assert.strictEqual(elements['#submitLoadEditTrack'].textContent, 'Завантажити як маршрут');

// Browse attribute translated without touching chosen filename text
assert.strictEqual(trackFileLabel.getAttribute('data-browse'), 'Огляд');
assert.strictEqual(trackFileLabel.textContent, 'carpathians.gpx');
assert.strictEqual(nogoFileLabel.getAttribute('data-browse'), 'Огляд');
assert.strictEqual(closeBtn1.getAttribute('aria-label'), 'Закрити');

// No-go areas modal in Ukrainian
assert.strictEqual(elements['#loadNogos .modal-title'].textContent, 'Завантажити заборонені зони');
assert.strictEqual(elements['#loadNogos legend[data-i18n="loadNogos.source"]'].textContent, 'Джерело');
assert.strictEqual(elements['#loadNogos p[data-i18n="modal.or"]'].textContent, 'або');
assert.strictEqual(elements['#loadNogos label[data-i18n="loadNogos.file"]'].textContent, 'Файл (.geojson)');
assert.strictEqual(elements['#loadNogos legend[data-i18n="loadNogos.defaultProperties"]'].textContent, 'Параметри за замовчуванням');
assert.strictEqual(elements['#submitNogos'].textContent, 'Завантажити');

// Inputs & click bindings untouched
assert.strictEqual(trackFileInput.type, 'file');
assert.strictEqual(trackToggle.checked, true);
elements['#submitLoadEditTrack'].onclick();
assert.strictEqual(submitClicks, 1);

// 3. Upstream i18next overwrite recovery (including dynamic #nogoError) without looping
elements['#loadedittrack .modal-title'].textContent = 'Load Track as Route';
trackFileLabel.setAttribute('data-browse', 'Browse');
nogoError.textContent = 'Missing file or URL.';
observers.find(o => o.target === modalNodes.loadedittrack).cb();
assert.strictEqual(elements['#loadedittrack .modal-title'].textContent, 'Завантажити трек як маршрут');
assert.strictEqual(trackFileLabel.getAttribute('data-browse'), 'Огляд');
assert.strictEqual(nogoError.textContent, 'Не вказано файл або URL.');
assert.ok(takeRecordsCount >= 1);

// 4. Switch to English restores exact original English strings
lang = 'en';
window.AppI18n.refresh();
assert.strictEqual(elements['#loadedittrack .modal-title'].textContent, 'Load Track as Route');
assert.strictEqual(elements['#bt_manual_collapse'].textContent, 'Tuning');
assert.strictEqual(elements['#loadedittrack label[for="simplify_tolerance"]'].textContent, 'Fuzziness');
assert.strictEqual(elements['#submitLoadEditTrack'].textContent, 'Load Track as Route');
assert.strictEqual(elements['#loadNogos .modal-title'].textContent, 'Load no-go areas');
assert.strictEqual(elements['#loadNogos p[data-i18n="modal.or"]'].textContent, 'or');
assert.strictEqual(elements['#submitNogos'].textContent, 'Load');
assert.strictEqual(trackFileLabel.getAttribute('data-browse'), 'Browse');
assert.strictEqual(trackFileLabel.textContent, 'carpathians.gpx');
assert.strictEqual(closeBtn2.getAttribute('aria-label'), 'Close');

// 5. Bootstrap modal open/close toggles native Data Manager FAB visibility cleanly
modalOpenCalls = [];
anyModalShown = true;
bodyEl.classList.add('modal-open');
(jqHandlers['show.bs.modal'] || []).forEach(fn => fn());
assert.deepStrictEqual(modalOpenCalls, [true]);

anyModalShown = false;
bodyEl.classList.remove('modal-open');
(jqHandlers['hidden.bs.modal'] || []).forEach(fn => fn());
assert.deepStrictEqual(modalOpenCalls, [true, false]);

// 6. window.closeActiveWebModal(): returns false when closed, uses jQuery .modal('hide') when open, falls back to dismiss/close click
assert.strictEqual(window.closeActiveWebModal(), false);
assert.strictEqual(jqModalHideCalls, 0);

anyModalShown = true;
assert.strictEqual(window.closeActiveWebModal(), true);
assert.strictEqual(jqModalHideCalls, 1);

jqModalAvailable = false;
fallbackHasDismiss = true;
assert.strictEqual(window.closeActiveWebModal(), true);
assert.strictEqual(fallbackDismissClicks, 1);

fallbackHasDismiss = false;
assert.strictEqual(window.closeActiveWebModal(), true);
assert.strictEqual(fallbackCloseClicks, 1);

anyModalShown = false;
assert.strictEqual(window.closeActiveWebModal(), false);

console.log('ALL_IMPORT_MODAL_I18N_TESTS_PASSED');
