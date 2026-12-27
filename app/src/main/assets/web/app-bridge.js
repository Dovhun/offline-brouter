(function () {
    'use strict';

    var ML = window.OfflineMapLayers;
    var activeMap = null, activeLayersControl = null, activeBaseMap = null;
    var basePmtilesLayer = null, esriHybridLayer = null, contoursLayer = null;

    if (ML && ML.pruneRemovedLayersConfig) ML.pruneRemovedLayersConfig();
    if (ML && ML.installHashFallbackGuard) ML.installHashFallbackGuard();

    function bindMainMap(map) {
        if (!map || (activeMap === map && map._offlineViewportBound)) return;
        activeMap = map;
        window.OfflineBRouterMap = map;
        if (typeof map.on === 'function' && !map._offlineViewportBound) {
            map._offlineViewportBound = true;
            map.on('moveend zoomend', pushViewportToNative);
        }
        pushViewportToNative();
    }

    function migrateRemovedLayers(hasBasePmtiles) {
        try {
            if (ML && ML.registerLegacyLayerIds) ML.registerLegacyLayerIds(hasBasePmtiles);
            var raw = window.localStorage && ML && localStorage.getItem('map/activeLayers');
            var list = raw && JSON.parse(raw);
            if (!Array.isArray(list)) return;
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

    if (window.L && L.Map && typeof L.Map.addInitHook === 'function') {
        L.Map.addInitHook(function () {
            if (!activeMap || (this._container && this._container.id === 'map')) bindMainMap(this);
        });
    }
    if (window.L && L.BRouter && L.BRouter.prototype && L.BRouter.prototype.getUrl) {
        var origGetUrl = L.BRouter.prototype.getUrl;
        L.BRouter.prototype.getUrl = function () {
            var url = origGetUrl.apply(this, arguments);
            return (url && url.indexOf('format=geojson') !== -1 && url.indexOf('timode=') === -1) ? (url + '&timode=3') : url;
        };
    }

    function switchBaseLayer(map, target) {
        if (!map || !target) return;
        if (activeBaseMap) {
            Object.keys(activeBaseMap).forEach(function (k) {
                var lyr = activeBaseMap[k];
                if (lyr && lyr !== target && map.hasLayer(lyr)) map.removeLayer(lyr);
            });
        }
        if (basePmtilesLayer && basePmtilesLayer !== target && map.hasLayer(basePmtilesLayer)) map.removeLayer(basePmtilesLayer);
        if (esriHybridLayer && esriHybridLayer !== target && map.hasLayer(esriHybridLayer)) map.removeLayer(esriHybridLayer);
        if (!map.hasLayer(target)) target.addTo(map);
    }

    if (window.BR && typeof BR.layersTab === 'function' && ML) {
        var origLayersTab = BR.layersTab;
        BR.layersTab = function (layersConfig, baseLayers, overlays) {
            var status = ML.readInitialStatus();
            ML.pruneRemovedLayersConfig();
            migrateRemovedLayers(!!status.base);
            var token = ML.nextVersion();
            var ordered = {};
            if (status.base) {
                basePmtilesLayer = ML.createBasePmtilesLayer(token);
                if (basePmtilesLayer) ordered[ML.BASE_NAME] = basePmtilesLayer;
            }
            esriHybridLayer = ML.createEsriHybridLayer(token, !!status.base);
            var hybridInserted = false;
            Object.keys(baseLayers || {}).forEach(function (k) {
                if (ML.isRemovedLayer(k, baseLayers[k])) return;
                ordered[k] = baseLayers[k];
                if (!hybridInserted && esriHybridLayer && /esri/i.test(k)) {
                    ordered[ML.HYBRID_NAME] = esriHybridLayer;
                    hybridInserted = true;
                }
            });
            if (!hybridInserted && esriHybridLayer) ordered[ML.HYBRID_NAME] = esriHybridLayer;
            Object.keys(baseLayers || {}).forEach(function (k) { delete baseLayers[k]; });
            Object.keys(ordered).forEach(function (k) { baseLayers[k] = ordered[k]; });
            activeBaseMap = baseLayers;
            activeLayersControl = origLayersTab.call(this, layersConfig, baseLayers, overlays);
            return activeLayersControl;
        };
    }

    if (window.BR && BR.Map && typeof BR.Map.initMap === 'function' && ML) {
        var origInitMap = BR.Map.initMap;
        BR.Map.initMap = function () {
            var ctx = origInitMap.apply(this, arguments);
            var status = ML.readInitialStatus();
            if (ctx && ctx.map) {
                bindMainMap(ctx.map);
                if (status.base && basePmtilesLayer && !ML.hasSavedOrHashBaseLayer(activeBaseMap)) switchBaseLayer(ctx.map, basePmtilesLayer);
                if (ctx.layersControl) ML.bindBaseLayerPersistence(ctx.map, ctx.layersControl);
                if (status.contours && ctx.layersControl) {
                    ML.attachContoursOverlay(ctx.map, ctx.layersControl, ML.nextVersion(), contoursLayer, function (l) { contoursLayer = l; }, ML.wasContoursActive());
                }
            }
            setTimeout(fixCustomProfileLabels, 200);
            return ctx;
        };
    }

    function fixCustomProfileLabels() {
        var group = document.getElementById('profile');
        if (!group) return;
        for (var i = 1; i < group.children.length; i++) {
            var opt = group.children[i];
            if (opt.text && opt.text.indexOf('navbar.profile.') === 0) opt.text = opt.value;
        }
        if (window.$ && $('#profile-alternative').selectpicker) $('#profile-alternative').selectpicker('refresh');
    }

    function removeManagedLayer(layer, baseKey) {
        if (!layer) return null;
        if (activeMap.hasLayer(layer)) activeMap.removeLayer(layer);
        activeLayersControl.removeLayer(layer);
        if (baseKey && activeBaseMap) delete activeBaseMap[baseKey];
        return null;
    }

    function reloadOfflineLayers() {
        if (!activeMap || !activeLayersControl || !ML) return;
        fetch(ML.ORIGIN + '/api/layers').then(function (r) { return r.json(); }).then(function (status) {
            var token = ML.nextVersion();
            if (window.OfflinePmtilesMultiplexer) window.OfflinePmtilesMultiplexer.refresh(token);
            var wasHybrid = !!(esriHybridLayer && activeMap.hasLayer(esriHybridLayer));
            var wasBase = !!(basePmtilesLayer && activeMap.hasLayer(basePmtilesLayer));
            var hadOtherBase = !wasHybrid && !wasBase && activeBaseMap && Object.keys(activeBaseMap).some(function (k) {
                return activeBaseMap[k] && activeMap.hasLayer(activeBaseMap[k]);
            });
            basePmtilesLayer = removeManagedLayer(basePmtilesLayer, ML.BASE_NAME);
            esriHybridLayer = removeManagedLayer(esriHybridLayer, ML.HYBRID_NAME);
            esriHybridLayer = ML.createEsriHybridLayer(token, !!status.base);
            if (esriHybridLayer) {
                activeLayersControl.addBaseLayer(esriHybridLayer, ML.HYBRID_NAME);
                if (activeBaseMap) activeBaseMap[ML.HYBRID_NAME] = esriHybridLayer;
            }
            if (status.base) {
                basePmtilesLayer = ML.createBasePmtilesLayer(token);
                if (basePmtilesLayer) {
                    activeLayersControl.addBaseLayer(basePmtilesLayer, ML.BASE_NAME);
                    if (activeBaseMap) activeBaseMap[ML.BASE_NAME] = basePmtilesLayer;
                    if (wasHybrid && esriHybridLayer) switchBaseLayer(activeMap, esriHybridLayer);
                    else if (!hadOtherBase) switchBaseLayer(activeMap, basePmtilesLayer);
                }
            } else if (wasHybrid && esriHybridLayer) {
                switchBaseLayer(activeMap, esriHybridLayer);
            }
            contoursLayer = removeManagedLayer(contoursLayer, null);
            if (status.contours) {
                ML.attachContoursOverlay(activeMap, activeLayersControl, token, null, function (l) { contoursLayer = l; }, true);
            }
        }).catch(function () {});
    }

    function refreshProfiles(profilesArray) {
        if (!Array.isArray(profilesArray) || profilesArray.length === 0) return;
        BR.conf.profiles = profilesArray;
        var group = document.getElementById('profile');
        if (!group) return;
        var selectedVal = null;
        for (var s = 0; s < group.children.length; s++) if (group.children[s].selected) selectedVal = group.children[s].value;
        while (group.children.length > 1) group.removeChild(group.lastChild);
        var reselected = false;
        for (var i = 0; i < profilesArray.length; i++) {
            var name = profilesArray[i];
            var opt = document.createElement('option');
            opt.value = name;
            var label = window.i18next ? i18next.t('navbar.profile.' + name) : name;
            opt.text = label && label.indexOf('navbar.profile.') !== 0 ? label : name;
            if (selectedVal === name) { opt.selected = true; opt.disabled = true; reselected = true; }
            group.appendChild(opt);
        }
        if (!reselected && group.children.length > 1) group.children[1].selected = true;
        if (window.$ && $('#profile-alternative').selectpicker) $('#profile-alternative').selectpicker('refresh');
    }

    function getViewportState() {
        var init = (window.BR && BR.conf && BR.conf.initialMapLocation) || [48.9226, 24.7111];
        var center = { lat: init[0], lon: init[1] }, bounds = null;
        if (activeMap && typeof activeMap.getCenter === 'function') {
            var c = activeMap.getCenter();
            if (c && typeof c.wrap === 'function') c = c.wrap();
            center = { lat: c.lat, lon: c.lng };
            if (typeof activeMap.getBounds === 'function') {
                var b = activeMap.getBounds();
                bounds = {
                    west: Math.max(-180, b.getWest()), south: Math.max(-85.05, b.getSouth()),
                    east: Math.min(180, b.getEast()), north: Math.min(85.05, b.getNorth()),
                };
            }
        }
        return { lat: center.lat, lon: center.lon, bounds: bounds };
    }

    function pushViewportToNative() {
        try {
            if (!window.AndroidBridge || typeof AndroidBridge.updateViewport !== 'function') return;
            var st = getViewportState();
            if (st.bounds) AndroidBridge.updateViewport(st.lat, st.lon, st.bounds.west, st.bounds.south, st.bounds.east, st.bounds.north);
            else AndroidBridge.updateViewport(st.lat, st.lon, NaN, NaN, NaN, NaN);
        } catch (_e) {}
    }

    window.OfflineBRouterBridge = {
        getMapCenter: function () { var s = getViewportState(); return { lat: s.lat, lon: s.lon }; },
        getMapCenterJson: function () { var s = getViewportState(); return JSON.stringify({ lat: s.lat, lon: s.lon }); },
        getViewportJson: function () { pushViewportToNative(); return JSON.stringify(getViewportState()); },
        openDataManager: function () {
            var st = getViewportState();
            pushViewportToNative();
            if (window.AndroidBridge && AndroidBridge.openDataManagerWithBounds) {
                if (st.bounds) AndroidBridge.openDataManagerWithBounds(st.lat, st.lon, st.bounds.west, st.bounds.south, st.bounds.east, st.bounds.north);
                else AndroidBridge.openDataManager(st.lat, st.lon);
            }
        },
        reloadOfflineLayers: reloadOfflineLayers,
        refreshProfiles: refreshProfiles,
        requestActiveRouteExport: function () { if (window.OfflineExportBridge) window.OfflineExportBridge.requestActiveRouteExport(); },
    };
})();
