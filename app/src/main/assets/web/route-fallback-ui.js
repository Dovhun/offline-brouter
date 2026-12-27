(function () {
    'use strict';

    var STATS_IDS = ['distance', 'totaltime', 'totalenergy', 'meanenergy', 'ascend', 'plainascend', 'cost', 'meancostfactor'];
    var savedStatsInfoHtml = null;

    function tr(key, vars) {
        return (window.AppI18n && typeof AppI18n.t === 'function') ? AppI18n.t(key, vars) : key;
    }

    function lang() {
        return (window.AppI18n && typeof AppI18n.getLang === 'function') ? AppI18n.getLang() : 'en';
    }

    function fmtNum(val, decimals) {
        return (window.AppI18n && typeof AppI18n.formatNumber === 'function')
            ? AppI18n.formatNumber(val, decimals)
            : Number(val).toFixed(decimals);
    }

    function el(tag, cls, text) {
        var n = document.createElement(tag);
        if (cls) n.className = cls;
        if (text != null) n.textContent = text;
        return n;
    }

    function calcStraightLineKm(wps) {
        if (!wps || wps.length < 2) return 0;
        var total = 0, rad = Math.PI / 180;
        for (var i = 1; i < wps.length; i++) {
            var a = wps[i - 1], b = wps[i];
            if (!a || !b || !isFinite(a.lat) || !isFinite(b.lat)) continue;
            var dLat = (b.lat - a.lat) * rad, dLon = (b.lng - a.lng) * rad;
            var s = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                Math.cos(a.lat * rad) * Math.cos(b.lat * rad) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
            total += 6371.0088 * 2 * Math.atan2(Math.sqrt(s), Math.sqrt(1 - s));
        }
        return total;
    }

    function markRouteFailed(wps) {
        for (var i = 0; i < STATS_IDS.length; i++) {
            var node = document.getElementById(STATS_IDS[i]);
            if (node) node.textContent = '-';
        }
        var sc = document.getElementById('stats-container');
        var si = document.getElementById('stats-info');
        if (sc) sc.style.display = 'none';
        if (si) {
            if (savedStatsInfoHtml === null) savedStatsInfoHtml = si.innerHTML;
            si.style.display = '';
            var km = calcStraightLineKm(wps);
            var label = km > 0.05
                ? tr('route_not_built_straight', { km: fmtNum(km, 1) })
                : tr('route_not_built');
            si.textContent = '';
            var wrap = el('div');
            wrap.appendChild(el('span', 'fa fa-exclamation-triangle mr-1'));
            wrap.appendChild(document.createTextNode(label));
            si.appendChild(wrap);
        }
        try { if (window.AndroidBridge && AndroidBridge.clearCachedRoute) AndroidBridge.clearCachedRoute(); } catch (_e) {}
    }

    function restoreStatsInfo() {
        var si = document.getElementById('stats-info');
        if (si && savedStatsInfoHtml !== null) {
            si.innerHTML = savedStatsInfoHtml;
            savedStatsInfoHtml = null;
        }
    }

    function getMissingTiles(info) {
        if (info && Array.isArray(info.missingTiles) && info.missingTiles.length > 0) return info.missingTiles;
        return (info && info.tileId) ? [info.tileId] : [];
    }

    function regionDisplayName(region) {
        if (lang() === 'uk') return region.shortUk || region.nameUk || region.nameEn || '';
        return region.shortEn || region.nameEn || region.nameUk || '';
    }

    function buildMissingTileText(info, online) {
        var files = (info && Array.isArray(info.missingTileFiles) && info.missingTileFiles.length > 0)
            ? info.missingTileFiles
            : [info.tileFile || (info.tileId + '.rd5')];
        var extra = (info && info.cappedExtra > 0) ? tr('missing_tile_more', { count: info.cappedExtra }) : '';
        var tilesLabel = files.join(', ') + extra;
        var offlineSuffix = online ? '' : tr('missing_tile_offline');
        if (info.isUkraine && info.regions && info.regions.length > 0) {
            var shown = [];
            for (var i = 0; i < Math.min(3, info.regions.length); i++) shown.push(regionDisplayName(info.regions[i]));
            var names = shown.join(', ') + (info.regions.length > 3 ? tr('missing_tile_and_more') : '');
            return tr('missing_tile_ukraine', { tiles: tilesLabel, names: names }) + offlineSuffix;
        }
        return tr('missing_tile_foreign', { tiles: tilesLabel }) + offlineSuffix;
    }

    function formatDownloadBtnLabel(info) {
        var tiles = getMissingTiles(info);
        if (tiles.length > 1) return tr('btn_dl_rd5_many', { count: tiles.length });
        return tiles.length === 1 ? tr('btn_dl_rd5_one', { tile: tiles[0] }) : tr('btn_dl_rd5_generic');
    }

    function renderMissingTileBanner(msgEl, info, opts) {
        if (!msgEl) return;
        opts = opts || {};
        if (window.L && L.DomEvent && L.DomEvent.disableClickPropagation) L.DomEvent.disableClickPropagation(msgEl);
        msgEl.textContent = '';

        var alertDiv = el('div', 'alert alert-warning alert-dismissible fade show offline-tile-banner');
        alertDiv.setAttribute('role', 'alert');

        var closeBtn = el('button', 'close', '×');
        closeBtn.type = 'button';
        closeBtn.setAttribute('aria-label', tr('btn_close'));
        closeBtn.addEventListener('click', function () {
            msgEl.textContent = '';
            if (typeof opts.onDismiss === 'function') opts.onDismiss();
        });
        alertDiv.appendChild(closeBtn);
        alertDiv.appendChild(el('div', 'offline-tile-text', buildMissingTileText(info, !!opts.online)));

        if (opts.state === 'downloading') {
            var parts = [];
            if (opts.progressHeadline) parts.push(opts.progressHeadline);
            if (opts.progressDetail) parts.push(opts.progressDetail);
            alertDiv.appendChild(el('div', 'offline-tile-progress', parts.join(' • ') || tr('rd5_downloading_generic')));
            var bar = el('div', 'offline-tile-bar');
            var fill = el('div', 'offline-tile-bar-fill' + (opts.percent == null ? ' indeterminate' : ''));
            if (opts.percent != null) fill.style.width = Math.max(2, Math.min(100, Number(opts.percent))) + '%';
            bar.appendChild(fill);
            alertDiv.appendChild(bar);
        } else if (opts.state === 'error' && opts.errorNote) {
            alertDiv.appendChild(el('div', 'offline-tile-error', opts.errorNote));
        } else if (opts.state === 'cancelled') {
            alertDiv.appendChild(el('div', 'offline-tile-muted', opts.errorNote || tr('rd5_cancelled')));
        }

        var actions = el('div', 'offline-tile-actions');
        if (opts.state === 'downloading') {
            var cancelBtn = el('button', 'btn btn-sm offline-tile-cancel-btn', tr('btn_cancel'));
            cancelBtn.type = 'button';
            cancelBtn.addEventListener('click', function () { if (typeof opts.onCancel === 'function') opts.onCancel(); });
            actions.appendChild(cancelBtn);
        } else {
            var dlLabel = opts.online ? formatDownloadBtnLabel(info) : tr('btn_dl_rd5_offline');
            var dlBtn = el('button', 'btn btn-sm offline-tile-dl-btn', dlLabel);
            dlBtn.type = 'button';
            dlBtn.disabled = !opts.online;
            dlBtn.addEventListener('click', function () { if (opts.online && typeof opts.onDownload === 'function') opts.onDownload(); });
            actions.appendChild(dlBtn);
        }

        var secLabel = (info.isUkraine && info.primaryId) ? tr('btn_full_region') : tr('btn_advanced');
        var secBtn = el('button', 'btn btn-sm offline-tile-secondary-btn', secLabel);
        secBtn.type = 'button';
        secBtn.addEventListener('click', function () { if (typeof opts.onOpenManager === 'function') opts.onOpenManager(); });
        actions.appendChild(secBtn);

        alertDiv.appendChild(actions);
        msgEl.appendChild(alertDiv);
    }

    window.OfflineRouteFallbackUi = {
        calcStraightLineKm: calcStraightLineKm,
        markRouteFailed: markRouteFailed,
        restoreStatsInfo: restoreStatsInfo,
        buildMissingTileText: buildMissingTileText,
        formatDownloadBtnLabel: formatDownloadBtnLabel,
        renderMissingTileBanner: renderMissingTileBanner,
    };
})();
