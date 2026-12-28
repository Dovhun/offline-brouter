(function () {
    'use strict';

    var ML = window.OfflineMapLayers;
    if (!ML) return;

    var SAVED_BASE_KEY = 'offline/activeBaseLayer';

    function parseHashLayerTokens() {
        try {
            var h = String((window.location && window.location.hash) || '');
            if (h.indexOf('#map=') !== 0) return [];
            var parts = h.slice(5).split('&')[0].split('/');
            if (parts.length < 4 || !parts[3]) return [];
            return parts[3].split(',').map(function (t) {
                try { return decodeURIComponent(t); } catch (_e) { return t; }
            }).filter(Boolean);
        } catch (_e) { return []; }
    }

    function readSavedBaseKey() {
        try { return (window.localStorage && localStorage.getItem(SAVED_BASE_KEY)) || ''; } catch (_e) { return ''; }
    }

    function readSavedActiveLayers() {
        try {
            var raw = window.localStorage && localStorage.getItem('map/activeLayers');
            var list = raw && JSON.parse(raw);
            return Array.isArray(list) ? list : [];
        } catch (_e) { return []; }
    }

    function resolveSavedBaseEntry(layersControl) {
        if (!layersControl || typeof layersControl.getLayerFromString !== 'function') return null;
        var candidates = [];
        var saved = readSavedBaseKey();
        if (saved) candidates.push(saved);
        candidates = candidates.concat(readSavedActiveLayers());
        for (var i = 0; i < candidates.length; i++) {
            var token = candidates[i];
            if (!token || ML.isRemovedLayer(token)) continue;
            var entry = layersControl.getLayerFromString(token);
            if (entry && !entry.overlay) return entry;
        }
        return null;
    }

    function registerLegacyLayerIds(hasBasePmtiles) {
        var legacy = window.BR && BR.confLayers && BR.confLayers.legacyNameToIdMap;
        if (!legacy) return;
        legacy[ML.HYBRID_NAME] = ML.HYBRID_ID;
        legacy[ML.CONTOURS_NAME] = ML.CONTOURS_ID;
        if (hasBasePmtiles) {
            legacy[ML.BASE_NAME] = ML.BASE_ID;
            legacy['Offline Grid'] = ML.BASE_ID;
            legacy['Stamen.Terrain'] = ML.BASE_ID;
            legacy['Terrain (Stamen)'] = ML.BASE_ID;
        }
    }

    function installHashFallbackGuard() {
        if (!window.L || !L.Hash || !L.Hash.prototype || L.Hash.prototype._offlineBaseGuard) return;
        var origActivate = L.Hash.prototype.activateLayers;
        if (typeof origActivate !== 'function') return;
        L.Hash.prototype._offlineBaseGuard = true;
        L.Hash.prototype.activateLayers = function (layers) {
            var hasBase = Array.isArray(layers) && layers.some(function (x) { return x && !x.overlay; });
            if (!hasBase && this.options && this.options.layersControl) {
                var entry = resolveSavedBaseEntry(this.options.layersControl);
                if (entry) layers = [entry].concat(layers || []);
            }
            return origActivate.call(this, layers);
        };
    }

    function bindBaseLayerPersistence(map, layersControl) {
        if (!map || !layersControl || map._offlineBasePersistBound) return;
        map._offlineBasePersistBound = true;
        map.on('baselayerchange', function (ev) {
            try {
                var key = (ev && ev.layer && ev.layer.id) || (ev && ev.name) || '';
                if (key && !ML.isRemovedLayer(key, ev && ev.layer) && window.localStorage) {
                    localStorage.setItem(SAVED_BASE_KEY, key);
                }
            } catch (_e) {}
        });
    }

    function hasSavedOrHashBaseLayer(baseLayers) {
        if (!baseLayers) return false;
        var candidates = parseHashLayerTokens();
        var savedBase = readSavedBaseKey();
        if (savedBase) candidates.push(savedBase);
        candidates = candidates.concat(readSavedActiveLayers());
        var legacy = window.BR && BR.confLayers && BR.confLayers.legacyNameToIdMap;
        var keys = Object.keys(baseLayers);
        for (var i = 0; i < candidates.length; i++) {
            var target = candidates[i];
            if (!target || ML.isRemovedLayer(target)) continue;
            var mapped = legacy && legacy[target];
            if (Object.prototype.hasOwnProperty.call(baseLayers, target)) return true;
            for (var k = 0; k < keys.length; k++) {
                var id = baseLayers[keys[k]] && baseLayers[keys[k]].id;
                if (id && (id === target || (mapped && id === mapped))) return true;
            }
        }
        return false;
    }

    function wasContoursActive() {
        var tokens = parseHashLayerTokens().concat(readSavedActiveLayers());
        return tokens.indexOf(ML.CONTOURS_ID) !== -1 || tokens.indexOf(ML.CONTOURS_NAME) !== -1;
    }

    function migrateRemovedLayers(hasBasePmtiles) {
        try {
            registerLegacyLayerIds(hasBasePmtiles);
            var list = readSavedActiveLayers();
            if (!list.length) return;
            var changed = false, migrated = [];
            for (var i = 0; i < list.length; i++) {
                var item = list[i];
                if (ML.isRemovedLayer(item)) {
                    changed = true;
                    if (hasBasePmtiles && migrated.indexOf(ML.BASE_ID) === -1) migrated.push(ML.BASE_ID);
                } else if (item === ML.HYBRID_NAME) {
                    changed = true;
                    if (migrated.indexOf(ML.HYBRID_ID) === -1) migrated.push(ML.HYBRID_ID);
                } else if (item === ML.BASE_NAME && hasBasePmtiles) {
                    changed = true;
                    if (migrated.indexOf(ML.BASE_ID) === -1) migrated.push(ML.BASE_ID);
                } else if (migrated.indexOf(item) === -1) migrated.push(item);
            }
            if (changed) localStorage.setItem('map/activeLayers', JSON.stringify(migrated));
        } catch (_e) {}
    }

    ML.SAVED_BASE_KEY = SAVED_BASE_KEY;
    ML.parseHashLayerTokens = parseHashLayerTokens;
    ML.readSavedBaseKey = readSavedBaseKey;
    ML.registerLegacyLayerIds = registerLegacyLayerIds;
    ML.migrateRemovedLayers = migrateRemovedLayers;
    ML.installHashFallbackGuard = installHashFallbackGuard;
    ML.bindBaseLayerPersistence = bindBaseLayerPersistence;
    ML.hasSavedOrHashBaseLayer = hasSavedOrHashBaseLayer;
    ML.wasContoursActive = wasContoursActive;

    window.OfflineLayerPersistence = {
        SAVED_BASE_KEY: SAVED_BASE_KEY,
        parseHashLayerTokens: parseHashLayerTokens,
        readSavedBaseKey: readSavedBaseKey,
        resolveSavedBaseEntry: resolveSavedBaseEntry,
        registerLegacyLayerIds: registerLegacyLayerIds,
        migrateRemovedLayers: migrateRemovedLayers,
        installHashFallbackGuard: installHashFallbackGuard,
        bindBaseLayerPersistence: bindBaseLayerPersistence,
        hasSavedOrHashBaseLayer: hasSavedOrHashBaseLayer,
        wasContoursActive: wasContoursActive,
    };
})();
