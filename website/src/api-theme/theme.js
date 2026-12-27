// Replaces Scaladoc's scripts/theme.js in build/api (scripts/theme-api.mjs copies it there). Scaladoc loads that file
// early in <head>, so the colour mode is applied before the first paint, as Scaladoc's own version did.
(function () {
  // Colour mode, shared with the rest of the site: Docusaurus keeps it in localStorage "theme" ("light" or "dark").
  // docusaurus.config.js leaves colorMode at its defaults (light, not following the OS), so the docs toggle switches
  // between light and dark, and a page with nothing stored is light. The API pages do the same.
  var KEY = 'theme';
  var LABELS = { light: 'light mode', dark: 'dark mode' };

  function readMode() {
    try {
      return localStorage.getItem(KEY) === 'dark' ? 'dark' : 'light';
    } catch (e) {
      return 'light';
    }
  }

  function writeMode(mode) {
    try {
      localStorage.setItem(KEY, mode);
    } catch (e) {}
  }

  var mode = readMode();

  function apply() {
    var dark = mode === 'dark';
    var root = document.documentElement;
    // Scaladoc's stylesheets switch on the theme-dark class; data-theme mirrors what Docusaurus sets.
    root.classList.toggle('theme-dark', dark);
    root.setAttribute('data-theme', mode);
    root.setAttribute('data-theme-choice', mode);
    var toggles = document.querySelectorAll('[data-color-mode-toggle]');
    for (var i = 0; i < toggles.length; i++) {
      toggles[i].title = LABELS[mode];
      toggles[i].setAttribute('aria-label', 'Switch between dark and light mode (currently ' + LABELS[mode] + ')');
    }
  }

  apply();
  // Another tab (a docs page, say) changed the mode.
  window.addEventListener('storage', function (e) {
    if (e.key === KEY) {
      mode = readMode();
      apply();
    }
  });

  window.addEventListener('DOMContentLoaded', function () {
    // The window scrolls instead of #main (api.css), but Scaladoc's ux.js still scrolls #main to the #section in the
    // URL on load. Send that to the window. This listener is added before ux.js adds its own, so it runs first.
    var main = document.getElementById('main');
    if (main)
      main.scrollTo = function () {
        window.scrollTo.apply(window, arguments);
      };
    apply();
    var toggles = document.querySelectorAll('[data-color-mode-toggle], #mobile-theme-toggle');
    for (var i = 0; i < toggles.length; i++) {
      toggles[i].addEventListener('click', function () {
        mode = mode === 'dark' ? 'light' : 'dark';
        writeMode(mode);
        apply();
      });
    }
  });

  document.addEventListener(
    'click',
    function (e) {
      var target = e.target instanceof Element ? e.target : null;

      // The "Onboard your agent" button, as on the rest of the site (src/components/ui/OnboardAgentButton): copy the
      // prompt and show a check for two seconds, or offer it in a dialog when the clipboard is unavailable.
      var button = target && target.closest('[data-onboard-prompt]');
      if (!button) return;
      var prompt = button.getAttribute('data-onboard-prompt');
      var copied = function () {
        button.classList.add('za-onboard--copied');
        clearTimeout(button._zaTimer);
        button._zaTimer = setTimeout(function () {
          button.classList.remove('za-onboard--copied');
        }, 2000);
      };
      var legacy = function () {
        var ok = false;
        try {
          var ta = document.createElement('textarea');
          ta.value = prompt;
          ta.style.position = 'fixed';
          ta.style.opacity = '0';
          document.body.appendChild(ta);
          ta.focus();
          ta.select();
          ok = document.execCommand('copy');
          document.body.removeChild(ta);
        } catch (err) {}
        if (ok) copied();
        else window.prompt('Copy this prompt for your coding agent:', prompt);
      };
      if (navigator.clipboard && window.isSecureContext) navigator.clipboard.writeText(prompt).then(copied, legacy);
      else legacy();
    },
    true,
  );
})();
