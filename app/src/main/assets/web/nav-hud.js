(function () {
    'use strict';

    var MODE_OFF = 0, MODE_FOLLOW = 1, MODE_HEADING = 2;
    var ROTATED_PANES = ['overlayPane', 'tracks', 'shadowPane', 'markerPane', 'tooltipPane', 'popupPane'];
    var mode = MODE_OFF, pannedAway = false, mapBound = false;
    var lastData = null, userMarker = null, accuracyCircle = null;
    var btnEl = null, pillEl = null, distEl = null, ascEl = null, offTrackEl = null;

    function tr(key, vars) {
        return (window.AppI18n && typeof AppI18n.t === 'function') ? AppI18n.t(key, vars) : key;
    }

    function fmtNum(val, dec) {
        return (window.AppI18n && typeof AppI18n.formatNumber === 'function') ? AppI18n.formatNumber(val, dec) : Number(val).toFixed(dec);
    }

    function getMap() { return window.OfflineBRouterMap || null; }

    function getActiveGlMaps() {
        var refs = window.OfflineActiveGlMaps;
        if (!refs) return [];
        var list = [];
        if (refs.base) list.push(refs.base);
        if (refs.contours) list.push(refs.contours);
        return list;
    }

    function setMapRotation(deg) {
        var map = getMap(), glMaps = getActiveGlMaps();
        var canRotate = glMaps.length > 0 && typeof deg === 'number' && isFinite(deg);
        var bearing = canRotate ? deg : 0;
        for (var i = 0; i < glMaps.length; i++) {
            try { glMaps[i].setBearing(bearing); } catch (_e) {}
        }
        if (!map || typeof map.getPane !== 'function') return;
        var origin = '', rot = '';
        if (canRotate && bearing !== 0) {
            var size = map.getSize();
            var pos = (typeof map._getMapPanePos === 'function') ? map._getMapPanePos() : { x: 0, y: 0 };
            origin = Math.round(size.x / 2 - pos.x) + 'px ' + Math.round(size.y / 2 - pos.y) + 'px';
            rot = 'rotate(' + (-bearing).toFixed(1) + 'deg)';
        }
        for (var p = 0; p < ROTATED_PANES.length; p++) {
            var pane = map.getPane(ROTATED_PANES[p]);
            if (pane && pane.style) {
                pane.style.transformOrigin = origin;
                pane.style.transform = rot;
            }
        }
    }

    function bindMapDragListener() {
        var map = getMap();
        if (!map || mapBound) return;
        mapBound = true;
        map.on('dragstart', function () {
            if (mode !== MODE_OFF && !pannedAway) {
                pannedAway = true;
                setMapRotation(0);
                renderButton();
            }
        });
    }

    function ensureUi() {
        if (btnEl) return;
        btnEl = document.createElement('button');
        btnEl.id = 'nav-gps-btn';
        btnEl.type = 'button';
        btnEl.setAttribute('aria-label', tr('nav_gps_aria'));
        btnEl.addEventListener('click', function (ev) {
            ev.preventDefault();
            ev.stopPropagation();
            onButtonTap();
        });
        document.body.appendChild(btnEl);

        pillEl = document.createElement('div');
        pillEl.id = 'nav-hud-pill';
        distEl = document.createElement('span');
        var sep = document.createElement('span');
        sep.className = 'nav-hud-sep';
        sep.textContent = '•';
        ascEl = document.createElement('span');
        offTrackEl = document.createElement('span');
        offTrackEl.id = 'nav-hud-offtrack';
        pillEl.appendChild(distEl);
        pillEl.appendChild(sep);
        pillEl.appendChild(ascEl);
        pillEl.appendChild(offTrackEl);
        document.body.appendChild(pillEl);
        renderButton();
    }

    function renderButton() {
        if (!btnEl) return;
        btnEl.innerHTML = mode === MODE_HEADING
            ? '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2L4.5 20.29l.71.71L12 18l6.79 3 .71-.71z"/></svg>'
            : '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8zm8.94 3A8.994 8.994 0 0 0 13 3.06V1h-2v2.06A8.994 8.994 0 0 0 3.06 11H1v2h2.06A8.994 8.994 0 0 0 11 20.94V23h2v-2.06A8.994 8.994 0 0 0 20.94 13H23v-2h-2.06zM12 19a7 7 0 1 1 0-14 7 7 0 0 1 0 14z"/></svg>';
        btnEl.className = '';
        if (mode === MODE_FOLLOW) btnEl.classList.add(pannedAway ? 'panned' : 'mode-follow');
        else if (mode === MODE_HEADING) btnEl.classList.add(pannedAway ? 'panned' : 'mode-heading');
        btnEl.title = mode === MODE_OFF ? tr('nav_gps_off') : (mode === MODE_FOLLOW ? tr('nav_gps_follow') : tr('nav_gps_heading'));
        btnEl.setAttribute('aria-label', tr('nav_gps_aria'));
    }

    function setNativeEnabled(enabled) {
        try {
            if (window.AndroidBridge && typeof AndroidBridge.setNavHudEnabled === 'function') {
                AndroidBridge.setNavHudEnabled(!!enabled);
            }
        } catch (_e) {}
    }

    function clearOverlay() {
        var map = getMap();
        if (map && userMarker && map.hasLayer(userMarker)) map.removeLayer(userMarker);
        if (map && accuracyCircle && map.hasLayer(accuracyCircle)) map.removeLayer(accuracyCircle);
        userMarker = null;
        accuracyCircle = null;
        setMapRotation(0);
        if (pillEl) pillEl.classList.remove('visible');
    }

    function onButtonTap() {
        bindMapDragListener();
        if (mode !== MODE_OFF && pannedAway) {
            pannedAway = false;
            renderButton();
            if (lastData) applyCamera(lastData);
            return;
        }
        mode = (mode + 1) % 3;
        pannedAway = false;
        renderButton();
        if (mode === MODE_OFF) {
            setNativeEnabled(false);
            clearOverlay();
        } else {
            if (mode === MODE_FOLLOW) setMapRotation(0);
            setNativeEnabled(true);
            if (lastData) applyCamera(lastData);
        }
    }

    function ensureMarkers(map, lat, lon, acc) {
        var r = Math.max(acc || 10, 5);
        if (!accuracyCircle) {
            accuracyCircle = L.circle([lat, lon], {
                radius: r, color: '#1a73e8', weight: 1, fillColor: '#1a73e8', fillOpacity: 0.14, interactive: false,
            }).addTo(map);
        } else {
            accuracyCircle.setLatLng([lat, lon]);
            accuracyCircle.setRadius(r);
        }
        if (!userMarker) {
            var html = '<div class="nav-user-wrap"><svg class="nav-heading-cone" viewBox="0 0 64 64">' +
                '<path d="M32 32 L18 4 A30 30 0 0 1 46 4 Z" fill="rgba(26,115,232,0.34)"/></svg>' +
                '<div class="nav-user-dot"></div></div>';
            userMarker = L.marker([lat, lon], {
                icon: L.divIcon({ className: 'nav-user-marker', html: html, iconSize: [64, 64], iconAnchor: [32, 32] }),
                interactive: false, zIndexOffset: 900,
            }).addTo(map);
        } else {
            userMarker.setLatLng([lat, lon]);
        }
    }

    function applyCamera(data) {
        var map = getMap();
        if (!map || pannedAway || mode === MODE_OFF) return;
        map.setView([data.lat, data.lon], Math.max(map.getZoom(), 15), { animate: false });
        if (mode === MODE_HEADING && typeof data.heading === 'number' && isFinite(data.heading)) {
            setMapRotation(data.heading);
        } else {
            setMapRotation(0);
        }
    }

    function updateHud(data) {
        if (!data || typeof data.lat !== 'number' || typeof data.lon !== 'number') return;
        lastData = data;
        if (mode === MODE_OFF) return;
        ensureUi();
        bindMapDragListener();
        var map = getMap();
        if (!map || !window.L) return;

        ensureMarkers(map, data.lat, data.lon, data.acc);
        var el = userMarker && userMarker.getElement ? userMarker.getElement() : null;
        var cone = el ? el.querySelector('.nav-heading-cone') : null;
        if (cone) {
            if (typeof data.heading === 'number' && isFinite(data.heading)) {
                cone.style.display = 'block';
                cone.style.transform = 'rotate(' + data.heading.toFixed(1) + 'deg)';
            } else {
                cone.style.display = 'none';
            }
        }
        applyCamera(data);
        if (pillEl && data.hasRoute) {
            var m = data.remDist || 0;
            distEl.textContent = m >= 1000 ? (fmtNum(m / 1000, 2) + ' ' + tr('unit_km')) : (Math.round(m) + ' ' + tr('unit_m'));
            ascEl.textContent = '+' + Math.round(data.remAsc || 0) + ' ' + tr('unit_m');
            if (data.offTrack) {
                offTrackEl.textContent = tr('nav_off_track', { m: Math.round(data.distTrack || 0) });
                offTrackEl.classList.add('visible');
            } else {
                offTrackEl.classList.remove('visible');
            }
            pillEl.classList.add('visible');
        } else if (pillEl) {
            pillEl.classList.remove('visible');
        }
    }

    if (window.AppI18n && typeof AppI18n.onChange === 'function') {
        AppI18n.onChange(function () {
            renderButton();
            if (lastData && mode !== MODE_OFF) updateHud(lastData);
        });
    }

    window.NavHud = {
        update: updateHud,
        onPermissionGranted: function () { renderButton(); },
        onPermissionDenied: function () { mode = MODE_OFF; pannedAway = false; clearOverlay(); renderButton(); },
        getMode: function () { return mode; },
    };

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', ensureUi);
    else ensureUi();
})();
