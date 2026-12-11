/* ==========================================================================
   SmartAi Locker — Lightweight Vanilla JavaScript
   Handles theme toggle, mobile navigation drawer, interactive phone showcase,
   FAQ accordion, copy-to-clipboard actions, and client-side mailto support form.
   Zero external libraries or network requests required.
   ========================================================================== */

(function () {
  "use strict";

  const root = document.documentElement;
  const THEME_KEY = "smartai_locker_theme";

  function applyTheme(theme) {
    if (theme === "light") {
      root.setAttribute("data-theme", "light");
    } else {
      root.removeAttribute("data-theme");
    }
    const toggleBtn = document.querySelector("[data-theme-toggle]");
    if (toggleBtn) {
      const isLight = theme === "light";
      toggleBtn.setAttribute("aria-label", isLight ? "Switch to dark theme" : "Switch to light theme");
      toggleBtn.textContent = isLight ? "🌙" : "☀️";
    }
  }

  // Restore saved theme preference (defaults to Obsidian Dark)
  const savedTheme = (() => {
    try {
      return localStorage.getItem(THEME_KEY);
    } catch (_) {
      return null;
    }
  })();
  applyTheme(savedTheme === "light" ? "light" : "dark");

  document.addEventListener("DOMContentLoaded", function () {
    // 1. Theme toggle
    const themeToggle = document.querySelector("[data-theme-toggle]");
    if (themeToggle) {
      themeToggle.addEventListener("click", function () {
        const next = root.getAttribute("data-theme") === "light" ? "dark" : "light";
        applyTheme(next);
        try {
          localStorage.setItem(THEME_KEY, next);
        } catch (_) {
          // Ignore private browsing storage restrictions
        }
      });
    }

    // 2. Mobile drawer navigation
    const menuBtn = document.querySelector("[data-menu-toggle]");
    const drawer = document.querySelector("[data-mobile-drawer]");
    if (menuBtn && drawer) {
      menuBtn.addEventListener("click", function () {
        const isOpen = drawer.classList.toggle("open");
        menuBtn.setAttribute("aria-expanded", String(isOpen));
        menuBtn.textContent = isOpen ? "✕" : "☰";
      });

      drawer.querySelectorAll("a").forEach(function (link) {
        link.addEventListener("click", function () {
          drawer.classList.remove("open");
          menuBtn.setAttribute("aria-expanded", "false");
          menuBtn.textContent = "☰";
        });
      });

      document.addEventListener("keydown", function (event) {
        if (event.key === "Escape" && drawer.classList.contains("open")) {
          drawer.classList.remove("open");
          menuBtn.setAttribute("aria-expanded", "false");
          menuBtn.textContent = "☰";
          menuBtn.focus();
        }
      });
    }

    // 3. Interactive Android Phone Showcase Tabs (Home page)
    const tabButtons = document.querySelectorAll("[data-phone-tab]");
    const tabPanels = document.querySelectorAll("[data-phone-panel]");
    if (tabButtons.length && tabPanels.length) {
      tabButtons.forEach(function (btn) {
        btn.addEventListener("click", function () {
          const target = btn.getAttribute("data-phone-tab");
          tabButtons.forEach(function (b) {
            const active = b === btn;
            b.classList.toggle("active", active);
            b.setAttribute("aria-selected", String(active));
          });
          tabPanels.forEach(function (panel) {
            panel.classList.toggle("active", panel.getAttribute("data-phone-panel") === target);
          });
        });
      });
    }

    // 4. FAQ Accordion (Contact & FAQ page)
    const faqTriggers = document.querySelectorAll("[data-faq-trigger]");
    faqTriggers.forEach(function (trigger) {
      trigger.addEventListener("click", function () {
        const item = trigger.closest(".faq-item");
        if (!item) return;
        const willOpen = !item.classList.contains("open");
        item.classList.toggle("open", willOpen);
        trigger.setAttribute("aria-expanded", String(willOpen));
      });
    });

    // 5. Copy-to-clipboard buttons
    const copyButtons = document.querySelectorAll("[data-copy-text]");
    copyButtons.forEach(function (btn) {
      btn.addEventListener("click", function () {
        const text = btn.getAttribute("data-copy-text") || "";
        const originalLabel = btn.textContent;
        const markCopied = function () {
          btn.textContent = "Copied!";
          window.setTimeout(function () {
            btn.textContent = originalLabel;
          }, 1800);
        };

        if (navigator.clipboard && navigator.clipboard.writeText) {
          navigator.clipboard.writeText(text).then(markCopied).catch(markCopied);
        } else {
          const helper = document.createElement("textarea");
          helper.value = text;
          helper.setAttribute("readonly", "");
          helper.style.position = "absolute";
          helper.style.left = "-9999px";
          document.body.appendChild(helper);
          helper.select();
          try {
            document.execCommand("copy");
          } catch (_) {
            // Fallback silently
          }
          document.body.removeChild(helper);
          markCopied();
        }
      });
    });

    // 6. Client-side Support Email Composer (zero server/login required)
    const supportForm = document.querySelector("[data-support-form]");
    const formStatus = document.querySelector("[data-form-status]");
    if (supportForm) {
      supportForm.addEventListener("submit", function (event) {
        event.preventDefault();
        const topic = (supportForm.querySelector("#support-topic") || {}).value || "General Support";
        const device = ((supportForm.querySelector("#support-device") || {}).value || "").trim();
        const message = ((supportForm.querySelector("#support-message") || {}).value || "").trim();

        if (message.length < 10) {
          if (formStatus) {
            formStatus.textContent = "Please include at least 10 characters describing your question so we can help.";
            formStatus.classList.add("show");
          }
          return;
        }

        const recipient = topic === "Privacy & Data Request"
          ? "privacy@smartailocker.app"
          : "support@smartailocker.app";
        const subject = "[SmartAi Locker] " + topic;
        const bodyLines = [
          "Topic: " + topic,
          device ? "Android Device / OS: " + device : "Android Device / OS: (not specified)",
          "",
          message
        ];
        const mailtoUrl =
          "mailto:" +
          encodeURIComponent(recipient) +
          "?subject=" +
          encodeURIComponent(subject) +
          "&body=" +
          encodeURIComponent(bodyLines.join("\n"));

        window.location.href = mailtoUrl;

        if (formStatus) {
          formStatus.textContent =
            "Opening your email app addressed to " + recipient + ". No data was sent to any third-party web server.";
          formStatus.classList.add("show");
        }
      });
    }
  });
})();
