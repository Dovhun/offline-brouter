(function () {
    'use strict';

    var UI = window.OfflineRouteFallbackUi;
    var MISSING_TILE_RE = /datafile\s+([EW]\d+_[NS]\d+)\.rd5\s+not\s+found/i;

    var activeRouting = null;
    var activeBannerInfo = null;
    var activeMsgId = 'message';
    var bannerDismissed = false;
    var downloading = false;
    var lastState = 'idle';
    var lastExtra = null;

    function tr(key, vars) {
        return (window.AppI18n && typeof AppI18n.t === 'function') ? AppI18n.t(key, vars) : key;
    }

    function isDeviceOnline() {
        try {
            if (window.AndroidBridge && typeof AndroidBridge.isOnline === 'function') return !!AndroidBridge.isOnline();
        } catch (_e) {}
        return typeof navigator !== 'undefined' ? navigator.onLine !== false : false;
    }

    function parseMissingTile(msg) {
        var m = MISSING_TILE_RE.exec(String(msg || ''));
        return m ? m[1].toUpperCase() : null;
    }

    function resolveMissingTile(rawMsg) {
        var tileId = parseMissingTile(rawMsg);
        if (!tileId) return null;
        var wps = (activeRouting && activeRouting.getWaypoints) ? activeRouting.getWaypoints() : [];
        var pts = [];
        for (var i = 0; i < wps.length; i++) {
            if (wps[i] && isFinite(wps[i].lat) && isFinite(wps[i].lng)) {
                pts.push(wps[i].lat.toFixed(5) + ',' + wps[i].lng.toFixed(5));
            }
        }
        var center = (window.OfflineBRouterBridge && OfflineBRouterBridge.getMapCenter)
            ? OfflineBRouterBridge.getMapCenter() : { lat: NaN, lon: NaN };
        try {
            if (window.AndroidBridge && typeof AndroidBridge.resolveMissingTile === 'function') {
                var raw = AndroidBridge.resolveMissingTile(
                    String(rawMsg), pts.join('|'), Number(center.lat), Number(center.lon)
                );
                if (raw) return JSON.parse(raw);
            }
        } catch (_e) {}
        return {
            tileId: tileId, tileFile: tileId + '.rd5',
            missingTiles: [tileId], missingTileFiles: [tileId + '.rd5'], cappedExtra: 0,
            isUkraine: false, primaryId: null, primaryName: null, regions: [],
        };
    }

    function openDataManagerFor(info) {
        try {
            var st = (window.OfflineBRouterBridge && OfflineBRouterBridge.getViewportJson)
                ? JSON.parse(OfflineBRouterBridge.getViewportJson()) : { lat: 48.9226, lon: 24.7111, bounds: null };
            var b = st.bounds || { west: NaN, south: NaN, east: NaN, north: NaN };
            var tab = (info && info.isUkraine && info.primaryId) ? 0 : 2;
            var regionId = (info && info.isUkraine && info.primaryId) ? String(info.primaryId) : '';
            var tileId = (info && info.tileId) ? String(info.tileId) : '';
            if (window.AndroidBridge && typeof AndroidBridge.openDataManagerForTarget === 'function') {
                AndroidBridge.openDataManagerForTarget(st.lat, st.lon, b.west, b.south, b.east, b.north, tab, regionId, tileId);
            } else if (window.OfflineBRouterBridge && OfflineBRouterBridge.openDataManager) {
                OfflineBRouterBridge.openDataManager();
            }
        } catch (_e) {}
    }

    function renderBanner(info, state, extra) {
        if (!UI || !info) return;
        var msgEl = document.getElementById(activeMsgId);
        if (!msgEl) return;
        lastState = state || 'idle';
        lastExtra = extra || {};
        UI.renderMissingTileBanner(msgEl, info, {
            online: isDeviceOnline(),
            state: lastState,
            progressHeadline: lastExtra.headline || '',
            progressDetail: lastExtra.detail || '',
            percent: lastExtra.percent != null ? lastExtra.percent : null,
            errorNote: lastExtra.errorNote || '',
            onDownload: function () { startRd5Download(info); },
            onCancel: cancelRd5Download,
            onOpenManager: function () { openDataManagerFor(info); },
            onDismiss: function () { bannerDismissed = true; },
        });
    }

    function startRd5Download(info) {
        if (downloading || !info) return;
        if (!isDeviceOnline()) {
            renderBanner(info, 'error', { errorNote: tr('rd5_offline_error') });
            return;
        }
        var tiles = (Array.isArray(info.missingTiles) && info.missingTiles.length > 0) ? info.missingTiles : [info.tileId];
        if (!window.AndroidBridge || typeof AndroidBridge.downloadMissingRd5 !== 'function') {
            renderBanner(info, 'error', { errorNote: tr('rd5_unavailable') });
            return;
        }
        downloading = true;
        bannerDismissed = false;
        activeBannerInfo = info;
        renderBanner(info, 'downloading', {
            headline: tiles.length === 1
                ? tr('rd5_downloading_one', { tile: tiles[0] })
                : tr('rd5_downloading_many', { count: tiles.length }),
            detail: tr('rd5_connecting'),
            percent: null,
        });
        AndroidBridge.downloadMissingRd5(JSON.stringify(tiles));
    }

    function cancelRd5Download() {
        try {
            if (window.AndroidBridge && typeof AndroidBridge.cancelMissingRd5Download === 'function') {
                AndroidBridge.cancelMissingRd5Download();
            }
        } catch (_e) {}
    }

    function triggerLocalAutoReroute() {
        if (!activeRouting || typeof activeRouting.rerouteAllSegments !== 'function') return;
        var wps = activeRouting.getWaypoints ? activeRouting.getWaypoints() : [];
        if (!wps || wps.length < 2) return;
        activeRouting.rerouteAllSegments(function (err) {
            var aborted = (window.L && L.BRouter && L.BRouter.ABORTED_ERROR) || 'aborted';
            if (err === aborted) return;
            activeRouting.fire('routing:rerouteSegmentEnd', { err: err || null });
        });
    }

    function handleDownloadProgress(ev) {
        if (!ev || typeof ev !== 'object') return;
        var st = String(ev.status || '');
        if (st === 'running') {
            downloading = true;
            if (!bannerDismissed && activeBannerInfo) {
                renderBanner(activeBannerInfo, 'downloading', {
                    headline: ev.headline || '',
                    detail: ev.detail || '',
                    percent: (typeof ev.percent === 'number') ? ev.percent : null,
                });
            }
            return;
        }
        downloading = false;
        if (st === 'succeeded') {
            var msgEl = document.getElementById(activeMsgId);
            if (msgEl) msgEl.textContent = '';
            activeBannerInfo = null;
            bannerDismissed = false;
            triggerLocalAutoReroute();
        } else if (st === 'cancelled') {
            if (!bannerDismissed && activeBannerInfo) {
                renderBanner(activeBannerInfo, 'cancelled', { errorNote: ev.message || tr('rd5_cancelled') });
            }
        } else if (st === 'failed') {
            if (!bannerDismissed && activeBannerInfo) {
                renderBanner(activeBannerInfo, 'error', { errorNote: ev.message || tr('rd5_failed') });
            }
        }
    }

    if (window.AppI18n && typeof AppI18n.onChange === 'function') {
        AppI18n.onChange(function () {
            if (!bannerDismissed && activeBannerInfo) {
                if (UI) UI.markRouteFailed((activeRouting && activeRouting.getWaypoints) ? activeRouting.getWaypoints() : []);
                renderBanner(activeBannerInfo, lastState, lastExtra);
            }
        });
    }

    if (window.BR && BR.Message && BR.Message.prototype && BR.Message.prototype.showError) {
        var origShowError = BR.Message.prototype.showError;
        BR.Message.prototype.showError = function (err) {
            if (this.id === 'message') {
                activeMsgId = this.id;
                var raw = (err && err.message) ? String(err.message) : String(err || '');
                if (UI) UI.markRouteFailed((activeRouting && activeRouting.getWaypoints) ? activeRouting.getWaypoints() : []);
                var info = resolveMissingTile(raw);
                if (info) {
                    activeBannerInfo = info;
                    bannerDismissed = false;
                    renderBanner(info, downloading ? 'downloading' : 'idle', null);
                    return;
                }
            }
            return origShowError.apply(this, arguments);
        };
    }

    if (window.BR && BR.TrackStats && BR.TrackStats.prototype && BR.TrackStats.prototype.update) {
        var origStatsUpdate = BR.TrackStats.prototype.update;
        BR.TrackStats.prototype.update = function () {
            if (UI) UI.restoreStatsInfo();
            return origStatsUpdate.apply(this, arguments);
        };
    }

    if (window.BR && BR.Routing && BR.Routing.prototype) {
        var origOnAdd = BR.Routing.prototype.onAdd;
        if (typeof origOnAdd === 'function') {
            BR.Routing.prototype.onAdd = function () { activeRouting = this; return origOnAdd.apply(this, arguments); };
        }
        var origClear = BR.Routing.prototype.clear;
        if (typeof origClear === 'function') {
            BR.Routing.prototype.clear = function () {
                activeBannerInfo = null;
                bannerDismissed = true;
                if (UI) UI.restoreStatsInfo();
                if (window.BR && BR.message && typeof BR.message.hide === 'function') BR.message.hide();
                return origClear.apply(this, arguments);
            };
        }
    }

    window.__onRd5DownloadProgress = handleDownloadProgress;
    window.OfflineRouteFallback = {
        parseMissingTile: parseMissingTile,
        resolveMissingTile: resolveMissingTile,
        handleDownloadProgress: handleDownloadProgress,
        isDownloading: function () { return downloading; },
    };
})();
