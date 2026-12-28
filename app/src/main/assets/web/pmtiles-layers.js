(function () {
    'use strict';

    var ORIGIN = 'http://127.0.0.1:17777';
    var BASE_NAME = 'Offline Vector (PMTiles)';
    var HYBRID_NAME = 'Esri Hybrid (Satellite + OSM)';
    var CONTOURS_NAME = 'Contours / Relief (PMTiles)';
    var BASE_ID = 'offline_vector';
    var HYBRID_ID = 'esri_hybrid';
    var CONTOURS_ID = 'offline_contours';

    var styleCache = null;
    var versionSeq = 1;

    if (window.maplibregl && window.pmtiles && typeof maplibregl.addProtocol === 'function') {
        var protocol = new pmtiles.Protocol();
        maplibregl.addProtocol('pmtiles', protocol.tile);
    }

    function readInitialStatus() {
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.getLayerStatusJson === 'function') {
                return JSON.parse(window.AndroidBridge.getLayerStatusJson());
            }
        } catch (_e) {}
        return { base: false, contours: false };
    }

    function loadOutdoorStyleSync() {
        if (styleCache) return JSON.parse(JSON.stringify(styleCache));
        try {
            var xhr = new XMLHttpRequest();
            xhr.open('GET', ORIGIN + '/styles/outdoor.json', false);
            xhr.send(null);
            if (xhr.status >= 200 && xhr.status < 300) {
                styleCache = JSON.parse(xhr.responseText);
                return JSON.parse(JSON.stringify(styleCache));
            }
            console.error('[PMTilesLayers] outdoor.json HTTP', xhr.status);
        } catch (err) {
            console.error('[PMTilesLayers] outdoor.json load failed:', err && err.message ? err.message : err);
            return null;
        }
        return null;
    }

    window.OfflineActiveGlMaps = { base: null, contours: null };

    function attachMapLibreErrorLogging(layer, tag) {
        if (!layer || typeof layer.on !== 'function') return layer;
        var activeGl = null;
        layer.on('add', function () {
            var glMap = typeof layer.getMaplibreMap === 'function' ? layer.getMaplibreMap() : layer._glMap;
            var container = typeof layer.getContainer === 'function' ? layer.getContainer() : layer._container;
            if (tag === 'base' && container && container.style) container.style.zIndex = '0';
            if (glMap && typeof glMap.on === 'function') {
                activeGl = glMap;
                window.OfflineActiveGlMaps[tag] = glMap;
                if (tag === 'base' && window.OfflinePoiIcons) window.OfflinePoiIcons.attachToMap(glMap);
                glMap.on('error', function (ev) {
                    var msg = ev && ev.error ? (ev.error.message || ev.error) : ev;
                    console.error('[MapLibre:' + tag + ']', msg);
                });
            }
        });
        layer.on('remove', function () {
            if (activeGl && window.OfflineActiveGlMaps[tag] === activeGl) window.OfflineActiveGlMaps[tag] = null;
            activeGl = null;
        });
        return layer;
    }

    function baseVectorUrl(token) {
        return window.OfflinePmtilesMultiplexer
            ? window.OfflinePmtilesMultiplexer.manifestUrl(token)
            : ('pmtiles://' + ORIGIN + '/tiles/base.pmtiles?v=' + token);
    }

    function createBasePmtilesLayer(token) {
        if (!window.L || typeof L.maplibreGL !== 'function') {
            console.error('[PMTilesLayers] L.maplibreGL unavailable');
            return null;
        }
        var style = loadOutdoorStyleSync();
        if (!style || !style.sources || !style.sources.protomaps) return null;
        style.sources.protomaps.url = baseVectorUrl(token);
        var layer = attachMapLibreErrorLogging(
            L.maplibreGL({
                style: style,
                interactive: false,
                pane: 'tilePane',
                attribution: '&copy; OpenStreetMap contributors',
                attributionControl: { customAttribution: '&copy; OpenStreetMap contributors' },
            }),
            'base'
        );
        layer.id = BASE_ID;
        return layer;
    }

    function createEsriHybridLayer(token, hasBasePmtiles) {
        if (!window.L || typeof L.maplibreGL !== 'function' || !window.OfflineHybridStyle) {
            console.error('[PMTilesLayers] hybrid dependencies unavailable');
            return null;
        }
        var outdoorStyle = hasBasePmtiles ? loadOutdoorStyleSync() : null;
        var sourceUrl = hasBasePmtiles ? baseVectorUrl(token) : null;
        var style = window.OfflineHybridStyle.buildHybridStyle(outdoorStyle, sourceUrl);
        var attr = 'Tiles &copy; Esri &mdash; &copy; OpenStreetMap contributors';
        var layer = attachMapLibreErrorLogging(
            L.maplibreGL({
                style: style,
                interactive: false,
                pane: 'tilePane',
                attribution: attr,
                attributionControl: { customAttribution: attr },
            }),
            'base'
        );
        layer.id = HYBRID_ID;
        return layer;
    }

    function buildContoursStyle(tileUrl, callback) {
        if (!window.pmtiles) { callback(null); return; }
        var archive = new pmtiles.PMTiles(tileUrl);
        Promise.all([archive.getHeader(), archive.getMetadata().catch(function () { return {}; })])
            .then(function (res) {
                var header = res[0];
                var meta = res[1] || {};
                if (header.tileType === 1) {
                    var layerId = (Array.isArray(meta.vector_layers) && meta.vector_layers[0] && meta.vector_layers[0].id) || 'contours';
                    callback({
                        version: 8,
                        glyphs: ORIGIN + '/fonts/{fontstack}/{range}.pbf',
                        sources: { contours: { type: 'vector', url: 'pmtiles://' + tileUrl, attribution: '&copy; OpenStreetMap contributors' } },
                        layers: [
                            {
                                id: 'contour_lines', type: 'line', source: 'contours', 'source-layer': layerId,
                                paint: { 'line-color': '#8b5a2b', 'line-opacity': 0.55, 'line-width': ['case', ['==', ['get', 'level'], 1], 1.4, 0.7] },
                            },
                            {
                                id: 'contour_labels', type: 'symbol', source: 'contours', 'source-layer': layerId, minzoom: 12,
                                filter: ['any', ['has', 'ele'], ['has', 'height']],
                                layout: {
                                    'symbol-placement': 'line', 'text-font': ['Noto Sans Regular'], 'text-size': 10,
                                    'text-field': ['concat', ['to-string', ['coalesce', ['get', 'ele'], ['get', 'height']]], ' m'],
                                },
                                paint: { 'text-color': '#6e421c', 'text-halo-color': '#ffffff', 'text-halo-width': 1.2 },
                            },
                        ],
                    });
                } else {
                    callback({
                        version: 8,
                        sources: { relief: { type: 'raster', url: 'pmtiles://' + tileUrl, tileSize: 256, attribution: '&copy; OpenStreetMap contributors' } },
                        layers: [{ id: 'relief_raster', type: 'raster', source: 'relief', paint: { 'raster-opacity': 0.45 } }],
                    });
                }
            })
            .catch(function () { callback(null); });
    }

    function isRemovedLayer(name, layer) {
        var s = String(name || '');
        return s === 'Offline Grid' || s === 'Stamen.Terrain' || /stamen/i.test(s) || !!(layer && layer.id === 'Stamen.Terrain');
    }

    function spliceId(arr, id) {
        if (!Array.isArray(arr)) return;
        for (var i = arr.length - 1; i >= 0; i--) if (arr[i] === id) arr.splice(i, 1);
    }

    function pruneRemovedLayersConfig() {
        var cl = window.BR && BR.confLayers;
        if (cl) {
            spliceId(cl.defaultBaseLayers, 'Stamen.Terrain');
            spliceId(cl.leafletProvidersIncludeList, 'Stamen.Terrain');
            if (cl.tree && cl.tree['base-layers']) spliceId(cl.tree['base-layers']['worldwide-international'], 'Stamen.Terrain');
            if (typeof cl.getPropertyOverrides === 'function' && !cl.getPropertyOverrides._stamenPruned) {
                var origOverrides = cl.getPropertyOverrides;
                cl.getPropertyOverrides = function () {
                    var res = origOverrides.apply(this, arguments);
                    if (res && Object.prototype.hasOwnProperty.call(res, 'Stamen.Terrain')) delete res['Stamen.Terrain'];
                    return res;
                };
                cl.getPropertyOverrides._stamenPruned = true;
            }
        }
        if (window.BR && BR.layerIndex) delete BR.layerIndex['Stamen.Terrain'];
        try {
            var raw = window.localStorage && localStorage.getItem('map/defaultLayers');
            var def = raw && JSON.parse(raw);
            if (def && Array.isArray(def.baseLayers) && def.baseLayers.indexOf('Stamen.Terrain') !== -1) {
                spliceId(def.baseLayers, 'Stamen.Terrain');
                localStorage.setItem('map/defaultLayers', JSON.stringify(def));
            }
        } catch (_e) {}
    }

    function ensureContoursPane(map) {
        if (!map.getPane('contoursPane')) {
            var pane = map.createPane('contoursPane');
            pane.style.zIndex = '250';
            pane.style.pointerEvents = 'none';
        }
    }

    window.OfflineMapLayers = {
        ORIGIN: ORIGIN, BASE_NAME: BASE_NAME, HYBRID_NAME: HYBRID_NAME, CONTOURS_NAME: CONTOURS_NAME,
        BASE_ID: BASE_ID, HYBRID_ID: HYBRID_ID, CONTOURS_ID: CONTOURS_ID,
        nextVersion: function () { return versionSeq++; },
        readInitialStatus: readInitialStatus, isRemovedLayer: isRemovedLayer,
        pruneRemovedLayersConfig: pruneRemovedLayersConfig,
        createBasePmtilesLayer: createBasePmtilesLayer, createEsriHybridLayer: createEsriHybridLayer,
        attachContoursOverlay: function (map, layersControl, token, currentLayerRef, onCreated, addNow) {
            if (!map || !layersControl || typeof L.maplibreGL !== 'function') return;
            ensureContoursPane(map);
            var tileUrl = ORIGIN + '/tiles/contours.pmtiles?v=' + token;
            buildContoursStyle(tileUrl, function (style) {
                if (!style) return;
                if (currentLayerRef) {
                    if (map.hasLayer(currentLayerRef)) map.removeLayer(currentLayerRef);
                    layersControl.removeLayer(currentLayerRef);
                }
                var layer = attachMapLibreErrorLogging(
                    L.maplibreGL({
                        style: style, interactive: false, pane: 'contoursPane',
                        attribution: '&copy; OpenStreetMap contributors',
                        attributionControl: { customAttribution: '&copy; OpenStreetMap contributors' },
                    }), 'contours'
                );
                layer.id = CONTOURS_ID;
                layersControl.addOverlay(layer, CONTOURS_NAME);
                if (addNow) layer.addTo(map);
                onCreated(layer);
            });
        },
    };
})();
