'use strict';

const fs = require('fs');
const assert = require('assert');

function makeFakeXhrClass(respondFn) {
    function FakeXHR() {
        this.readyState = 0;
        this.status = 0;
        this.responseText = '';
        this.onreadystatechange = null;
    }
    FakeXHR.prototype.open = function (method, url, async) {
        this._method = method;
        this._url = url;
        this._async = arguments.length < 3 ? true : async !== false;
        this.readyState = 1;
    };
    FakeXHR.prototype.send = function () {
        respondFn(this);
    };
    return FakeXHR;
}

// 1. Reproduce exact startup race: fast dist/locales/en.json XHR finishes BEFORE app-bridge.js loads.
//    init-gate.js must defer i18next's callback until OfflineInitGate.release(), so offline layers
//    register and live Ternopil center (not 48.9226, 24.7111) is reported.
{
    const FakeXHR = makeFakeXhrClass(xhr => {
        if (String(xhr._url).includes('dist/locales/en.json')) {
            xhr.readyState = 4;
            xhr.status = 200;
            xhr.responseText = '{"ok":true}';
            if (typeof xhr.onreadystatechange === 'function') xhr.onreadystatechange();
        } else if (String(xhr._url).includes('/styles/outdoor.json')) {
            xhr.readyState = 4;
            xhr.status = 200;
            xhr.responseText = JSON.stringify({ version: 8, sources: { protomaps: { type: 'vector' } }, layers: [] });
        }
    });
    const origOpen = FakeXHR.prototype.open;
    const origSend = FakeXHR.prototype.send;

    const pushedViewports = [];
    const mapListeners = {};
    const activeLayers = new Set();
    const ternopilMap = {
        _container: { id: 'map' },
        hasLayer: l => activeLayers.has(l),
        addLayer: l => { activeLayers.add(l); return ternopilMap; },
        removeLayer: l => { activeLayers.delete(l); return ternopilMap; },
        on: (ev, fn) => { ev.split(/\s+/).forEach(e => { (mapListeners[e] = mapListeners[e] || []).push(fn); }); },
        getPane: () => ({ style: {} }),
        getCenter: () => ({ lat: 49.537, lng: 25.606, wrap() { return this; } }),
        getBounds: () => ({ getWest: () => 25.4, getSouth: () => 49.4, getEast: () => 25.8, getNorth: () => 49.7 }),
    };

    const initHooks = [];
    let addedBaseKeys = [];
    let mapInitRuns = 0;
    let overrideErrors = [];

    global.window = global;
    global.document = { readyState: 'loading', addEventListener: () => {}, getElementById: () => null };
    global.localStorage = { getItem: () => null, setItem: () => {} };
    global.location = { hash: '' };
    global.XMLHttpRequest = FakeXHR;
    global.OfflineHybridStyle = { buildHybridStyle: () => ({ version: 8, sources: {}, layers: [] }) };
    global.AndroidBridge = {
        getLayerStatusJson: () => JSON.stringify({ base: true, contours: false }),
        updateViewport: (lat, lon) => pushedViewports.push({ lat, lon }),
    };

    // Load init-gate.js BEFORE brouter-web.js
    delete global.OfflineInitGate;
    eval(fs.readFileSync('app/src/main/assets/web/init-gate.js', 'utf8'));

    // Simulate brouter-web.js defining L / BR and immediately launching dist/locales/en.json XHR
    global.L = {
        Map: { addInitHook: fn => initHooks.push(fn) },
        BRouter: { prototype: {} },
        Hash: { prototype: { activateLayers: () => {} } },
        maplibreGL: o => ({ options: o, on() { return this; }, addTo(m) { m.addLayer(this); return this; } }),
    };
    global.BR = {
        conf: { initialMapLocation: [48.9226, 24.7111] },
        confLayers: {
            defaultBaseLayers: ['standard', 'OpenTopoMap', 'Stamen.Terrain', 'Esri.WorldImagery'],
            leafletProvidersIncludeList: ['Stamen.Terrain', 'Esri.WorldImagery'],
            legacyNameToIdMap: {},
            tree: { 'base-layers': { 'worldwide-international': ['standard', 'Stamen.Terrain'] } },
            getPropertyOverrides: () => ({ 'Stamen.Terrain': { name: 'Terrain (Stamen)' }, 'Esri.WorldImagery': { name: 'Esri World Imagery' } }),
        },
        layerIndex: { standard: {}, OpenTopoMap: {}, 'Esri.WorldImagery': {} },
        layersTab: (_cfg, base) => {
            addedBaseKeys = Object.keys(base);
            return { _layers: addedBaseKeys.map(k => ({ name: k, layer: base[k], overlay: false })), addBaseLayer() {}, removeLayer() {} };
        },
        Map: {
            initMap() {
                mapInitRuns++;
                initHooks.forEach(fn => fn.call(ternopilMap));
                const overrides = BR.confLayers.getPropertyOverrides();
                for (const k of Object.keys(overrides)) {
                    if (!BR.layerIndex[k]) overrideErrors.push(k);
                }
                const base = { OpenStreetMap: { id: 'standard' }, OpenTopoMap: { id: 'OpenTopoMap' }, 'Esri World Imagery': { id: 'Esri.WorldImagery' } };
                if (BR.confLayers.defaultBaseLayers.includes('Stamen.Terrain')) base['Terrain (Stamen)'] = { id: 'Stamen.Terrain' };
                const lc = BR.layersTab({}, base, {});
                BR.debug = { map: ternopilMap };
                return { map: ternopilMap, layersControl: lc };
            },
        },
    };

    // Simulate brouter-web.js line 92 XHR completing IMMEDIATELY (before app-bridge.js even loads)
    const localeXhr = new XMLHttpRequest();
    localeXhr.open('GET', 'dist/locales/en.json', 1);
    localeXhr.onreadystatechange = function () {
        if (localeXhr.readyState > 3) BR.Map.initMap();
    };
    localeXhr.send(null);

    assert.strictEqual(mapInitRuns, 0, 'BR.Map.initMap must be deferred while post-brouter-web scripts load');
    assert.strictEqual(global.OfflineInitGate.pendingCount(), 1, 'Locale XHR callback should be queued');

    // Now post-brouter-web scripts load
    eval(fs.readFileSync('app/src/main/assets/web/pmtiles-layers.js', 'utf8'));
    eval(fs.readFileSync('app/src/main/assets/web/layer-persistence.js', 'utf8'));
    eval(fs.readFileSync('app/src/main/assets/web/app-bridge.js', 'utf8'));

    // Release gate at bottom of index.html
    global.OfflineInitGate.release();

    assert.strictEqual(mapInitRuns, 1, 'BR.Map.initMap must run once on release()');
    assert.strictEqual(FakeXHR.prototype.open, origOpen, 'XHR.prototype.open must be restored after release');
    assert.strictEqual(FakeXHR.prototype.send, origSend, 'XHR.prototype.send must be restored after release');
    assert.deepStrictEqual(overrideErrors, [], 'Stamen.Terrain must be pruned from getPropertyOverrides() with zero errors');
    const secondOverrides = BR.confLayers.getPropertyOverrides();
    assert.strictEqual(Object.prototype.hasOwnProperty.call(secondOverrides, 'Stamen.Terrain'), false, 'Repeated getPropertyOverrides() calls must also exclude Stamen.Terrain');
    assert.ok(Object.prototype.hasOwnProperty.call(secondOverrides, 'Esri.WorldImagery'), 'Other property overrides must remain intact');
    assert.ok(addedBaseKeys.includes('Offline Vector (PMTiles)'), 'Offline Vector (PMTiles) must be registered');
    assert.ok(addedBaseKeys.includes('Esri Hybrid (Satellite + OSM)'), 'Esri Hybrid must be registered');
    assert.ok(!addedBaseKeys.includes('Terrain (Stamen)'), 'Stamen.Terrain must stay pruned');

    const vp = JSON.parse(global.OfflineBRouterBridge.getViewportJson());
    assert.strictEqual(vp.lat, 49.537, 'Current Map Center must report live Ternopil lat, not 48.9226');
    assert.strictEqual(vp.lon, 25.606, 'Current Map Center must report live Ternopil lon, not 24.7111');
    assert.ok(pushedViewports.some(v => v.lat === 49.537 && v.lon === 25.606), 'Live Ternopil viewport must be pushed to native');
}

// 2. Non-locale XHRs must NOT be delayed before release(), and slow locale XHRs (including full URLs) arriving after release() pass through
{
    let deferredLocaleXhr = null;
    const FakeXHR = makeFakeXhrClass(xhr => {
        if (String(xhr._url).includes('dist/locales/')) {
            deferredLocaleXhr = xhr;
        } else {
            xhr.readyState = 4;
            xhr.status = 200;
            xhr.responseText = 'ok';
            if (typeof xhr.onreadystatechange === 'function') xhr.onreadystatechange();
        }
    });
    global.window = global;
    global.document = { readyState: 'loading', addEventListener: () => {}, getElementById: () => null };
    global.XMLHttpRequest = FakeXHR;
    delete global.OfflineInitGate;
    eval(fs.readFileSync('app/src/main/assets/web/init-gate.js', 'utf8'));

    let apiDone = false;
    const apiXhr = new XMLHttpRequest();
    apiXhr.open('GET', '/api/layers', true);
    apiXhr.onreadystatechange = () => { if (apiXhr.readyState === 4) apiDone = true; };
    apiXhr.send(null);
    assert.strictEqual(apiDone, true, 'Non-locale XHR must never be gated');

    let localeDone = false;
    const slowLocale = new XMLHttpRequest();
    slowLocale.open('GET', 'http://127.0.0.1:17777/dist/locales/en.json', 1);
    slowLocale.onreadystatechange = () => { if (slowLocale.readyState === 4) localeDone = true; };
    slowLocale.send(null);

    assert.strictEqual(slowLocale._offlineGateLocale, true, 'Full loopback locale URL must be recognized by init-gate');
    global.OfflineInitGate.release();
    assert.strictEqual(localeDone, false);
    deferredLocaleXhr.readyState = 4;
    deferredLocaleXhr.onreadystatechange();
    assert.strictEqual(localeDone, true, 'Locale XHR arriving after release() must fire immediately');
}

// 3. Defense-in-depth: late-binding recovers BR.debug.map AND unloaded map never pushes fallback 48.9226, 24.7111
{
    const pushed = [];
    let mapReady = false;
    const liveMap = {
        on: () => {},
        getCenter: () => {
            if (!mapReady) throw new Error('Set map center and zoom first.');
            return { lat: 49.537, lng: 25.606, wrap() { return this; } };
        },
        getBounds: () => ({ getWest: () => 25.4, getSouth: () => 49.4, getEast: () => 25.8, getNorth: () => 49.7 }),
    };
    global.window = global;
    global.L = { Map: { addInitHook: () => {} }, BRouter: { prototype: {} } };
    global.BR = { conf: { initialMapLocation: [48.9226, 24.7111] }, debug: { map: liveMap }, Map: {}, layersTab: null };
    global.OfflineMapLayers = { pruneRemovedLayersConfig: () => {}, installHashFallbackGuard: () => {} };
    global.AndroidBridge = { updateViewport: (lat, lon) => pushed.push({ lat, lon }) };

    eval(fs.readFileSync('app/src/main/assets/web/app-bridge.js', 'utf8'));
    assert.strictEqual(pushed.length, 0, 'Unloaded map must not push hardcoded fallback coords to native');

    mapReady = true;
    const vp = JSON.parse(global.OfflineBRouterBridge.getViewportJson());
    assert.strictEqual(vp.lat, 49.537, 'Late-binding BR.debug.map must return live Ternopil lat');
    assert.strictEqual(vp.lon, 25.606, 'Late-binding BR.debug.map must return live Ternopil lon');
    assert.strictEqual(pushed.length, 1);
    assert.strictEqual(pushed[0].lat, 49.537);
}

// 4. Verify index.html script load order eliminates maplibre-gl stall after brouter-web.js and brackets with init-gate
{
    const html = fs.readFileSync('app/src/main/assets/web/index.html', 'utf8');
    const idxBrouter = html.indexOf('src="dist/brouter-web.js"');
    const idxMaplibre = html.indexOf('src="vendor/maplibre-gl.js"');
    const idxPmtiles = html.indexOf('src="vendor/pmtiles.js"');
    const idxMux = html.indexOf('src="pmtiles-multiplexer.js"');
    const idxHybrid = html.indexOf('src="hybrid-style.js"');
    const idxGate = html.indexOf('src="init-gate.js"');
    const idxBridge = html.indexOf('src="app-bridge.js"');
    const idxNavHud = html.indexOf('src="nav-hud.js"');
    const idxRelease = html.indexOf('OfflineInitGate.release()');

    assert.ok(idxMaplibre > 0 && idxMaplibre < idxBrouter, 'vendor/maplibre-gl.js must load before dist/brouter-web.js');
    assert.ok(idxPmtiles > 0 && idxPmtiles < idxBrouter, 'vendor/pmtiles.js must load before dist/brouter-web.js');
    assert.ok(idxMux > 0 && idxMux < idxBrouter, 'pmtiles-multiplexer.js must load before dist/brouter-web.js');
    assert.ok(idxHybrid > 0 && idxHybrid < idxBrouter, 'hybrid-style.js must load before dist/brouter-web.js');
    assert.ok(idxGate > 0 && idxGate < idxBrouter, 'init-gate.js must load before dist/brouter-web.js');
    assert.ok(idxRelease > idxBridge && idxRelease > idxNavHud, 'OfflineInitGate.release() must run after app-bridge.js and nav-hud.js');
}

// 5. Ukrainian locale fallback chain (uk.json 404 before release -> en.json 200 after release)
{
    const requestedUrls = [];
    const FakeXHR = makeFakeXhrClass(xhr => {
        requestedUrls.push(xhr._url);
        xhr.readyState = 4;
        xhr.status = String(xhr._url).includes('uk.json') ? 404 : 200;
        xhr.responseText = xhr.status === 200 ? '{"ok":true}' : '';
        if (typeof xhr.onreadystatechange === 'function') xhr.onreadystatechange();
    });
    global.window = global;
    global.document = { readyState: 'loading', addEventListener: () => {}, getElementById: () => null };
    global.XMLHttpRequest = FakeXHR;
    delete global.OfflineInitGate;
    eval(fs.readFileSync('app/src/main/assets/web/init-gate.js', 'utf8'));

    let inited = false;
    const ukXhr = new XMLHttpRequest();
    ukXhr.open('GET', 'dist/locales/uk.json', 1);
    ukXhr.onreadystatechange = function () {
        if (ukXhr.readyState > 3 && ukXhr.status === 404) {
            const enXhr = new XMLHttpRequest();
            enXhr.open('GET', 'dist/locales/en.json', 1);
            enXhr.onreadystatechange = function () {
                if (enXhr.readyState > 3 && enXhr.status === 200) inited = true;
            };
            enXhr.send(null);
        }
    };
    ukXhr.send(null);

    assert.strictEqual(inited, false, 'Fallback init must wait until release()');
    assert.deepStrictEqual(requestedUrls, ['dist/locales/uk.json']);
    global.OfflineInitGate.release();
    assert.strictEqual(inited, true, 'Fallback en.json must complete immediately upon release()');
    assert.deepStrictEqual(requestedUrls, ['dist/locales/uk.json', 'dist/locales/en.json']);
}

console.log('ALL_INIT_GATE_TESTS_PASSED');
