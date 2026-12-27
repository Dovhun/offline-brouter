(function () {
    'use strict';

    var SIZE = 36;
    var CX = 18;
    var CY = 18;

    function badge(color, drawGlyph) {
        return function (ctx) {
            ctx.beginPath();
            ctx.arc(CX, CY, 15, 0, Math.PI * 2);
            ctx.fillStyle = color;
            ctx.fill();
            ctx.lineWidth = 2.2;
            ctx.strokeStyle = '#ffffff';
            ctx.stroke();
            ctx.fillStyle = '#ffffff';
            ctx.strokeStyle = '#ffffff';
            ctx.lineCap = 'round';
            ctx.lineJoin = 'round';
            drawGlyph(ctx);
        };
    }

    function textGlyph(label, font) {
        return function (ctx) {
            ctx.font = font || 'bold 14px sans-serif';
            ctx.textAlign = 'center';
            ctx.textBaseline = 'middle';
            ctx.fillText(label, CX, CY + 0.5);
        };
    }

    var ICON_DRAWERS = {
        'poi-peak': badge('#7a3b1e', function (ctx) {
            ctx.beginPath();
            ctx.moveTo(18, 9.5); ctx.lineTo(26.5, 24.5); ctx.lineTo(9.5, 24.5);
            ctx.closePath(); ctx.fill();
        }),
        'poi-hut': badge('#8c4a27', function (ctx) {
            ctx.beginPath();
            ctx.moveTo(18, 9.5); ctx.lineTo(27, 17); ctx.lineTo(24.5, 17);
            ctx.lineTo(24.5, 25); ctx.lineTo(11.5, 25); ctx.lineTo(11.5, 17);
            ctx.lineTo(9, 17); ctx.closePath(); ctx.fill();
        }),
        'poi-spring': badge('#1d74b8', function (ctx) {
            ctx.beginPath();
            ctx.moveTo(18, 9.5);
            ctx.quadraticCurveTo(25, 18.5, 24, 21.5);
            ctx.arc(18, 21.5, 6, 0, Math.PI);
            ctx.quadraticCurveTo(11, 18.5, 18, 9.5);
            ctx.fill();
        }),
        'poi-park': badge('#2e7d32', function (ctx) {
            ctx.beginPath();
            ctx.moveTo(18, 8.5); ctx.lineTo(25.5, 21); ctx.lineTo(10.5, 21);
            ctx.closePath(); ctx.fill();
            ctx.fillRect(16.5, 21, 3, 5.5);
        }),
        'poi-supermarket': badge('#7b2cbf', function (ctx) {
            ctx.lineWidth = 2.1;
            ctx.beginPath();
            ctx.moveTo(9.5, 12); ctx.lineTo(12.5, 12); ctx.lineTo(14.5, 21); ctx.lineTo(24, 21);
            ctx.lineTo(26, 14.5); ctx.lineTo(13.2, 14.5);
            ctx.stroke();
            ctx.beginPath(); ctx.arc(15.5, 24.8, 1.8, 0, Math.PI * 2); ctx.fill();
            ctx.beginPath(); ctx.arc(23, 24.8, 1.8, 0, Math.PI * 2); ctx.fill();
        }),
        'poi-shop': badge('#7b2cbf', function (ctx) {
            ctx.fillRect(11.5, 14.5, 13, 11.5);
            ctx.lineWidth = 2;
            ctx.beginPath(); ctx.arc(18, 14.5, 3.8, Math.PI, 0); ctx.stroke();
        }),
        'poi-cafe': badge('#d96b1f', function (ctx) {
            ctx.fillRect(11.5, 13.5, 10.5, 9.5);
            ctx.lineWidth = 2;
            ctx.beginPath(); ctx.arc(22.2, 17.5, 3, -Math.PI / 2, Math.PI / 2); ctx.stroke();
            ctx.fillRect(10, 24.2, 14, 1.8);
        }),
        'poi-restaurant': badge('#d96b1f', function (ctx) {
            ctx.lineWidth = 2;
            ctx.beginPath();
            ctx.moveTo(14, 10.5); ctx.lineTo(14, 25.5);
            ctx.moveTo(11.5, 10.5); ctx.lineTo(11.5, 16); ctx.lineTo(16.5, 16); ctx.lineTo(16.5, 10.5);
            ctx.moveTo(22.5, 10.5); ctx.lineTo(22.5, 25.5);
            ctx.stroke();
            ctx.fillRect(21.2, 10.5, 3.2, 7.5);
        }),
        'poi-bakery': badge('#d96b1f', function (ctx) {
            ctx.beginPath();
            ctx.ellipse(18, 18.5, 8, 5, 0, 0, Math.PI * 2);
            ctx.fill();
            ctx.strokeStyle = '#d96b1f';
            ctx.lineWidth = 1.6;
            ctx.beginPath();
            ctx.moveTo(14.5, 14.5); ctx.lineTo(16, 22.5);
            ctx.moveTo(21.5, 14.5); ctx.lineTo(20, 22.5);
            ctx.stroke();
        }),
        'poi-pharmacy': badge('#c62828', function (ctx) {
            ctx.fillRect(15.5, 10.5, 5, 15);
            ctx.fillRect(10.5, 15.5, 15, 5);
        }),
        'poi-hospital': badge('#c62828', textGlyph('H', 'bold 16px sans-serif')),
        'poi-transit': badge('#1565c0', function (ctx) {
            ctx.fillRect(12, 11, 12, 12);
            ctx.fillStyle = '#1565c0';
            ctx.fillRect(13.8, 12.8, 8.4, 4.5);
            ctx.fillStyle = '#ffffff';
            ctx.beginPath(); ctx.arc(14.5, 24.8, 1.7, 0, Math.PI * 2); ctx.fill();
            ctx.beginPath(); ctx.arc(21.5, 24.8, 1.7, 0, Math.PI * 2); ctx.fill();
        }),
        'poi-fuel': badge('#455a64', function (ctx) {
            ctx.fillRect(11.5, 11.5, 10, 14);
            ctx.fillStyle = '#455a64';
            ctx.fillRect(13.5, 13.5, 6, 4.5);
            ctx.lineWidth = 2;
            ctx.beginPath(); ctx.moveTo(21.5, 14); ctx.lineTo(24.8, 16); ctx.lineTo(24.8, 22.5); ctx.stroke();
        }),
        'poi-bank': badge('#455a64', textGlyph('$', 'bold 16px sans-serif')),
        'poi-school': badge('#546e7a', function (ctx) {
            ctx.beginPath();
            ctx.moveTo(18, 11); ctx.lineTo(27.5, 16); ctx.lineTo(18, 21); ctx.lineTo(8.5, 16);
            ctx.closePath(); ctx.fill();
            ctx.fillRect(13.5, 20, 9, 4.2);
        }),
        'poi-hotel': badge('#00796b', function (ctx) {
            ctx.fillRect(10, 19, 16, 3.5);
            ctx.fillRect(10, 14.5, 2.2, 10);
            ctx.fillRect(23.8, 18.5, 2.2, 6);
            ctx.beginPath(); ctx.arc(15, 16.5, 2.3, 0, Math.PI * 2); ctx.fill();
            ctx.fillRect(18, 16, 7.5, 2.8);
        }),
        'poi-post': badge('#546e7a', function (ctx) {
            ctx.lineWidth = 2;
            ctx.strokeRect(10.5, 13, 15, 10.5);
            ctx.beginPath(); ctx.moveTo(10.5, 13.5); ctx.lineTo(18, 19); ctx.lineTo(25.5, 13.5); ctx.stroke();
        }),
        'poi-toilet': badge('#546e7a', textGlyph('WC', 'bold 11px sans-serif')),
        'poi-generic': function (ctx) {
            ctx.beginPath();
            ctx.arc(CX, CY, 6.5, 0, Math.PI * 2);
            ctx.fillStyle = '#607d8b';
            ctx.fill();
            ctx.lineWidth = 2;
            ctx.strokeStyle = '#ffffff';
            ctx.stroke();
        },
    };

    var renderedCache = {};

    function renderIcon(id) {
        if (renderedCache[id]) return renderedCache[id];
        var draw = ICON_DRAWERS[id] || ICON_DRAWERS['poi-generic'];
        var canvas = document.createElement('canvas');
        canvas.width = SIZE;
        canvas.height = SIZE;
        var ctx = canvas.getContext('2d');
        if (!ctx) return null;
        draw(ctx);
        var img = ctx.getImageData(0, 0, SIZE, SIZE);
        var data = { width: SIZE, height: SIZE, data: new Uint8Array(img.data.buffer) };
        renderedCache[id] = data;
        return data;
    }

    function registerAll(glMap) {
        if (!glMap || typeof glMap.addImage !== 'function') return;
        Object.keys(ICON_DRAWERS).forEach(function (id) {
            if (!glMap.hasImage(id)) {
                var img = renderIcon(id);
                if (img) glMap.addImage(id, img, { pixelRatio: 2 });
            }
        });
    }

    window.OfflinePoiIcons = {
        attachToMap: function (glMap) {
            if (!glMap || typeof glMap.on !== 'function') return;
            if (typeof glMap.isStyleLoaded === 'function' && glMap.isStyleLoaded()) {
                registerAll(glMap);
            }
            glMap.on('style.load', function () { registerAll(glMap); });
            glMap.on('styleimagemissing', function (ev) {
                var id = ev && ev.id;
                if (!id || glMap.hasImage(id)) return;
                var img = renderIcon(id);
                if (img) glMap.addImage(id, img, { pixelRatio: 2 });
            });
        },
    };
})();
