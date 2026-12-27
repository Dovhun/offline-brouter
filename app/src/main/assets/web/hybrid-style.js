(function () {
    'use strict';

    var ESRI_TILE_URL = 'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}';
    var HALO_DARK = 'rgba(0, 0, 0, 0.85)';
    var SERVICE_DETAILS = ['service', 'driveway', 'parking_aisle', 'alley', 'emergency_access', 'drive-through'];
    var PATH_DETAILS = ['path', 'footway', 'bridleway', 'steps', 'pedestrian'];

    var OMIT_LAYERS = {
        background: true,
        earth: true,
        landcover: true,
        landuse_nature: true,
        landuse_urban: true,
        water_polygon: true,
        buildings: true,
    };

    var FILTER_SERVICE = ['all', ['==', ['get', 'kind'], 'minor_road'], ['in', ['get', 'kind_detail'], ['literal', SERVICE_DETAILS]]];
    var FILTER_MINOR_NON_SERVICE = ['all', ['==', ['get', 'kind'], 'minor_road'], ['!', ['in', ['get', 'kind_detail'], ['literal', SERVICE_DETAILS]]]];
    var FILTER_TRACK = ['==', ['get', 'kind_detail'], 'track'];
    var FILTER_CYCLEWAY = ['==', ['get', 'kind_detail'], 'cycleway'];
    var FILTER_PATH_ONLY = [
        'all',
        ['any', ['==', ['get', 'kind'], 'path'], ['in', ['get', 'kind_detail'], ['literal', PATH_DETAILS]]],
        ['!=', ['get', 'kind_detail'], 'track'],
        ['!=', ['get', 'kind_detail'], 'cycleway'],
    ];

    var TRAIL_SPECS = {
        roads_track: {
            filter: FILTER_TRACK,
            color: '#ffd166',
            opacity: 0.94,
            dash: [4, 2],
            width: ['interpolate', ['linear'], ['zoom'], 11, 1.1, 14, 2.3, 16, 3.4],
            casingColor: 'rgba(0, 0, 0, 0.75)',
            casingWidth: ['interpolate', ['linear'], ['zoom'], 11, 2.8, 14, 4.4, 16, 5.8],
        },
        roads_path_trail: {
            filter: FILTER_PATH_ONLY,
            color: '#ff6b4a',
            opacity: 0.92,
            dash: [2, 2],
            width: ['interpolate', ['linear'], ['zoom'], 11, 0.7, 14, 1.4, 16, 2.1],
            casingColor: 'rgba(0, 0, 0, 0.72)',
            casingWidth: ['interpolate', ['linear'], ['zoom'], 11, 2.0, 14, 3.0, 16, 4.0],
        },
        roads_cycleway: {
            filter: FILTER_CYCLEWAY,
            color: '#4cc9f0',
            opacity: 0.92,
            dash: [3, 1.5],
            width: ['interpolate', ['linear'], ['zoom'], 11, 0.9, 14, 1.8, 16, 2.6],
            casingColor: 'rgba(0, 0, 0, 0.72)',
            casingWidth: ['interpolate', ['linear'], ['zoom'], 11, 2.3, 14, 3.6, 16, 4.6],
        },
    };

    var ROAD_COLORS = {
        roads_rail: { color: '#e0e0e0', opacity: 0.85 },
        roads_minor_casing: { color: 'rgba(0, 0, 0, 0.55)', opacity: 0.72, filter: FILTER_MINOR_NON_SERVICE },
        roads_minor: { color: '#ffffff', opacity: 0.8, filter: FILTER_MINOR_NON_SERVICE },
        roads_medium_casing: { color: 'rgba(60, 38, 0, 0.82)', opacity: 0.88 },
        roads_medium: { color: '#ffe27a', opacity: 0.9 },
        roads_major_casing: { color: 'rgba(70, 30, 0, 0.85)', opacity: 0.9 },
        roads_major: { color: '#ffb347', opacity: 0.93 },
        roads_highway_casing: { color: 'rgba(80, 18, 10, 0.88)', opacity: 0.93 },
        roads_highway: { color: '#ff7b54', opacity: 0.95 },
    };

    function clone(obj) { return JSON.parse(JSON.stringify(obj)); }

    function buildServiceRoadLayers() {
        return [
            {
                id: 'roads_service_casing',
                type: 'line',
                source: 'protomaps',
                'source-layer': 'roads',
                minzoom: 13.5,
                filter: clone(FILTER_SERVICE),
                layout: { 'line-cap': 'round', 'line-join': 'round' },
                paint: {
                    'line-color': 'rgba(0, 0, 0, 0.65)',
                    'line-width': ['interpolate', ['linear'], ['zoom'], 13.5, 2.4, 14, 2.8, 16, 4.0],
                },
            },
            {
                id: 'roads_service',
                type: 'line',
                source: 'protomaps',
                'source-layer': 'roads',
                minzoom: 13.5,
                filter: clone(FILTER_SERVICE),
                layout: { 'line-cap': 'round', 'line-join': 'round' },
                paint: {
                    'line-color': '#efefef',
                    'line-opacity': 0.78,
                    'line-width': ['interpolate', ['linear'], ['zoom'], 13.5, 1.0, 14, 1.3, 16, 2.4],
                },
            },
        ];
    }

    function pushTrailLayers(target, baseLayer, spec) {
        target.push({
            id: baseLayer.id + '_hybrid_casing',
            type: 'line',
            source: 'protomaps',
            'source-layer': 'roads',
            minzoom: baseLayer.minzoom || 11,
            filter: clone(spec.filter),
            layout: { 'line-cap': 'round', 'line-join': 'round' },
            paint: { 'line-color': spec.casingColor, 'line-width': clone(spec.casingWidth) },
        });
        baseLayer.filter = clone(spec.filter);
        baseLayer.paint = {
            'line-color': spec.color,
            'line-opacity': spec.opacity,
            'line-width': clone(spec.width),
            'line-dasharray': spec.dash.slice(),
        };
        target.push(baseLayer);
    }

    function styleSymbolForSatellite(layer) {
        var paint = Object.assign({}, layer.paint || {});
        var haloWidth = 1.8;
        if (layer.id === 'water_labels') {
            paint['text-color'] = '#b8ecff';
            haloWidth = 1.6;
        } else if (layer.id === 'peaks_labels') {
            paint['text-color'] = '#ffe8a3';
            haloWidth = 2.0;
        } else if (layer.id === 'address_housenumbers') {
            paint['text-color'] = '#f0f0f0';
            haloWidth = 1.5;
        } else if (layer.id === 'places_locality' || layer.id === 'places_country' || layer.id === 'places_region') {
            paint['text-color'] = '#ffffff';
            haloWidth = 2.0;
        } else {
            paint['text-color'] = '#ffffff';
        }
        paint['text-halo-color'] = HALO_DARK;
        paint['text-halo-width'] = haloWidth;
        paint['text-halo-blur'] = 0.4;
        layer.paint = paint;
        return layer;
    }

    function buildHybridStyle(outdoorStyle, pmtilesUrl) {
        var style = {
            version: 8,
            name: 'Esri Hybrid (Satellite + OSM)',
            sources: {
                esri_imagery: {
                    type: 'raster',
                    tiles: [ESRI_TILE_URL],
                    tileSize: 256,
                    maxzoom: 19,
                    attribution: 'Tiles &copy; Esri &mdash; &copy; OpenStreetMap contributors',
                },
            },
            layers: [{ id: 'esri_world_imagery', type: 'raster', source: 'esri_imagery' }],
        };
        if (!pmtilesUrl || !outdoorStyle || !Array.isArray(outdoorStyle.layers)) return style;

        if (outdoorStyle.glyphs) style.glyphs = outdoorStyle.glyphs;
        style.sources.protomaps = { type: 'vector', url: pmtilesUrl, attribution: '&copy; OpenStreetMap contributors' };

        var serviceInserted = false;
        for (var i = 0; i < outdoorStyle.layers.length; i++) {
            var srcLayer = outdoorStyle.layers[i];
            if (!srcLayer || OMIT_LAYERS[srcLayer.id]) continue;
            var lyr = clone(srcLayer);

            if (lyr.id === 'roads_minor_casing' && !serviceInserted) {
                var svc = buildServiceRoadLayers();
                style.layers.push(svc[0], svc[1]);
                serviceInserted = true;
            }
            if (TRAIL_SPECS[lyr.id]) {
                pushTrailLayers(style.layers, lyr, TRAIL_SPECS[lyr.id]);
            } else if (ROAD_COLORS[lyr.id]) {
                var rc = ROAD_COLORS[lyr.id];
                if (rc.filter) lyr.filter = clone(rc.filter);
                lyr.paint = Object.assign({}, lyr.paint || {}, { 'line-color': rc.color, 'line-opacity': rc.opacity });
                style.layers.push(lyr);
            } else if (lyr.id === 'water_rivers') {
                lyr.paint = Object.assign({}, lyr.paint || {}, { 'line-color': '#5ec8ff', 'line-opacity': 0.78 });
                style.layers.push(lyr);
            } else if (lyr.id === 'boundaries_admin' || lyr.id === 'boundaries_country') {
                lyr.paint = Object.assign({}, lyr.paint || {}, { 'line-color': '#e0d4eb', 'line-opacity': 0.72 });
                style.layers.push(lyr);
            } else if (lyr.type === 'symbol') {
                style.layers.push(styleSymbolForSatellite(lyr));
            } else if (lyr.type === 'line') {
                style.layers.push(lyr);
            }
        }
        return style;
    }

    window.OfflineHybridStyle = {
        ESRI_TILE_URL: ESRI_TILE_URL,
        buildHybridStyle: buildHybridStyle,
    };
})();
