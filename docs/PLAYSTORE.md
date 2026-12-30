# Play Store Release Guide

Everything below is the path from the tested APK to a commercial listing.
Steps marked ⏸ need the owner (identity documents, payments, final taste).

## 1. Signing (one time, owner)
1. Create an upload key (keep it forever, back it up in two places):
   ```bash
   keytool -genkeypair -v -keystore release-key.jks -alias unanamorphic \
     -keyalg RSA -keysize 2048 -validity 10000
   ```
2. `cp keystore.properties.example keystore.properties`, fill in passwords.
   Both files are git-ignored — never commit them.
3. CI-safe signing: add GitHub repo secrets `KEYSTORE_BASE64`
   (`base64 -w0 release-key.jks`), `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
   `KEY_PASSWORD`, and decode them in the workflow before the release build
   (template in the workflow comments of future versions). Local signed
   builds work today: `./gradlew bundleRelease` produces the signed `.aab`.
4. Enrol in **Play App Signing** (Google keeps the app signing key; you keep
   the upload key above).

## 2. Build the store bundle
```bash
./gradlew bundleRelease   # app/build/outputs/bundle/release/app-release.aab
```
CI artifacts today are APKs for sideload testing; the **AAB** is the Play
format (per-device splits, smaller downloads). Same code, different packaging.

## 3. Listing assets ⏸
- App name: **Unanamorphic** · Short: "Anamorphic lens player & simulator"
- Icon: `docs/icon-1024.png` (512×512 Play version: resize from it)
- Screenshots: phone frames from the test chart + a real clip, per language
  (English + বাংলা if targeting BD first)
- Feature graphic: 1024×500 — dark lens art + streak (reuse icon art)
- Category: **Photography** · Tags: video player, anamorphic, filmmaking…
- Privacy policy URL ⏸ (required even though the app is fully offline —
  one page stating: no data collected, no accounts, files stay on device)

## 4. Compliance answers
- **Data safety:** "No data collected or shared." (No INTERNET permission,
  no analytics/ads SDKs — verifiable in `AndroidManifest.xml`.)
- **Content rating:** questionnaire → likely "Everyone" (utility app).
- **Target API:** 35 ✓ (Play requires ≥34/35 yearly — bump per release).
- **Permissions:** only `WAKE_LOCK` (normal, auto-granted) — nothing to declare.
- **Account:** none. **Ads:** none (v1). Set ads declaration accordingly.

## 5. Release track plan ⏸
1. **Internal testing** (you + friends) — the APK QA in TESTING-CHECKLIST.md
2. **Closed testing** — Play requires 14 days + 20 testers for new personal
   developer accounts before production; start this clock early!
3. **Production** rollout 20% → 100% watching Android Vitals (crashes/ANRs).

## 6. Versioning
`versionCode` = CI run number locally overridden; for Play, set monotonically
increasing codes per upload (`build.gradle.kts` defaultConfig). `versionName`
follows semver (`1.0.0`, `1.1.0`…).

## 7. Pre-launch checklist
- [ ] Signed AAB installs cleanly from Play internal track
- [ ] Data-safety + privacy policy URL live
- [ ] Screenshots/icon/feature graphic uploaded
- [ ] Release notes (EN + BN)
- [ ] Crash-free sessions in Play Console pre-launch report: no red flags
