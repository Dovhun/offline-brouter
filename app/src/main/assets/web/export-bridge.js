(function () {
    'use strict';

    var activeExportCtrl = null;

    function tr(key, vars) {
        return (window.AppI18n && typeof AppI18n.t === 'function') ? AppI18n.t(key, vars) : key;
    }

    function reportExportError(err) {
        var msg = (err && err.message) ? err.message : String(err || 'Export failed');
        try { console.error('[Export]', err); } catch (_c) {}
        try {
            if (window.AndroidBridge && typeof AndroidBridge.reportJsError === 'function') {
                AndroidBridge.reportJsError(String(msg));
                return;
            }
        } catch (_b) {}
        try { if (typeof window.alert === 'function') window.alert(tr('export_error_prefix') + msg); } catch (_a) {}
    }

    function keepExportButtonEnabled() {
        var el = document.getElementById('exportButton');
        if (!el) return;
        if (el.classList && el.classList.contains('disabled')) el.classList.remove('disabled');
        if (el.hasAttribute && el.hasAttribute('disabled')) el.removeAttribute('disabled');
        if (el.disabled) el.disabled = false;
    }

    function getSelectedProfile() {
        var grp = document.getElementById('profile');
        if (!grp || !grp.children) return '';
        for (var i = 0; i < grp.children.length; i++) {
            var opt = grp.children[i];
            if (opt && opt.selected && opt.value && opt.value !== 'Custom') return String(opt.value);
        }
        return '';
    }

    function callNativeExport(name, profile, geo, gpx) {
        if (!window.AndroidBridge || typeof AndroidBridge.openExportDialog !== 'function') {
            reportExportError('AndroidBridge.openExportDialog unavailable');
            return;
        }
        AndroidBridge.openExportDialog(
            String(name || ''),
            String(profile || ''),
            String(geo || ''),
            String(gpx || '')
        );
    }

    function requestActiveRouteExport() {
        try {
            var ctrl = activeExportCtrl;
            var profile = getSelectedProfile();
            var distEl = document.getElementById('distance');
            var distText = (distEl && distEl.textContent) ? distEl.textContent.trim() : '';
            var defaultName = (distText && distText !== '-')
                ? tr('export_default_route', { dist: distText })
                : tr('export_default_course');
            var nameEl = document.getElementById('trackname');
            var name = (nameEl && nameEl.value && nameEl.value.trim()) ? nameEl.value.trim() : defaultName;

            if (!ctrl || !ctrl.latLngs || ctrl.latLngs.length < 2) {
                if (ctrl && window.AndroidBridge && typeof AndroidBridge.clearCachedRoute === 'function') {
                    AndroidBridge.clearCachedRoute();
                }
                callNativeExport(name, profile, '', '');
                return;
            }
            var gpx = '';
            var fallbackGeo = '';
            try { gpx = ctrl._formatTrack('gpx', name, false) || ''; } catch (_e) {}
            try { fallbackGeo = JSON.stringify(BR.Export._concatTotalTrack(ctrl.segments)); } catch (_e2) {}

            var hasBeeline = window.BR && BR.Routing && BR.Routing.hasBeeline && BR.Routing.hasBeeline(ctrl.segments);
            if (!hasBeeline && ctrl.router && typeof ctrl.router.getUrl === 'function' && typeof fetch === 'function') {
                var pois = ctrl.pois && ctrl.pois.getMarkers ? ctrl.pois.getMarkers() : null;
                var url = ctrl.router.getUrl(ctrl.latLngs, null, pois, null, 'geojson', encodeURIComponent(name), false);
                if (url && url.indexOf('timode=') === -1) url += '&timode=3';
                fetch(url)
                    .then(function (r) { return r.ok ? r.text() : Promise.reject(new Error('HTTP ' + r.status)); })
                    .then(function (geo) {
                        try { callNativeExport(name, profile, geo || fallbackGeo || '', gpx); }
                        catch (err) { reportExportError(err); }
                    })
                    .catch(function () {
                        try { callNativeExport(name, profile, fallbackGeo || '', gpx); }
                        catch (err) { reportExportError(err); }
                    });
            } else {
                callNativeExport(name, profile, fallbackGeo || '', gpx);
            }
        } catch (err) {
            reportExportError(err);
        }
    }

    // Bind Export button handler FIRST, completely isolated from BR/Leaflet hooks
    try {
        keepExportButtonEnabled();
        var expEl = document.getElementById('exportButton');
        if (expEl && typeof MutationObserver === 'function') {
            new MutationObserver(keepExportButtonEnabled).observe(expEl, {
                attributes: true,
                attributeFilter: ['class', 'disabled'],
            });
        }
        document.addEventListener('click', function (ev) {
            try {
                var rawTarget = ev.target;
                var el = (rawTarget && rawTarget.nodeType === 1) ? rawTarget : (rawTarget && rawTarget.parentElement);
                var btn = (el && typeof el.closest === 'function') ? el.closest('#exportButton, #garminFitExportBtn') : null;
                if (!btn) return;
                ev.preventDefault();
                ev.stopPropagation();
                if (typeof ev.stopImmediatePropagation === 'function') ev.stopImmediatePropagation();
                requestActiveRouteExport();
            } catch (err) {
                reportExportError(err);
            }
        }, true);
    } catch (initErr) {
        reportExportError(initErr);
    }

    // Hook BR.Export independently so failures here never affect button click binding
    try {
        if (window.BR && BR.Export && BR.Export.prototype) {
            if (BR.Export.prototype.initialize) {
                var origExportInit = BR.Export.prototype.initialize;
                BR.Export.prototype.initialize = function () {
                    activeExportCtrl = this;
                    var res = origExportInit.apply(this, arguments);
                    keepExportButtonEnabled();
                    return res;
                };
            }
            if (BR.Export.prototype.update) {
                var origExportUpdate = BR.Export.prototype.update;
                BR.Export.prototype.update = function (latLngs) {
                    activeExportCtrl = this;
                    var res = origExportUpdate.apply(this, arguments);
                    keepExportButtonEnabled();
                    if ((!latLngs || latLngs.length < 2) && window.AndroidBridge && typeof AndroidBridge.clearCachedRoute === 'function') {
                        AndroidBridge.clearCachedRoute();
                    }
                    return res;
                };
            }
        }
    } catch (hookErr) {
        reportExportError(hookErr);
    }

    window.OfflineExportBridge = {
        requestActiveRouteExport: requestActiveRouteExport,
        keepExportButtonEnabled: keepExportButtonEnabled,
    };
})();
