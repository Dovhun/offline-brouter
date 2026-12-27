'use strict';

const fs = require('fs');
const assert = require('assert');

function createHarness(opts = {}) {
    const store = Object.assign({}, opts.storage || {});
    const localStorage = {
        getItem: k => (Object.prototype.hasOwnProperty.call(store, k) ? store[k] : null),
        setItem: (k, v) => { store[k] = String(v); },
        removeItem: k => { delete store[k]; },
        _dump: () => Object.assign({}, store),
    };

    function GridLayer(id) { this.id = id; }
    function MapLibreLayer(options) {
        this.options = options || {};
        this._handlers = {};
    }
    MapLibreLayer.prototype.on = function (ev, fn) { (this._handlers[ev] = this._handlers[ev] || []).push(fn); return this; };
    MapLibreLayer.prototype.addTo = function (map) { map.addLayer(this); return this; };

    const mapListeners = {};
    const activeSet = new Set();
    const map = {
        _container: { id: 'map' },
        hasLayer: l => activeSet.has(l),
        addLayer(l) {
            if (!activeSet.has(l)) {
                activeSet.add(l);
                const entry = layersControl && layersControl._layers.find(x => x.layer === l);
                if (entry && !entry.overlay) {
                    (mapListeners.baselayerchange || []).forEach(fn => fn({ layer: l, name: entry.name }));
                }
            }
            return this;
        },
        removeLayer(l) { activeSet.delete(l); return this; },
        on(ev, fn) { ev.split(/\s+/).forEach(e => { (mapListeners[e] = mapListeners[e] || []).push(fn); }); },
        getPane: () => ({ style: {} }),
        getCenter: () => ({ lat: 49.327, lng: 25.677, wrap() { return this; } }),
        getBounds: () => ({ getWest: () => 25.0, getSouth: () => 49.0, getEast: () => 26.0, getNorth: () => 49.6 }),
    };

    let layersControl = null;
    const legacyNameToIdMap = {
        'OpenStreetMap': 'standard',
        'OpenTopoMap': 'OpenTopoMap',
        'Esri World Imagery': 'Esri.WorldImagery',
    };

    function LayersControl(baseLayers, overlays) {
        this._layers = [];
        Object.keys(baseLayers).forEach(name => this._layers.push({ name, layer: baseLayers[name], overlay: false }));
        Object.keys(overlays).forEach(name => this._layers.push({ name, layer: overlays[name], overlay: true }));
    }
    LayersControl.prototype.addBaseLayer = function (layer, name) { this._layers.push({ name, layer, overlay: false }); };
    LayersControl.prototype.addOverlay = function (layer, name) { this._layers.push({ name, layer, overlay: true }); };
    LayersControl.prototype.removeLayer = function (layer) { this._layers = this._layers.filter(x => x.layer !== layer); };
    LayersControl.prototype.getActiveLayers = function () { return this._layers.filter(x => map.hasLayer(x.layer)); };
    LayersControl.prototype.getActiveBaseLayer = function () { return this.getActiveLayers().find(x => !x.overlay) || null; };
    LayersControl.prototype.toLayerString = function (e) { return e.layer.id || e.name; };
    LayersControl.prototype.getLayerById = function (id) { return this._layers.find(x => x.layer.id === id) || null; };
    LayersControl.prototype.getLayer = function (name) { return this._layers.find(x => x.name === name) || null; };
    LayersControl.prototype.getLayerByLegacyName = function (name) {
        const id = legacyNameToIdMap[name];
        return id ? this.getLayerById(id) : null;
    };
    LayersControl.prototype.getLayerFromString = function (str) {
        return this.getLayerById(str) || this.getLayer(str) || this.getLayerByLegacyName(str);
    };
    LayersControl.prototype.removeActiveLayers = function () {
        this.getActiveLayers().forEach(x => map.removeLayer(x.layer));
    };
    LayersControl.prototype.activateLayer = function (entry) {
        if (!entry.overlay) {
            this.getActiveLayers().filter(x => !x.overlay && x.layer !== entry.layer).forEach(x => map.removeLayer(x.layer));
        }
        map.addLayer(entry.layer);
    };
    LayersControl.prototype.activateDefaultBaseLayer = function () {
        if (!this.getActiveBaseLayer() && this._layers.length) {
            const firstBase = this._layers.find(x => !x.overlay);
            if (firstBase) this.activateLayer(firstBase);
        }
    };
    LayersControl.prototype.loadActiveLayers = function () {
        const raw = localStorage.getItem('map/activeLayers');
        if (!raw) return;
        JSON.parse(raw).forEach(s => { const e = this.getLayerFromString(s); if (e) this.activateLayer(e); });
    };

    function Hash(m, options) { this.map = m; this.options = options || {}; }
    Hash.prototype.formatLayers = function () {
        return this.options.layersControl.getActiveLayers()
            .filter(t => t.layer instanceof GridLayer || t.layer.id)
            .map(t => encodeURIComponent(this.options.layersControl.toLayerString(t)))
            .join(',');
    };
    Hash.prototype.activateLayers = function (layers) {
        const lc = this.options.layersControl;
        let hasBase = false;
        lc.removeActiveLayers();
        (layers || []).forEach(t => { if (t) { lc.activateLayer(t); if (!t.overlay) hasBase = true; } });
        if (!hasBase) lc.activateDefaultBaseLayer();
    };

    global.window = global;
    global.localStorage = localStorage;
    global.location = { hash: opts.hash || '' };
    global.XMLHttpRequest = function () {
        this.open = () => {};
        this.send = () => { this.status = 200; this.responseText = JSON.stringify({ version: 8, sources: { protomaps: { type: 'vector' } }, layers: [] }); };
    };
    global.AndroidBridge = { getLayerStatusJson: () => JSON.stringify({ base: opts.hasBase !== false, contours: !!opts.hasContours }) };
    global.OfflineHybridStyle = { buildHybridStyle: () => ({ version: 8, sources: {}, layers: [] }) };
    global.L = {
        GridLayer,
        Map: { addInitHook: () => {} },
        BRouter: { prototype: {} },
        Hash,
        maplibreGL: o => new MapLibreLayer(o),
    };
    global.BR = {
        conf: { initialMapLocation: [48.9226, 24.7111] },
        confLayers: { defaultBaseLayers: ['standard', 'OpenTopoMap', 'Stamen.Terrain', 'Esri.WorldImagery'], leafletProvidersIncludeList: ['Stamen.Terrain'], legacyNameToIdMap, tree: { 'base-layers': { 'worldwide-international': ['Stamen.Terrain'] } } },
        layerIndex: { 'Stamen.Terrain': {} },
        layersTab: (cfg, base, overlays) => { layersControl = new LayersControl(base, overlays); return layersControl; },
        Map: {
            initMap() {
                const base = {
                    'OpenStreetMap': new GridLayer('standard'),
                    'OpenTopoMap': new GridLayer('OpenTopoMap'),
                    'Esri World Imagery': new GridLayer('Esri.WorldImagery'),
                };
                const overlays = { 'Cycling (Waymarked Trails)': new GridLayer('Waymarked_Trails-Cycling') };
                const lc = BR.layersTab({}, base, overlays);
                return { map, layersControl: lc };
            },
        },
    };
    global.document = { getElementById: () => null };

    eval(fs.readFileSync('app/src/main/assets/web/pmtiles-layers.js', 'utf8'));
    eval(fs.readFileSync('app/src/main/assets/web/layer-persistence.js', 'utf8'));
    eval(fs.readFileSync('app/src/main/assets/web/app-bridge.js', 'utf8'));

    const ctx = BR.Map.initMap();
    const hashObj = new L.Hash(ctx.map, { layersControl: ctx.layersControl });
    if (!global.location.hash) {
        ctx.layersControl.loadActiveLayers();
    } else {
        const tokens = window.OfflineLayerPersistence.parseHashLayerTokens();
        const entries = tokens.map(tok => ctx.layersControl.getLayerFromString(tok)).filter(Boolean);
        hashObj.activateLayers(entries);
    }
    ctx.layersControl.activateDefaultBaseLayer();
    return { ctx, hashObj, localStorage, store };
}

// 1. Fresh launch defaults to Offline Vector (PMTiles)
{
    const { ctx, hashObj } = createHarness();
    const active = ctx.layersControl.getActiveBaseLayer();
    assert.strictEqual(active.name, 'Offline Vector (PMTiles)');
    assert.strictEqual(active.layer.id, 'offline_vector');
    assert.strictEqual(hashObj.formatLayers(), 'offline_vector');
}

// 2. Selecting Esri Hybrid serializes esri_hybrid into L.Hash and survives reload + preserves overlays
{
    const first = createHarness();
    const hybrid = first.ctx.layersControl.getLayerFromString('esri_hybrid');
    const cycling = first.ctx.layersControl.getLayerFromString('Waymarked_Trails-Cycling');
    assert.ok(hybrid, 'esri_hybrid must be discoverable by id');
    first.ctx.layersControl.activateLayer(hybrid);
    first.ctx.layersControl.activateLayer(cycling);
    const serialized = first.hashObj.formatLayers();
    assert.strictEqual(serialized, 'esri_hybrid,Waymarked_Trails-Cycling');
    assert.strictEqual(first.localStorage.getItem('offline/activeBaseLayer'), 'esri_hybrid');

    const reloaded = createHarness({
        hash: '#map=13/49.3270/25.6770/' + serialized + '&lonlats=25.68,49.32&profile=gravel',
        storage: first.localStorage._dump(),
    });
    assert.strictEqual(reloaded.ctx.layersControl.getActiveBaseLayer().layer.id, 'esri_hybrid');
    assert.deepStrictEqual(
        reloaded.ctx.layersControl.getActiveLayers().map(x => x.layer.id),
        ['esri_hybrid', 'Waymarked_Trails-Cycling']
    );
}

// 3. All 5 base layers survive reload (both via hash and via empty-layer-segment hash fallback)
for (const expectedId of ['offline_vector', 'esri_hybrid', 'Esri.WorldImagery', 'standard', 'OpenTopoMap']) {
    const withHash = createHarness({ hash: `#map=12/49.3/25.6/${expectedId}&profile=trekking` });
    assert.strictEqual(withHash.ctx.layersControl.getActiveBaseLayer().layer.id, expectedId, `hash reload failed for ${expectedId}`);

    const emptyHashSlot = createHarness({
        hash: '#map=12/49.3/25.6/&lonlats=25.6,49.3',
        storage: { 'offline/activeBaseLayer': expectedId },
    });
    assert.strictEqual(emptyHashSlot.ctx.layersControl.getActiveBaseLayer().layer.id, expectedId, `empty-hash fallback failed for ${expectedId}`);
}

// 4. Legacy localStorage migration ('Offline Grid' / 'Terrain (Stamen)' -> offline_vector; 'Esri Hybrid (Satellite + OSM)' -> esri_hybrid)
{
    const legacyStamen = createHarness({ storage: { 'map/activeLayers': JSON.stringify(['Terrain (Stamen)']) } });
    assert.strictEqual(legacyStamen.ctx.layersControl.getActiveBaseLayer().layer.id, 'offline_vector');
    assert.deepStrictEqual(JSON.parse(legacyStamen.localStorage.getItem('map/activeLayers')), ['offline_vector']);

    const legacyHybrid = createHarness({
        hash: '#map=13/49.3/25.6/&lonlats=25.6,49.3',
        storage: { 'map/activeLayers': JSON.stringify(['Esri Hybrid (Satellite + OSM)']) },
    });
    assert.strictEqual(legacyHybrid.ctx.layersControl.getActiveBaseLayer().layer.id, 'esri_hybrid');
}

// 5. Navbar Export/Import localization preserves .fa icons & dropdown-toggle caret and resists i18next overwrite without looping
{
    let lang = 'uk';
    const exportIcon = { tagName: 'SPAN', className: 'fa fa-lg fa-download', textContent: ' ' };
    const exportLabel = { tagName: 'SPAN', className: '', textContent: 'Export' };
    const exportBtn = { id: 'exportButton', className: 'nav-link', title: 'Export route', children: [exportIcon, exportLabel] };

    const importIcon = { tagName: 'SPAN', className: 'fa fa-lg fa-upload', textContent: ' ' };
    const importLabel = { tagName: 'SPAN', className: '', textContent: 'Import' };
    const importBtn = { id: 'navbarLoadDropdown', className: 'nav-link dropdown-toggle', title: 'Load route', children: [importIcon, importLabel] };

    const tracksItem = { id: 'navbarLoadTracks', textContent: 'Tracks' };
    const asRouteItem = { id: 'navbarLoadEditTracks', textContent: 'Track as Route' };
    const nogosItem = { textContent: 'No-go areas' };
    const langBtn = { id: 'appLangBtn', textContent: 'EN', title: '', setAttribute() {}, addEventListener() {} };
    const navEl = { id: 'collapsingNavbar' };

    const mapById = {
        exportButton: exportBtn,
        navbarLoadDropdown: importBtn,
        navbarLoadTracks: tracksItem,
        navbarLoadEditTracks: asRouteItem,
        appLangBtn: langBtn,
        collapsingNavbar: navEl,
    };

    let observerCb = null;
    let takeRecordsCalls = 0;
    global.MutationObserver = function (cb) {
        observerCb = cb;
        this.observe = () => {};
        this.takeRecords = () => { takeRecordsCalls++; return []; };
    };
    const i18nextHandlers = {};
    global.i18next = { on(ev, fn) { (i18nextHandlers[ev] = i18nextHandlers[ev] || []).push(fn); } };
    global.document = {
        readyState: 'complete',
        getElementById: id => mapById[id] || null,
        querySelector: sel => (sel === '[data-i18n="navbar.load.nogos"]' ? nogosItem : null),
    };
    global.AndroidBridge = { getAppLanguage: () => lang, openLanguagePicker: () => {} };

    eval(fs.readFileSync('app/src/main/assets/web/i18n.js', 'utf8'));

    assert.strictEqual(exportLabel.textContent, 'Експорт');
    assert.strictEqual(importLabel.textContent, 'Імпорт');
    assert.strictEqual(exportIcon.className, 'fa fa-lg fa-download');
    assert.strictEqual(importIcon.className, 'fa fa-lg fa-upload');
    assert.strictEqual(importBtn.className, 'nav-link dropdown-toggle');
    assert.strictEqual(tracksItem.textContent, 'Треки');
    assert.strictEqual(asRouteItem.textContent, 'Трек як маршрут');
    assert.strictEqual(nogosItem.textContent, 'Заборонені зони');
    assert.strictEqual(langBtn.textContent, 'УК');

    // Simulate upstream i18next overwriting navbar labels asynchronously back to English
    exportLabel.textContent = 'Export';
    tracksItem.textContent = 'Tracks';
    observerCb();
    assert.strictEqual(exportLabel.textContent, 'Експорт');
    assert.strictEqual(tracksItem.textContent, 'Треки');
    assert.ok(takeRecordsCalls >= 1, 'takeRecords() should clear self-triggered mutations');

    // Switch back to English
    lang = 'en';
    window.AppI18n.refresh();
    assert.strictEqual(exportLabel.textContent, 'Export');
    assert.strictEqual(importLabel.textContent, 'Import');
    assert.strictEqual(tracksItem.textContent, 'Tracks');
    assert.strictEqual(asRouteItem.textContent, 'Track as Route');
    assert.strictEqual(nogosItem.textContent, 'No-go areas');
    assert.strictEqual(langBtn.textContent, 'EN');
}

console.log('ALL_LAYER_PERSISTENCE_AND_NAVBAR_TESTS_PASSED');
