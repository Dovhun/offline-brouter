'use strict';

const fs = require('fs');
const assert = require('assert');

function loadPmtilesLayersWithXhr(xhrImpl) {
    global.window = global;
    global.L = {
        maplibreGL: options => ({ options, on() { return this; } }),
    };
    global.OfflineHybridStyle = {
        buildHybridStyle: (outdoor, sourceUrl) => ({
            version: 8,
            hasOutdoor: !!outdoor,
            sourceUrl,
            layers: [],
        }),
    };
    global.XMLHttpRequest = xhrImpl;
    delete global.OfflinePmtilesMultiplexer;
    delete global.OfflineMapLayers;

    eval(fs.readFileSync('app/src/main/assets/web/pmtiles-layers.js', 'utf8'));
    return global.OfflineMapLayers;
}

// 1. Throwing xhr.send() must not crash loadOutdoorStyleSync() or layer initialization
{
    const layers = loadPmtilesLayersWithXhr(function () {
        this.open = () => {};
        this.send = () => { throw new Error('NetworkError: connection refused'); };
    });

    const baseLayer = layers.createBasePmtilesLayer(1);
    assert.strictEqual(baseLayer, null, 'createBasePmtilesLayer should gracefully return null on XHR error');

    const hybridLayer = layers.createEsriHybridLayer(1, true);
    assert.ok(hybridLayer, 'createEsriHybridLayer should still initialize cleanly when outdoor style fails');
    assert.strictEqual(hybridLayer.id, layers.HYBRID_ID);
    assert.strictEqual(hybridLayer.options.style.hasOutdoor, false);
}

// 2. Malformed JSON response must also return null safely
{
    const layers = loadPmtilesLayersWithXhr(function () {
        this.open = () => {};
        this.send = () => { this.status = 200; this.responseText = '{broken json'; };
    });

    assert.strictEqual(layers.createBasePmtilesLayer(2), null);
}

// 3. Valid outdoor style JSON constructs base layer with expected id
{
    const layers = loadPmtilesLayersWithXhr(function () {
        this.open = () => {};
        this.send = () => {
            this.status = 200;
            this.responseText = JSON.stringify({
                version: 8,
                sources: { protomaps: { type: 'vector' } },
                layers: [],
            });
        };
    });

    const baseLayer = layers.createBasePmtilesLayer(3);
    assert.ok(baseLayer);
    assert.strictEqual(baseLayer.id, layers.BASE_ID);
    assert.strictEqual(
        baseLayer.options.style.sources.protomaps.url,
        'pmtiles://http://127.0.0.1:17777/tiles/base.pmtiles?v=3'
    );
}

console.log('ALL_PMTILES_LAYERS_TESTS_PASSED');
