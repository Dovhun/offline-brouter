(function () {
    'use strict';

    var DICT = {
        en: {
            route_not_built: 'Route not calculated',
            route_not_built_straight: 'Route not calculated · straight line {km} km',
            missing_tile_ukraine: 'Missing offline routing data ({tiles} — {names}).',
            missing_tile_foreign: 'Routing segment {tiles} is not downloaded.',
            missing_tile_more: ' (+{count} more)',
            missing_tile_and_more: ' et al.',
            missing_tile_offline: ' No internet connection to download.',
            btn_dl_rd5_one: 'Download .rd5 ({tile})',
            btn_dl_rd5_many: 'Download .rd5 ({count} files)',
            btn_dl_rd5_generic: 'Download .rd5',
            btn_dl_rd5_offline: 'Download .rd5 (offline)',
            btn_full_region: 'Full region',
            btn_advanced: 'Advanced',
            btn_cancel: 'Cancel',
            btn_close: 'Close',
            rd5_downloading_one: 'Downloading {tile}.rd5',
            rd5_downloading_many: 'Downloading {count} .rd5 segments',
            rd5_downloading_generic: 'Downloading .rd5…',
            rd5_connecting: 'Connecting to brouter.de…',
            rd5_cancelled: 'Download cancelled.',
            rd5_failed: 'Failed to download .rd5 segment.',
            rd5_offline_error: 'No internet connection.',
            rd5_unavailable: '.rd5 download is unavailable.',
            nav_gps_aria: 'GPS & Compass mode',
            nav_gps_off: 'GPS: Off',
            nav_gps_follow: 'GPS: Follow (North-Up)',
            nav_gps_heading: 'GPS: Heading-Up',
            nav_off_track: 'OFF TRACK ({m} m)',
            unit_km: 'km',
            unit_m: 'm',
            export_default_route: 'Route {dist}km',
            export_default_course: 'Course',
            export_error_prefix: 'Export error: ',
            navbar_export: 'Export',
            navbar_export_title: 'Export route',
            navbar_import: 'Import',
            navbar_import_title: 'Import route or track',
            navbar_import_tracks: 'Tracks',
            navbar_import_track_as_route: 'Track as Route',
            navbar_import_nogos: 'No-go areas',
            lang_btn_label: 'EN',
            lang_btn_title: 'Change language',
        },
        uk: {
            route_not_built: 'Маршрут не побудовано',
            route_not_built_straight: 'Маршрут не побудовано · пряма {km} км',
            missing_tile_ukraine: 'Немає офлайн-даних маршрутизації ({tiles} — {names}).',
            missing_tile_foreign: 'Сегмент маршрутизації {tiles} не завантажено.',
            missing_tile_more: ' (+ ще {count})',
            missing_tile_and_more: ' та ін.',
            missing_tile_offline: ' Немає інтернету для завантаження.',
            btn_dl_rd5_one: 'Завантажити .rd5 ({tile})',
            btn_dl_rd5_many: 'Завантажити .rd5 ({count} шт.)',
            btn_dl_rd5_generic: 'Завантажити .rd5',
            btn_dl_rd5_offline: 'Завантажити .rd5 (офлайн)',
            btn_full_region: 'Вся область',
            btn_advanced: 'Розширені',
            btn_cancel: 'Скасувати',
            btn_close: 'Закрити',
            rd5_downloading_one: 'Завантаження {tile}.rd5',
            rd5_downloading_many: 'Завантаження {count} сегментів .rd5',
            rd5_downloading_generic: 'Завантаження .rd5…',
            rd5_connecting: 'Підключення до brouter.de…',
            rd5_cancelled: 'Завантаження скасовано.',
            rd5_failed: 'Помилка завантаження .rd5.',
            rd5_offline_error: 'Немає підключення до інтернету.',
            rd5_unavailable: 'Функція завантаження .rd5 недоступна.',
            nav_gps_aria: 'Режим GPS і компаса',
            nav_gps_off: 'GPS: вимк.',
            nav_gps_follow: 'GPS: стеження (Північ зверху)',
            nav_gps_heading: 'GPS: за напрямком руху',
            nav_off_track: 'ЗІЙШЛИ З ТРЕКУ ({m} м)',
            unit_km: 'км',
            unit_m: 'м',
            export_default_route: 'Маршрут {dist}км',
            export_default_course: 'Курс',
            export_error_prefix: 'Помилка експорту: ',
            navbar_export: 'Експорт',
            navbar_export_title: 'Експорт маршруту',
            navbar_import: 'Імпорт',
            navbar_import_title: 'Імпорт маршруту або треку',
            navbar_import_tracks: 'Треки',
            navbar_import_track_as_route: 'Трек як маршрут',
            navbar_import_nogos: 'Заборонені зони',
            lang_btn_label: 'УК',
            lang_btn_title: 'Змінити мову',
        },
    };

    var forcedLang = null;
    var listeners = [];
    var applyingNavbar = false;
    var navbarObserver = null;

    function normalizeLang(raw) {
        var s = String(raw || '').trim().toLowerCase();
        return (s === 'uk' || s.indexOf('uk-') === 0 || s.indexOf('uk_') === 0) ? 'uk' : 'en';
    }

    function getLang() {
        if (forcedLang) return forcedLang;
        try {
            if (window.AndroidBridge && typeof AndroidBridge.getAppLanguage === 'function') {
                return normalizeLang(AndroidBridge.getAppLanguage());
            }
        } catch (_e) {}
        return normalizeLang(typeof navigator !== 'undefined' ? navigator.language : 'en');
    }

    function t(key, vars) {
        var lang = getLang();
        var table = DICT[lang] || DICT.en;
        var raw = Object.prototype.hasOwnProperty.call(table, key) ? table[key] : DICT.en[key];
        if (raw == null) return String(key);
        if (!vars) return raw;
        return String(raw).replace(/\{(\w+)\}/g, function (m, k) {
            return Object.prototype.hasOwnProperty.call(vars, k) ? String(vars[k]) : m;
        });
    }

    function formatNumber(num, decimals) {
        var str = Number(num).toFixed(decimals);
        return getLang() === 'uk' ? str.replace('.', ',') : str;
    }

    function setButtonLabelOnly(anchor, newText) {
        if (!anchor) return;
        var children = anchor.children || [];
        for (var i = 0; i < children.length; i++) {
            var child = children[i];
            var cls = String(child.className || '');
            if (cls.indexOf('fa') === -1 && String(child.tagName || '').toUpperCase() === 'SPAN') {
                if (child.textContent !== newText) child.textContent = newText;
                return;
            }
        }
        var nodes = anchor.childNodes || [];
        for (var j = 0; j < nodes.length; j++) {
            if (nodes[j].nodeType === 3 && String(nodes[j].nodeValue || '').trim()) {
                if (nodes[j].nodeValue !== newText) nodes[j].nodeValue = newText;
                return;
            }
        }
    }

    function syncNavbarLabels() {
        if (applyingNavbar || typeof document === 'undefined' || !document.getElementById) return;
        applyingNavbar = true;
        try {
            var exp = document.getElementById('exportButton');
            if (exp) {
                setButtonLabelOnly(exp, t('navbar_export'));
                var expTitle = t('navbar_export_title');
                if (exp.title !== expTitle) exp.title = expTitle;
            }
            var imp = document.getElementById('navbarLoadDropdown');
            if (imp) {
                setButtonLabelOnly(imp, t('navbar_import'));
                var impTitle = t('navbar_import_title');
                if (imp.title !== impTitle) imp.title = impTitle;
            }
            var tracks = document.getElementById('navbarLoadTracks');
            if (tracks && tracks.textContent !== t('navbar_import_tracks')) tracks.textContent = t('navbar_import_tracks');
            var asRoute = document.getElementById('navbarLoadEditTracks');
            if (asRoute && asRoute.textContent !== t('navbar_import_track_as_route')) asRoute.textContent = t('navbar_import_track_as_route');
            var nogos = document.querySelector ? document.querySelector('[data-i18n="navbar.load.nogos"]') : null;
            if (nogos && nogos.textContent !== t('navbar_import_nogos')) nogos.textContent = t('navbar_import_nogos');
        } finally {
            if (navbarObserver && typeof navbarObserver.takeRecords === 'function') navbarObserver.takeRecords();
            applyingNavbar = false;
        }
    }

    function attachNavbarObserver() {
        if (navbarObserver || typeof MutationObserver !== 'function' || typeof document === 'undefined') return;
        var nav = document.getElementById('collapsingNavbar');
        if (!nav) return;
        navbarObserver = new MutationObserver(function () { if (!applyingNavbar) syncNavbarLabels(); });
        navbarObserver.observe(nav, { childList: true, characterData: true, subtree: true });
    }

    function syncLangButton() {
        var btn = (typeof document !== 'undefined' && document.getElementById) ? document.getElementById('appLangBtn') : null;
        if (btn) {
            btn.textContent = t('lang_btn_label');
            btn.title = t('lang_btn_title');
            btn.setAttribute('aria-label', t('lang_btn_title'));
            if (!btn._langBound) {
                btn._langBound = true;
                btn.addEventListener('click', function (ev) {
                    ev.preventDefault();
                    ev.stopPropagation();
                    try {
                        if (window.AndroidBridge && typeof AndroidBridge.openLanguagePicker === 'function') {
                            AndroidBridge.openLanguagePicker();
                        }
                    } catch (_e) {}
                });
            }
        }
        syncNavbarLabels();
        attachNavbarObserver();
    }

    function notify() {
        syncLangButton();
        var lang = getLang();
        for (var i = 0; i < listeners.length; i++) {
            try { listeners[i](lang); } catch (_e) {}
        }
    }

    syncLangButton();
    if (typeof document !== 'undefined' && document.readyState === 'loading' && document.addEventListener) {
        document.addEventListener('DOMContentLoaded', syncLangButton);
    }
    if (window.i18next && typeof i18next.on === 'function') {
        i18next.on('initialized', syncNavbarLabels);
        i18next.on('languageChanged', syncNavbarLabels);
    }

    window.AppI18n = {
        getLang: getLang,
        setLang: function (lang) { forcedLang = lang ? normalizeLang(lang) : null; notify(); },
        refresh: function () { forcedLang = null; notify(); },
        t: t,
        formatNumber: formatNumber,
        syncLangButton: syncLangButton,
        syncNavbarLabels: syncNavbarLabels,
        onChange: function (cb) { if (typeof cb === 'function') listeners.push(cb); },
    };
})();
