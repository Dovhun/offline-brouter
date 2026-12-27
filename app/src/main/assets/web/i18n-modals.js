(function () {
    'use strict';

    var MODAL_TEXT = {
        en: {
            '#loadedittrack .modal-title': 'Load Track as Route',
            '#loadedittrack label[data-i18n="trackasroute.file"]': 'Trackfile',
            '#loadedittrack label[data-i18n="trackasroute.tracklayer"]': 'Track Layer',
            '#loadedittrack label[data-i18n="trackasroute.explaintracklayer"]': '(show Track as separate Layer)',
            '#loadedittrack label[data-i18n="trackasroute.showpois"]': "POI's",
            '#loadedittrack label[data-i18n="trackasroute.explainpoi"]': "(show waypoints as POI's)",
            '#bt_manual_collapse': 'Tuning',
            '#loadedittrack label[for="simplify_tolerance"]': 'Fuzziness',
            '#msg_busy': 'Please wait!',
            '#loadedittrack .modal-footer button[data-dismiss="modal"]': 'Close',
            '#submitLoadEditTrack': 'Load Track as Route',
            '#loadNogos .modal-title': 'Load no-go areas',
            '#loadNogos legend[data-i18n="loadNogos.source"]': 'Source',
            '#loadNogos label[for="nogoURL"]': 'URL',
            '#loadNogos p[data-i18n="modal.or"]': 'or',
            '#loadNogos label[data-i18n="loadNogos.file"]': 'File (.geojson)',
            '#loadNogos legend[data-i18n="loadNogos.defaultProperties"]': 'Default properties',
            '#loadNogos label[for="nogoWeight"]': 'No-go weight (-1 means impassable):',
            '#loadNogos label[for="nogoRadius"]': 'No-go radius for points (in meters):',
            '#loadNogos label[for="nogoBuffer"]': 'Buffer no-go areas (in meters):',
            '#loadNogos .modal-footer button[data-dismiss="modal"]': 'Close',
            '#submitNogos': 'Load',
        },
        uk: {
            '#loadedittrack .modal-title': 'Завантажити трек як маршрут',
            '#loadedittrack label[data-i18n="trackasroute.file"]': 'Файл треку',
            '#loadedittrack label[data-i18n="trackasroute.tracklayer"]': 'Шар треку',
            '#loadedittrack label[data-i18n="trackasroute.explaintracklayer"]': '(показувати трек окремим шаром)',
            '#loadedittrack label[data-i18n="trackasroute.showpois"]': 'Точки інтересу (POI)',
            '#loadedittrack label[data-i18n="trackasroute.explainpoi"]': '(показувати шляхові точки як POI)',
            '#bt_manual_collapse': 'Тонке налаштування',
            '#loadedittrack label[for="simplify_tolerance"]': 'Допуск спрощення',
            '#msg_busy': 'Зачекайте!',
            '#loadedittrack .modal-footer button[data-dismiss="modal"]': 'Закрити',
            '#submitLoadEditTrack': 'Завантажити як маршрут',
            '#loadNogos .modal-title': 'Завантажити заборонені зони',
            '#loadNogos legend[data-i18n="loadNogos.source"]': 'Джерело',
            '#loadNogos label[for="nogoURL"]': 'URL',
            '#loadNogos p[data-i18n="modal.or"]': 'або',
            '#loadNogos label[data-i18n="loadNogos.file"]': 'Файл (.geojson)',
            '#loadNogos legend[data-i18n="loadNogos.defaultProperties"]': 'Параметри за замовчуванням',
            '#loadNogos label[for="nogoWeight"]': 'Вага заборони (-1 — непрохідна):',
            '#loadNogos label[for="nogoRadius"]': 'Радіус для точок (у метрах):',
            '#loadNogos label[for="nogoBuffer"]': 'Буфер заборонених зон (у метрах):',
            '#loadNogos .modal-footer button[data-dismiss="modal"]': 'Закрити',
            '#submitNogos': 'Завантажити',
        },
    };

    var NOGO_ERRORS_UK = {
        'Missing file or URL.': 'Не вказано файл або URL.',
        'Missing default nogo weight.': 'Не вказано вагу забороненої зони.',
        'Invalid default nogo radius.': 'Некоректний радіус для точок.',
        'Invalid nogo buffering radius.': 'Некоректний буфер заборонених зон.',
        'No valid area found in provided input.': 'У вхідних даних не знайдено коректних зон.',
        'Unexpected error when loading this file.': 'Непередбачена помилка під час завантаження файлу.',
        'Too many nogo areas in this file! Please simplify the geometry and/or reduce the number of zones.':
            'Забагато заборонених зон у файлі! Спростіть геометрію або зменште кількість зон.',
    };

    var BROWSE_LABEL = { en: 'Browse', uk: 'Огляд' };
    var CLOSE_ARIA = { en: 'Close', uk: 'Закрити' };

    var applyingModals = false;
    var modalObservers = [];
    var bodyObserver = null;
    var lastModalOpen = null;

    function getLang() {
        return (window.AppI18n && typeof window.AppI18n.getLang === 'function')
            ? window.AppI18n.getLang()
            : 'en';
    }

    function setAttrIfChanged(el, attr, val) {
        if (el && typeof el.getAttribute === 'function' && el.getAttribute(attr) !== val) {
            el.setAttribute(attr, val);
        }
    }

    function localizeNogoError(lang) {
        if (lang !== 'uk' || typeof document === 'undefined' || !document.getElementById) return;
        var el = document.getElementById('nogoError');
        if (!el) return;
        var raw = String(el.textContent || '').trim();
        if (!raw) return;
        if (Object.prototype.hasOwnProperty.call(NOGO_ERRORS_UK, raw)) {
            el.textContent = NOGO_ERRORS_UK[raw];
        } else if (raw.indexOf('Could not load file:') === 0) {
            el.textContent = 'Не вдалося завантажити файл:' + raw.slice('Could not load file:'.length);
        }
    }

    function syncModals() {
        if (applyingModals || typeof document === 'undefined' || !document.querySelector) return;
        applyingModals = true;
        try {
            var lang = getLang();
            var table = MODAL_TEXT[lang] || MODAL_TEXT.en;
            var selectors = Object.keys(table);
            for (var i = 0; i < selectors.length; i++) {
                var el = document.querySelector(selectors[i]);
                if (el && el.textContent !== table[selectors[i]]) {
                    el.textContent = table[selectors[i]];
                }
            }
            var browse = BROWSE_LABEL[lang] || BROWSE_LABEL.en;
            var fileLabels = document.querySelectorAll
                ? document.querySelectorAll('#loadedittrack .custom-file-label, #loadNogos .custom-file-label')
                : [];
            for (var j = 0; j < fileLabels.length; j++) {
                setAttrIfChanged(fileLabels[j], 'data-browse', browse);
            }
            var closeAria = CLOSE_ARIA[lang] || CLOSE_ARIA.en;
            var closeBtns = document.querySelectorAll
                ? document.querySelectorAll('#loadedittrack button.close, #loadNogos button.close')
                : [];
            for (var k = 0; k < closeBtns.length; k++) {
                setAttrIfChanged(closeBtns[k], 'aria-label', closeAria);
            }
            localizeNogoError(lang);
        } finally {
            for (var m = 0; m < modalObservers.length; m++) {
                if (typeof modalObservers[m].takeRecords === 'function') modalObservers[m].takeRecords();
            }
            applyingModals = false;
        }
    }

    function notifyNativeModalState(forceOpen) {
        var open = typeof forceOpen === 'boolean'
            ? forceOpen
            : !!(typeof document !== 'undefined' && document.body && document.body.classList &&
                document.body.classList.contains('modal-open'));
        if (open === lastModalOpen) return;
        lastModalOpen = open;
        try {
            if (window.AndroidBridge && typeof window.AndroidBridge.setWebModalOpen === 'function') {
                window.AndroidBridge.setWebModalOpen(open);
            }
        } catch (_e) {}
    }

    function attachObservers() {
        if (typeof MutationObserver !== 'function' || typeof document === 'undefined') return;
        if (modalObservers.length === 0 && document.getElementById) {
            var ids = ['loadedittrack', 'loadNogos'];
            for (var i = 0; i < ids.length; i++) {
                var node = document.getElementById(ids[i]);
                if (!node) continue;
                var obs = new MutationObserver(function () { if (!applyingModals) syncModals(); });
                obs.observe(node, {
                    childList: true,
                    characterData: true,
                    subtree: true,
                    attributes: true,
                    attributeFilter: ['data-browse'],
                });
                modalObservers.push(obs);
            }
        }
        if (!bodyObserver && document.body) {
            bodyObserver = new MutationObserver(function () { notifyNativeModalState(); });
            bodyObserver.observe(document.body, { attributes: true, attributeFilter: ['class'] });
        }
    }

    function bindBootstrapEvents() {
        if (!window.$ || typeof window.$ !== 'function' || typeof document === 'undefined') return;
        var $doc = window.$(document);
        if (!$doc || typeof $doc.on !== 'function' || document._offlineModalEventsBound) return;
        document._offlineModalEventsBound = true;
        $doc.on('show.bs.modal shown.bs.modal', '.modal', function () {
            syncModals();
            notifyNativeModalState(true);
        });
        $doc.on('hidden.bs.modal', '.modal', function () {
            var stillOpen = !!(document.querySelector && document.querySelector('.modal.show'));
            notifyNativeModalState(stillOpen);
        });
    }

    function closeActiveWebModal() {
        if (typeof document === 'undefined' || !document.querySelector) return false;
        var openModal = document.querySelector('.modal.show');
        if (!openModal) return false;
        if (window.$ && typeof window.$ === 'function') {
            var $open = window.$('.modal.show');
            if ($open && typeof $open.modal === 'function') {
                $open.modal('hide');
                return true;
            }
        }
        var dismiss = openModal.querySelector
            ? (openModal.querySelector('[data-dismiss="modal"]') || openModal.querySelector('.close'))
            : null;
        if (dismiss && typeof dismiss.click === 'function') {
            dismiss.click();
            return true;
        }
        return false;
    }

    function init() {
        syncModals();
        attachObservers();
        bindBootstrapEvents();
        notifyNativeModalState();
    }

    init();
    if (typeof document !== 'undefined' && document.readyState === 'loading' && document.addEventListener) {
        document.addEventListener('DOMContentLoaded', init);
    }
    if (window.AppI18n && typeof window.AppI18n.onChange === 'function') {
        window.AppI18n.onChange(syncModals);
    }
    if (window.i18next && typeof window.i18next.on === 'function') {
        window.i18next.on('initialized', syncModals);
        window.i18next.on('languageChanged', syncModals);
    }

    window.closeActiveWebModal = closeActiveWebModal;
    window.AppI18nModals = {
        sync: syncModals,
        syncModalState: notifyNativeModalState,
        closeActiveWebModal: closeActiveWebModal,
    };
})();
