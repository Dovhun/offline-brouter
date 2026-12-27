(function () {
    'use strict';

    var routeEditGen = 0;
    var activeXhrs = [];

    function abortedError() {
        return (window.L && L.BRouter && L.BRouter.ABORTED_ERROR) || 'aborted';
    }

    function abortInFlightRoutes() {
        routeEditGen++;
        var pending = activeXhrs.slice();
        activeXhrs.length = 0;
        for (var i = 0; i < pending.length; i++) {
            try { pending[i].abort(); } catch (_e) {}
        }
    }

    function isLiveWaypointPair(routing, wp1, wp2) {
        if (!routing || !routing._waypoints || !wp1 || !wp2) return false;
        if (typeof routing._waypoints.hasLayer === 'function') {
            if (!routing._waypoints.hasLayer(wp1) || !routing._waypoints.hasLayer(wp2)) return false;
        }
        return !!(wp1._routing && wp1._routing.nextMarker === wp2 && wp2._routing && wp2._routing.prevMarker === wp1);
    }

    function reconcileSegments(routing) {
        if (!routing || !routing._waypoints || !routing._segments) return;
        var wpCount = 0;
        var liveLines = [];
        var liveCasings = [];
        var cur = routing._waypoints._first;
        var guard = 0;
        while (cur && guard++ < 5000) {
            wpCount++;
            if (cur._routing && cur._routing.nextLine) {
                liveLines.push(cur._routing.nextLine);
                if (cur._routing.nextLine._casing) liveCasings.push(cur._routing.nextLine._casing);
            }
            cur = cur._routing ? cur._routing.nextMarker : null;
        }

        if (wpCount < 2) {
            if (routing._segments.clearLayers) routing._segments.clearLayers();
            if (routing._segmentsCasing && routing._segmentsCasing.clearLayers) routing._segmentsCasing.clearLayers();
            if (routing._loadingTrailerGroup && routing._loadingTrailerGroup.clearLayers) routing._loadingTrailerGroup.clearLayers();
            if (typeof routing._removeDistanceMarkers === 'function') routing._removeDistanceMarkers();
            try {
                if (window.AndroidBridge && typeof AndroidBridge.clearCachedRoute === 'function') {
                    AndroidBridge.clearCachedRoute();
                }
            } catch (_e) {}
            return;
        }

        var staleSegs = [];
        if (typeof routing._segments.eachLayer === 'function') {
            routing._segments.eachLayer(function (lyr) {
                if (liveLines.indexOf(lyr) === -1) staleSegs.push(lyr);
            });
        }
        for (var i = 0; i < staleSegs.length; i++) {
            routing._segments.removeLayer(staleSegs[i]);
            if (staleSegs[i]._casing && routing._segmentsCasing) {
                routing._segmentsCasing.removeLayer(staleSegs[i]._casing);
            }
        }
        if (routing._segmentsCasing && typeof routing._segmentsCasing.eachLayer === 'function') {
            var staleCasings = [];
            routing._segmentsCasing.eachLayer(function (c) {
                if (liveCasings.indexOf(c) === -1) staleCasings.push(c);
            });
            for (var j = 0; j < staleCasings.length; j++) {
                routing._segmentsCasing.removeLayer(staleCasings[j]);
            }
        }
    }

    // Track and abort superseded /brouter XHRs (and skip stale queued segments) without stalling async.queue
    if (window.L && L.BRouter && L.BRouter.prototype) {
        if (typeof L.BRouter.prototype.getRouteSegment === 'function') {
            L.BRouter.prototype.getRouteSegment = function (latLng1, latLng2, cb) {
                var seg = [latLng1, latLng2];
                seg._gen = routeEditGen;
                this.queue.push({ segment: seg }, cb);
            };
        }
        if (typeof L.BRouter.prototype.getRoute === 'function') {
            L.BRouter.prototype.getRoute = function (latLngs, cb) {
                var self = this;
                var reqGen = (latLngs && typeof latLngs._gen === 'number') ? latLngs._gen : routeEditGen;
                if (reqGen !== routeEditGen) { cb(abortedError()); return; }
                var url = this.getUrl(latLngs, null, null, null, 'geojson');
                if (!url) { cb(new Error('Cannot get route')); return; }
                var xhr = new XMLHttpRequest();
                var settled = false;
                function finish(err, layer) {
                    if (settled) return;
                    settled = true;
                    var idx = activeXhrs.indexOf(xhr);
                    if (idx !== -1) activeXhrs.splice(idx, 1);
                    cb(err, layer);
                }
                activeXhrs.push(xhr);
                xhr.open('GET', url, true);
                xhr.onload = function () {
                    if (reqGen !== routeEditGen) { finish(abortedError()); return; }
                    self._handleRouteResponse(xhr, finish);
                };
                xhr.onerror = function () {
                    if (reqGen !== routeEditGen) { finish(abortedError()); return; }
                    finish(window.BR && BR.Util ? BR.Util.getError(xhr) : new Error('Route request failed'));
                };
                xhr.onabort = function () { finish(abortedError()); };
                xhr.send();
            };
        }
    }

    // Guard L.Routing._updateLayer & _routeSegment against stale/aborted async responses
    if (window.L && L.Routing && L.Routing.prototype) {
        var origUpdateLayer = L.Routing.prototype._updateLayer;
        if (typeof origUpdateLayer === 'function') {
            L.Routing.prototype._updateLayer = function (wp1, wp2, layer) {
                if (!isLiveWaypointPair(this, wp1, wp2)) {
                    if (layer && this._segments && this._segments.hasLayer && this._segments.hasLayer(layer)) {
                        this._segments.removeLayer(layer);
                    }
                    reconcileSegments(this);
                    return;
                }
                origUpdateLayer.call(this, wp1, wp2, layer);
            };
        }

        var origRouteSegment = L.Routing.prototype._routeSegment;
        if (typeof origRouteSegment === 'function') {
            L.Routing.prototype._routeSegment = function (wp1, wp2, cb) {
                var self = this;
                if (wp1 === null || wp2 === null) return cb(null, true);
                if (wp1._routing && wp1._routing.beeline) return cb();
                var myGen = routeEditGen;
                this._router(wp1.getLatLng(), wp2.getLatLng(), function (err, layer) {
                    if (myGen !== routeEditGen || err === abortedError() || !isLiveWaypointPair(self, wp1, wp2)) {
                        reconcileSegments(self);
                        return cb(abortedError(), null);
                    }
                    if (typeof layer === 'undefined') {
                        layer = new L.Polyline([wp1.getLatLng(), wp2.getLatLng()], self.options.styles.nodata);
                    } else if (layer && typeof layer.setStyle === 'function') {
                        layer.setStyle(self.options.styles.track);
                    }
                    self._updateLayer(wp1, wp2, layer);
                    return cb(err, layer);
                });
            };
        }

        var origRemoveWaypoint = L.Routing.prototype.removeWaypoint;
        if (typeof origRemoveWaypoint === 'function') {
            L.Routing.prototype.removeWaypoint = function (wp, cb) {
                abortInFlightRoutes();
                var self = this;
                var res = origRemoveWaypoint.call(this, wp, function (err, marker) {
                    reconcileSegments(self);
                    if (typeof cb === 'function') cb(err, marker);
                });
                reconcileSegments(this);
                return res;
            };
        }
    }

    if (window.BR && BR.Routing && BR.Routing.prototype) {
        var origClear = BR.Routing.prototype.clear;
        if (typeof origClear === 'function') {
            BR.Routing.prototype.clear = function () {
                abortInFlightRoutes();
                if (this._loadingTrailerGroup && this._loadingTrailerGroup.clearLayers) {
                    this._loadingTrailerGroup.clearLayers();
                }
                var res = origClear.apply(this, arguments);
                reconcileSegments(this);
                return res;
            };
        }

        var origOnAdd = BR.Routing.prototype.onAdd;
        if (typeof origOnAdd === 'function') {
            BR.Routing.prototype.onAdd = function () {
                var res = origOnAdd.apply(this, arguments);
                var self = this;
                this.on('routing:routeWaypointEnd routing:rerouteAllSegmentsEnd routing:setWaypointsEnd', function () {
                    reconcileSegments(self);
                });
                return res;
            };
        }
    }

    window.OfflineRouteGuard = {
        abortInFlightRoutes: abortInFlightRoutes,
        reconcileSegments: reconcileSegments,
        isLiveWaypointPair: isLiveWaypointPair,
        getGeneration: function () { return routeEditGen; },
    };
})();
