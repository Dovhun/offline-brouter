(function () {
    'use strict';

    var ORIGIN = 'http://127.0.0.1:17777';
    var PROTOCOL = 'offline-osm';
    var DEFAULT_BOUNDS = [-180, -85.0511, 180, 85.0511];
    var TILE_URL_RE = /^offline-osm:\/\/(?:tile\/([^/?#]+)\/)?(\d+)\/(\d+)\/(\d+)/;

    var loadedToken = null;
    var loadedPromise = null;

    function tileYToLat(y, n) {
        return (Math.atan(Math.sinh(Math.PI * (1 - (2 * y) / n))) * 180) / Math.PI;
    }

    function tileToBbox(z, x, y) {
        var n = Math.pow(2, z);
        return [(x / n) * 360 - 180, tileYToLat(y + 1, n), ((x + 1) / n) * 360 - 180, tileYToLat(y, n)];
    }

    function boxesIntersect(a, b) {
        return !(a[2] < b[0] || a[0] > b[2] || a[3] < b[1] || a[1] > b[3]);
    }

    function boxArea(b) {
        return Math.max(0, b[2] - b[0]) * Math.max(0, b[3] - b[1]);
    }

    function selectArchives(archives, z, x, y) {
        if (!Array.isArray(archives) || archives.length === 0) return [];
        var tbox = tileToBbox(z, x, y);
        var hits = [];
        for (var i = 0; i < archives.length; i++) {
            var a = archives[i];
            if (z < a.minZoom || z > a.maxZoom) continue;
            if (!a.bounds || boxesIntersect(a.bounds, tbox)) hits.push(a);
        }
        hits.sort(function (a, b) {
            if (b.maxZoom !== a.maxZoom) return b.maxZoom - a.maxZoom;
            if (!!a.legacy !== !!b.legacy) return a.legacy ? 1 : -1;
            return boxArea(a.bounds || DEFAULT_BOUNDS) - boxArea(b.bounds || DEFAULT_BOUNDS);
        });
        return hits;
    }

    function openArchiveEntry(raw, token) {
        var sep = raw.url.indexOf('?') === -1 ? '?' : '&';
        var archive = new window.pmtiles.PMTiles(raw.url + sep + 'v=' + encodeURIComponent(String(raw.lastModified || token || '1')));
        var entry = {
            id: raw.id,
            url: raw.url,
            legacy: !!raw.legacy,
            minZoom: typeof raw.minZoom === 'number' ? raw.minZoom : 0,
            maxZoom: typeof raw.maxZoom === 'number' ? raw.maxZoom : 15,
            bounds: Array.isArray(raw.bounds) && raw.bounds.length === 4 ? raw.bounds : null,
            archive: archive,
        };
        if (entry.bounds && typeof raw.maxZoom === 'number') return Promise.resolve(entry);
        return archive.getHeader().then(function (h) {
            if (h) {
                if (typeof h.minZoom === 'number') entry.minZoom = h.minZoom;
                if (typeof h.maxZoom === 'number') entry.maxZoom = h.maxZoom;
                if (h.minLon < h.maxLon && h.minLat < h.maxLat) entry.bounds = [h.minLon, h.minLat, h.maxLon, h.maxLat];
            }
            return entry;
        }).catch(function () { return entry; });
    }

    function loadManifest(token) {
        var key = String(token || '1');
        if (loadedPromise && loadedToken === key) return loadedPromise;
        loadedToken = key;
        loadedPromise = fetch(ORIGIN + '/pmtiles/manifest.json?v=' + encodeURIComponent(key), { cache: 'no-store' })
            .then(function (r) { return r.ok ? r.json() : { archives: [] }; })
            .then(function (manifest) {
                var list = (manifest && Array.isArray(manifest.archives)) ? manifest.archives : [];
                if (!window.pmtiles || list.length === 0) return [];
                return Promise.all(list.map(function (item) { return openArchiveEntry(item, key); }));
            })
            .catch(function (err) {
                console.error('[PMTilesMux] manifest load failed:', err);
                return [];
            });
        return loadedPromise;
    }

    function buildTileJson(archives, token) {
        var minZ = 0, maxZ = 15, bounds = DEFAULT_BOUNDS;
        if (archives.length > 0) {
            minZ = archives[0].minZoom;
            maxZ = archives[0].maxZoom;
            var w = 180, s = 90, e = -180, n = -90, hasBounds = false;
            for (var i = 0; i < archives.length; i++) {
                var a = archives[i];
                if (a.minZoom < minZ) minZ = a.minZoom;
                if (a.maxZoom > maxZ) maxZ = a.maxZoom;
                if (a.bounds) {
                    hasBounds = true;
                    if (a.bounds[0] < w) w = a.bounds[0];
                    if (a.bounds[1] < s) s = a.bounds[1];
                    if (a.bounds[2] > e) e = a.bounds[2];
                    if (a.bounds[3] > n) n = a.bounds[3];
                }
            }
            if (hasBounds && w < e && s < n) bounds = [w, s, e, n];
        }
        return {
            tiles: [PROTOCOL + '://tile/' + encodeURIComponent(String(token || '1')) + '/{z}/{x}/{y}'],
            minzoom: minZ,
            maxzoom: maxZ,
            bounds: bounds,
        };
    }

    function extractToken(url) {
        var m = /[?&]v=([^&#]+)/.exec(url || '');
        return m ? decodeURIComponent(m[1]) : (loadedToken || '1');
    }

    function handleAsync(params, abortController) {
        var url = params && params.url ? params.url : '';
        if ((params && params.type === 'json') || url.indexOf(PROTOCOL + '://manifest') === 0) {
            var mToken = extractToken(url);
            return loadManifest(mToken).then(function (archives) { return { data: buildTileJson(archives, mToken) }; });
        }
        var match = TILE_URL_RE.exec(url);
        if (!match) return Promise.resolve({ data: new Uint8Array(0) });
        var token = match[1] || loadedToken || '1';
        var z = parseInt(match[2], 10), x = parseInt(match[3], 10), y = parseInt(match[4], 10);
        var signal = abortController ? abortController.signal : undefined;

        return loadManifest(token).then(function (archives) {
            var candidates = selectArchives(archives, z, x, y);
            var idx = 0;
            function tryNext() {
                if (idx >= candidates.length || (signal && signal.aborted)) return Promise.resolve({ data: new Uint8Array(0) });
                var entry = candidates[idx++];
                return Promise.resolve(entry.archive.getZxy(z, x, y, signal)).then(
                    function (res) { return (res && res.data) ? { data: new Uint8Array(res.data) } : tryNext(); },
                    function (err) { if (err && err.name === 'AbortError') throw err; return tryNext(); }
                );
            }
            return tryNext();
        });
    }

    function protocolHandler(params, abortOrCallback) {
        if (typeof abortOrCallback === 'function') {
            var ac = new AbortController();
            handleAsync(params, ac).then(
                function (res) { abortOrCallback(null, res.data, '', ''); },
                function (err) { abortOrCallback(err); }
            );
            return { cancel: function () { ac.abort(); } };
        }
        return handleAsync(params, abortOrCallback || new AbortController());
    }

    if (window.maplibregl && typeof maplibregl.addProtocol === 'function') {
        maplibregl.addProtocol(PROTOCOL, protocolHandler);
    }

    window.OfflinePmtilesMultiplexer = {
        PROTOCOL: PROTOCOL,
        manifestUrl: function (token) { return PROTOCOL + '://manifest?v=' + encodeURIComponent(String(token || '1')); },
        refresh: function (token) { loadedToken = null; loadedPromise = null; if (token) loadManifest(token); },
        tileToBbox: tileToBbox,
        selectArchives: selectArchives,
        buildTileJson: buildTileJson,
        handleRequest: protocolHandler,
    };
})();
