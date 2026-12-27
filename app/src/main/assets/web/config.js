(function () {
    var origin = 'http://127.0.0.1:17777';

    BR.conf = {};
    BR.conf.transit = false;
    BR.conf.host = origin;
    BR.conf.profilesUrl = origin + '/brouter/profiles2/';
    BR.conf.privacyPolicyUrl = '#';

    // Default initial map viewport (Central Europe / Carpathians)
    BR.conf.initialMapLocation = [48.9226, 24.7111];
    BR.conf.initialMapZoom = 9;

    // Default bundled upstream profiles from abrensch/brouter v1.7.11;
    // augmented synchronously with any user-imported .brf profiles from AndroidBridge.
    var defaultProfiles = [
        'trekking',
        'fastbike',
        'fastbike-verylowtraffic',
        'gravel',
        'mtb',
        'hiking-mountain',
        'shortest',
        'car-vario',
    ];
    try {
        if (window.AndroidBridge && typeof window.AndroidBridge.getProfilesJson === 'function') {
            var loaded = JSON.parse(window.AndroidBridge.getProfilesJson());
            if (Array.isArray(loaded) && loaded.length > 0) {
                defaultProfiles = loaded;
            }
        }
    } catch (_e) {
        // fallback to bundled list
    }
    BR.conf.profiles = defaultProfiles;

    BR.conf.profilesRename = {
        'hiking-beta': 'hiking-mountain',
    };

    // Keep upstream online layers available in picker while offline layers take priority
    BR.conf.clearBaseLayers = false;
    BR.conf.baseLayers = {};
    BR.conf.defaultBaseLayerIndex = 0;

    BR.conf.defaultOpacity = 0.72;
    BR.conf.minOpacity = 0.3;

    BR.conf.routingStyles = {
        trailer: {
            weight: 5,
            dashArray: [10, 10],
            opacity: 0.6,
            color: 'magenta',
        },
        track: {
            weight: 5,
            color: 'magenta',
            opacity: BR.conf.defaultOpacity,
        },
        trackCasing: {
            weight: 8,
            color: 'white',
            opacity: 0.8,
        },
        nodata: {
            color: 'darkred',
        },
    };

    BR.conf.markerColors = {
        poi: '#cf5300',
        start: '#16a34a',
        via: '#2563eb',
        stop: '#dc2626',
    };

    // Avoid firing online OSM requests when an offline PMTiles base map is installed
    var hasOfflineBase = false;
    try {
        if (window.AndroidBridge && typeof window.AndroidBridge.getLayerStatusJson === 'function') {
            hasOfflineBase = !!JSON.parse(window.AndroidBridge.getLayerStatusJson()).base;
        }
    } catch (_e2) {}

    BR.conf.layer = {
        defaultBaseLayers: (hasOfflineBase || !navigator.onLine) ? [] : ['OpenStreetMap'],
        defaultOverlays: [],
    };
})();
