'use strict';

const fs = require('fs');
const assert = require('assert');

function makeEl(tag, id) {
    return {
        tagName: tag.toUpperCase(), id: id || '', className: '', style: {}, children: [],
        attrs: {}, listeners: {}, disabled: false, _text: '', _inner: '',
        setAttribute(k, v) { this.attrs[k] = String(v); },
        addEventListener(ev, fn) { (this.listeners[ev] = this.listeners[ev] || []).push(fn); },
        click() { if (!this.disabled) (this.listeners.click || []).forEach(fn => fn({ preventDefault() {}, stopPropagation() {} })); },
        appendChild(c) { this.children.push(c); return c; },
        get textContent() { return this.children.length ? this.children.map(c => c.textContent).join('') : this._text; },
        set textContent(v) { this._text = String(v); this.children = []; },
        get innerHTML() { return this._inner; },
        set innerHTML(v) { this._inner = String(v); this.children = []; this._text = ''; },
    };
}

const byId = {};
function reg(id, tag = 'div', text = '') {
    const e = makeEl(tag, id);
    e._text = text;
    e._inner = text;
    byId[id] = e;
    return e;
}

reg('message');
reg('stats-container');
const statsInfo = reg('stats-info');
statsInfo._inner = '<div>Start drawing</div>';
reg('distance', 'span', '57,5');
reg('totaltime', 'span', '2:16');
reg('ascend', 'span', '194');
reg('plainascend', 'span', '-17');
reg('totalenergy', 'span', '0,5');
reg('meanenergy', 'span', '0,9');
reg('cost', 'span', '12345');
reg('meancostfactor', 'span', '1,2');
const langBtn = reg('appLangBtn', 'button', 'EN');

let currentLang = 'uk';
let onlineFlag = true;
let clearedCount = 0;
let lastTarget = null;
const downloadRequests = [];
let cancelCalls = 0;
let langPickerCalls = 0;
let rerouteCalls = 0;
const firedEvents = [];

global.document = {
    body: makeEl('body'),
    getElementById: id => byId[id] || null,
    createElement: tag => makeEl(tag),
    createTextNode: text => ({ textContent: String(text) }),
};
global.window = global;
Object.defineProperty(global, 'navigator', { value: { onLine: true, language: 'en-US' }, configurable: true });
global.L = { BRouter: { ABORTED_ERROR: 'aborted' }, DomEvent: { disableClickPropagation() {} } };
global.AndroidBridge = {
    getAppLanguage: () => currentLang,
    openLanguagePicker: () => { langPickerCalls++; },
    isOnline: () => onlineFlag,
    clearCachedRoute: () => { clearedCount++; },
    resolveMissingTile: (msg) => {
        if (msg.includes('E30_N45')) {
            return JSON.stringify({
                tileId: 'E30_N45', tileFile: 'E30_N45.rd5',
                missingTiles: ['E30_N45', 'E30_N50'],
                missingTileFiles: ['E30_N45.rd5', 'E30_N50.rd5'],
                cappedExtra: 0, isUkraine: true,
                primaryId: 'ua_kyiv', primaryName: 'Київська область', primaryNameEn: 'Kyiv Oblast',
                regions: [{
                    id: 'ua_kyiv', nameUk: 'Київська область', shortUk: 'Київська обл.',
                    nameEn: 'Kyiv Oblast', shortEn: 'Kyiv Oblast',
                }],
            });
        }
        if (msg.includes('E5_N45')) {
            return JSON.stringify({
                tileId: 'E5_N45', tileFile: 'E5_N45.rd5',
                missingTiles: ['E5_N45'], missingTileFiles: ['E5_N45.rd5'],
                cappedExtra: 0, isUkraine: false, primaryId: null, primaryName: null, regions: [],
            });
        }
        return '';
    },
    openDataManagerForTarget: (...args) => { lastTarget = args; },
    downloadMissingRd5: (json) => { downloadRequests.push(JSON.parse(json)); },
    cancelMissingRd5Download: () => { cancelCalls++; },
};
global.OfflineBRouterBridge = {
    getMapCenter: () => ({ lat: 50.12, lon: 30.32 }),
    getViewportJson: () => JSON.stringify({ lat: 50.12, lon: 30.32, bounds: { west: 30.0, south: 49.5, east: 31.0, north: 50.6 } }),
};

function Message(id) { this.id = id; }
Message.prototype.showError = function (e) { this._orig = e; };
Message.prototype.hide = function () { byId.message.textContent = ''; };
function TrackStats() {}
TrackStats.prototype.update = function (p, s) { this._updated = s.length; };
function Routing() {}
Routing.prototype.onAdd = function () { return this; };
Routing.prototype.clear = function () {};
Routing.prototype.getWaypoints = () => [{ lat: 50.4501, lng: 30.5234 }, { lat: 49.7989, lng: 30.1153 }];
Routing.prototype.fire = (ev, data) => { firedEvents.push([ev, data]); };
Routing.prototype.rerouteAllSegments = function (cb) { rerouteCalls++; cb(null); };
global.BR = { Message, TrackStats, Routing, message: new Message('message') };

eval(fs.readFileSync('app/src/main/assets/web/i18n.js', 'utf8'));
eval(fs.readFileSync('app/src/main/assets/web/route-fallback-ui.js', 'utf8'));
eval(fs.readFileSync('app/src/main/assets/web/route-fallback.js', 'utf8'));

const routing = new Routing().onAdd();
const stats = new TrackStats();

function findByClass(node, cls) {
    if (!node) return null;
    if ((node.className || '').split(/\s+/).includes(cls)) return node;
    for (const c of (node.children || [])) {
        const hit = findByClass(c, cls);
        if (hit) return hit;
    }
    return null;
}

// 1. Ukrainian mode: navbar pill shows УК, comma decimal separator, Ukrainian oblast short name & buttons
assert.strictEqual(langBtn.textContent, 'УК');
langBtn.click();
assert.strictEqual(langPickerCalls, 1);
currentLang = 'uk';
BR.message.showError(new Error('datafile E30_N45.rd5 not found'));
assert.strictEqual(byId['stats-container'].style.display, 'none');
assert.strictEqual(byId.distance.textContent, '-');
assert.ok(byId['stats-info'].textContent.includes('Маршрут не побудовано · пряма '));
assert.ok(byId['stats-info'].textContent.includes(','));
assert.strictEqual(clearedCount, 1);

let dlBtn = findByClass(byId.message, 'offline-tile-dl-btn');
let secBtn = findByClass(byId.message, 'offline-tile-secondary-btn');
assert.ok(findByClass(byId.message, 'offline-tile-text').textContent.includes('Київська обл.'));
assert.strictEqual(dlBtn.textContent, 'Завантажити .rd5 (2 шт.)');
assert.strictEqual(secBtn.textContent, 'Вся область');

// 2. Live switch to English updates navbar pill (EN), active banner, and failed-route stats bar with dot decimal
currentLang = 'en';
window.AppI18n.refresh();
assert.strictEqual(langBtn.textContent, 'EN');
assert.ok(byId['stats-info'].textContent.includes('Route not calculated · straight line '));
assert.ok(/\d+\.\d km/.test(byId['stats-info'].textContent));
assert.ok(findByClass(byId.message, 'offline-tile-text').textContent.includes('Kyiv Oblast'));
assert.strictEqual(findByClass(byId.message, 'offline-tile-dl-btn').textContent, 'Download .rd5 (2 files)');
assert.strictEqual(findByClass(byId.message, 'offline-tile-secondary-btn').textContent, 'Full region');

// Secondary button opens Regions pre-focused on ua_kyiv
findByClass(byId.message, 'offline-tile-secondary-btn').click();
assert.strictEqual(lastTarget[6], 0);
assert.strictEqual(lastTarget[7], 'ua_kyiv');

// 3. Download progress, cancel, error retry, and auto-reroute (EN)
findByClass(byId.message, 'offline-tile-dl-btn').click();
assert.deepStrictEqual(downloadRequests[0], ['E30_N45', 'E30_N50']);
assert.strictEqual(window.OfflineRouteFallback.isDownloading(), true);

window.__onRd5DownloadProgress({
    status: 'running',
    headline: 'Downloading .rd5 1/2: E30_N45.rd5',
    detail: '42% (18.4 MB / 43.2 MB)',
    percent: 42,
});
assert.ok(findByClass(byId.message, 'offline-tile-progress').textContent.includes('42%'));
assert.strictEqual(findByClass(byId.message, 'offline-tile-bar-fill').style.width, '42%');

const cancelBtn = findByClass(byId.message, 'offline-tile-cancel-btn');
assert.strictEqual(cancelBtn.textContent, 'Cancel');
cancelBtn.click();
assert.strictEqual(cancelCalls, 1);
window.__onRd5DownloadProgress({ status: 'cancelled', message: 'Download cancelled.' });
assert.strictEqual(window.OfflineRouteFallback.isDownloading(), false);
assert.ok(findByClass(byId.message, 'offline-tile-muted').textContent.includes('cancelled'));

// Error & retry -> succeed -> dismiss banner + auto-reroute + restore stats
findByClass(byId.message, 'offline-tile-dl-btn').click();
window.__onRd5DownloadProgress({ status: 'failed', message: 'Connection reset by peer' });
assert.ok(findByClass(byId.message, 'offline-tile-error').textContent.includes('Connection reset'));

findByClass(byId.message, 'offline-tile-dl-btn').click();
window.__onRd5DownloadProgress({ status: 'succeeded', percent: 100, message: 'Downloaded 2 routing tiles' });
assert.strictEqual(byId.message.textContent, '');
assert.strictEqual(rerouteCalls, 1);
assert.strictEqual(firedEvents[0][0], 'routing:rerouteSegmentEnd');
assert.strictEqual(firedEvents[0][1].err, null);

stats.update(null, [{}]);
assert.strictEqual(byId['stats-info'].innerHTML, '<div>Start drawing</div>');

// 4. Offline + foreign tile in EN & UK
onlineFlag = false;
currentLang = 'en';
BR.message.showError(new Error('datafile E5_N45.rd5 not found'));
assert.strictEqual(findByClass(byId.message, 'offline-tile-dl-btn').disabled, true);
assert.strictEqual(findByClass(byId.message, 'offline-tile-dl-btn').textContent, 'Download .rd5 (offline)');
assert.strictEqual(findByClass(byId.message, 'offline-tile-secondary-btn').textContent, 'Advanced');
findByClass(byId.message, 'offline-tile-secondary-btn').click();
assert.strictEqual(lastTarget[6], 2);
assert.strictEqual(lastTarget[8], 'E5_N45');

currentLang = 'uk';
window.AppI18n.refresh();
assert.strictEqual(findByClass(byId.message, 'offline-tile-dl-btn').textContent, 'Завантажити .rd5 (офлайн)');
assert.strictEqual(findByClass(byId.message, 'offline-tile-secondary-btn').textContent, 'Розширені');

findByClass(byId.message, 'close').click();
assert.strictEqual(byId.message.textContent, '');
routing.clear();

console.log('ALL_BILINGUAL_JS_TESTS_PASSED');
