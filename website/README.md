# SmartAi Locker — Static Website (`website/`)

Responsive, zero-login HTML5/CSS3/JS website published at:
- **Home:** `https://ikrambaigcc1505.github.io/SmartAi-Locker/`
- **Privacy Policy:** `https://ikrambaigcc1505.github.io/SmartAi-Locker/privacy-policy.html`
- **Terms & Conditions:** `https://ikrambaigcc1505.github.io/SmartAi-Locker/terms.html`

## Pages Included
- `index.html` — Home overview, interactive Android phone showcase, security architecture highlights
- `features.html` — Detailed App Lock, Encrypted Vault, Background Processing, Intruder Selfie, Panic Gesture Lock, and specs
- `about.html` — Mission, vision, local-first security philosophy
- `privacy-policy.html` (and `/privacy-policy/`) — Public Privacy Policy covering local storage, Android permissions, biometrics/sensors, and AdMob UMP consent
- `terms.html` (and `/terms/`) — Public Terms & Conditions
- `contact.html` — Interactive troubleshooting FAQ accordion and client-side email composer

## Local Preview
1. Open `website/index.html` directly in any browser, **or**
2. Run a local static server from the repository root:
   ```bash
   python3 -m http.server 8080 --directory website
   ```
   Open `http://localhost:8080/` in your browser.

## Centralized App Configuration
All in-app website, Privacy Policy, and Terms links are managed from `WebsiteConfig` (`SITE_CONFIG`) in `app/src/main/java/com/example/config/WebsiteConfig.kt`, synced with `app/src/main/AndroidManifest.xml` and `app/src/main/res/values/strings.xml`.
