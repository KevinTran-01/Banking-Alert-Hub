// Original line icons on a 24px grid. Bank emblems are fictional.
(function () {
  'use strict';
  const lines = {
    grid: '<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/>',
    layers: '<path d="m2 7 10-5 10 5-10 5zM2 12l10 5 10-5M2 17l10 5 10-5"/>',
    stream: '<path d="M4 9v6m4-10v14m4-17v20m4-15v10m4-8v6"/>',
    tune: '<path d="M3 7h4m5 0h9M3 17h9m5 0h4"/><circle cx="9.5" cy="7" r="2.5"/><circle cx="14.5" cy="17" r="2.5"/>',
    help: '<circle cx="12" cy="12" r="9"/><path d="M9 9a3 3 0 1 1 4.5 2.6c-1.4.8-1.5 1.4-1.5 2.4m0 3h.01"/>',
    pause: '<path stroke-width="3.5" d="M8.5 5.5v13m7-13v13"/>',
    play: '<path d="m6 4 13 8-13 8z" fill="currentColor"/>',
    bank: '<path d="m2 9 10-6 10 6H2Zm2 10h16M2 22h20M6 12v4m6-4v4m6-4v4"/>',
    time: '<circle cx="12" cy="12" r="9"/><path d="M12 6.5V12l4 2"/>',
    down: '<path d="m6 9 6 6 6-6"/>',
    right: '<path d="m9 6 6 6-6 6"/>',
    left: '<path d="m15 6-6 6 6 6"/>',
    arrow: '<path d="M4 12h16m-6-6 6 6-6 6"/>',
    zap: '<path d="m13.5 2-10 12h7L10 22l10-12h-7z"/>',
    pulse: '<path d="M2 12h5l3-9 4 18 3-9h5"/>',
    bell: '<path d="M18.5 9a6.5 6.5 0 0 0-13 0c0 4-2.5 6-2.5 8h18c0-2-2.5-4-2.5-8ZM10 20q2 3 4 0"/>',
    critical: '<path d="M8 2h8l6 6v8l-6 6H8l-6-6V8zM12 7v6m0 4h.01"/>',
    high: '<path d="M4 12 12 5l8 7M4 19l8-7 8 7"/>',
    medium: '<path d="M5 9h14M5 15h14"/>',
    search: '<circle cx="10.5" cy="10.5" r="7"/><path d="m16 16 5 5"/>',
    close: '<path d="M6 6l12 12M6 18 18 6"/>',
    check: '<path d="m4 12 5 5L20 6"/>',
    resolved: '<circle cx="12" cy="12" r="9"/><path d="m8 12 3 3 5-6"/>',
    rotate: '<path d="M3 4v6h6M3 10a9 9 0 1 1 2.1 8"/>',
    eye: '<path d="M1.5 12Q12 -4 22.5 12 12 28 1.5 12Z"/><circle cx="12" cy="12" r="3.5"/>',
    info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-9h.01"/>',
    edit: '<path d="M4 15 16 3l5 5L9 20l-6 1zM13 6l5 5"/>',
    filter: '<path d="M3 5h18m-15 7h12m-9 7h6"/>',
    code: '<path d="m7 6-6 6 6 6m10-12 6 6-6 6m-3-15-4 18"/>'
  };
  const marks = {
    meridian: '<path d="M2 19V6l6 5v9zm7 1V9l5-5v11zm6-6V4l7 5v11z"/>',
    apex: '<path d="m12 2 10 19H2zm0 8-4 8h8z" fill-rule="evenodd"/><path d="M11 17h12v4H9z"/>',
    crest: '<path d="M3 4h18v5h-5V8H8v5l4 4 4-4v-2h5v4l-9 8-9-8z"/>',
    atlas: '<path d="M11 1 1 11h6l4-4zm2 0v6l4 4h6zM1 13l10 10v-6l-4-4zm16 0-4 4v6l10-10z"/>',
    harbor: '<path d="M11 2 3 13h8zm2 2v9h8zM2 15h20l-4 5H6z"/>'
  };
  window.icon = (name, size = 18) => '<svg aria-hidden="true" width="' + size + '" height="' + size +
    '" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">' + lines[name] + '</svg>';
  window.bankMark = id => '<span class="mark ' + id + '"><svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" fill="currentColor">' + marks[id] + '</svg></span>';
})();
