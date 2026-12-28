(function () {
    'use strict';

    var LOCALE_RE = /(?:^|\/)dist\/locales\/[^/?#]+\.json(?:$|[?#])/;
    var XHR = typeof window !== 'undefined' ? window.XMLHttpRequest : undefined;
    var released = false;
    var patched = false;
    var pending = [];
    var origOpen = null;
    var origSend = null;

    function isLocaleUrl(url) {
        return LOCALE_RE.test(String(url || ''));
    }

    function release() {
        if (released) return;
        released = true;
        if (patched && XHR && XHR.prototype) {
            XHR.prototype.open = origOpen;
            XHR.prototype.send = origSend;
            patched = false;
        }
        var queue = pending.splice(0, pending.length);
        for (var i = 0; i < queue.length; i++) {
            try {
                queue[i]();
            } catch (err) {
                if (typeof console !== 'undefined' && console.error) {
                    console.error('[InitGate] deferred locale callback failed:', err);
                }
            }
        }
    }

    function install() {
        if (patched || released || !XHR || !XHR.prototype) return;
        origOpen = XHR.prototype.open;
        origSend = XHR.prototype.send;
        patched = true;

        XHR.prototype.open = function (method, url, async) {
            var isAsync = arguments.length < 3 || async !== false;
            this._offlineGateLocale = !released && isAsync && isLocaleUrl(url);
            return origOpen.apply(this, arguments);
        };

        XHR.prototype.send = function () {
            if (!released && this._offlineGateLocale && typeof this.onreadystatechange === 'function') {
                var xhr = this;
                var origHandler = this.onreadystatechange;
                var delivered = false;
                this.onreadystatechange = function () {
                    var args = arguments;
                    if (xhr.readyState === 4) {
                        if (delivered) return;
                        delivered = true;
                        if (!released) {
                            pending.push(function () { origHandler.apply(xhr, args); });
                            return;
                        }
                    }
                    return origHandler.apply(xhr, args);
                };
            }
            return origSend.apply(this, arguments);
        };
    }

    install();
    if (typeof document !== 'undefined' && document.readyState === 'loading' && document.addEventListener) {
        document.addEventListener('DOMContentLoaded', release, { once: true });
    }

    window.OfflineInitGate = {
        release: release,
        isReleased: function () { return released; },
        pendingCount: function () { return pending.length; },
    };
})();
