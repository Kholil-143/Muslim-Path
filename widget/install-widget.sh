#!/usr/bin/env bash
# Daily Islam — home-screen widget installer.
#
# Copies the native Android AppWidget sources from widget/ into the
# Capacitor-generated android/ project and registers the widget receiver
# and its configuration activity in AndroidManifest.xml.
#
# Run by the GitHub Actions workflow AFTER:
#   npm install && npx cap add android && npx cap sync android
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_MAIN="$ROOT/android/app/src/main"
MANIFEST="$APP_MAIN/AndroidManifest.xml"

if [ ! -f "$MANIFEST" ]; then
  echo "ERROR: $MANIFEST not found. Run 'npx cap add android' first." >&2
  exit 1
fi

echo "Copying widget Java sources..."
mkdir -p "$APP_MAIN/java/com/kholil/muslimpath/widget"
cp "$ROOT"/widget/java/com/kholil/muslimpath/widget/*.java \
   "$APP_MAIN/java/com/kholil/muslimpath/widget/"

echo "Copying widget resources..."
mkdir -p "$APP_MAIN/res/layout" "$APP_MAIN/res/xml" \
         "$APP_MAIN/res/drawable" "$APP_MAIN/res/values" \
         "$APP_MAIN/res/drawable-night" "$APP_MAIN/res/values-night"
cp "$ROOT"/widget/res/layout/*.xml   "$APP_MAIN/res/layout/"
cp "$ROOT"/widget/res/xml/*.xml      "$APP_MAIN/res/xml/"
cp "$ROOT"/widget/res/drawable/*.xml "$APP_MAIN/res/drawable/"
cp "$ROOT"/widget/res/values/*.xml   "$APP_MAIN/res/values/"
# Night (dark-theme) variants: Android picks these automatically when the
# phone is in dark mode, giving the widget its black theme; the default
# values/ set is the white (light) theme.
if [ -d "$ROOT/widget/res/drawable-night" ]; then
  cp "$ROOT"/widget/res/drawable-night/*.xml "$APP_MAIN/res/drawable-night/"
fi
if [ -d "$ROOT/widget/res/values-night" ]; then
  cp "$ROOT"/widget/res/values-night/*.xml "$APP_MAIN/res/values-night/"
fi

echo "Registering widget receiver + config activity in AndroidManifest.xml..."
python3 - "$MANIFEST" <<'PYEOF'
import sys

path = sys.argv[1]
with open(path, encoding="utf-8") as f:
    xml = f.read()

if "PrayerWidgetProvider" in xml:
    print("Widget already registered; manifest left unchanged.")
    sys.exit(0)

snippet = """
        <!-- Daily Islam home-screen widget -->
        <receiver
            android:name=".widget.PrayerWidgetProvider"
            android:exported="false"
            android:label="@string/widget_name">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data
                android:name="android.appwidget.provider"
                android:resource="@xml/prayer_widget_info" />
        </receiver>

        <activity
            android:name=".widget.WidgetConfigActivity"
            android:exported="true"
            android:label="@string/widget_config_title">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_CONFIGURE" />
            </intent-filter>
        </activity>

        <!-- Second, compact widget design (v2.15): no configure activity,
             so it places immediately with the default district. -->
        <receiver
            android:name=".widget.CompactPrayerWidgetProvider"
            android:exported="false"
            android:label="@string/widget_name_compact">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data
                android:name="android.appwidget.provider"
                android:resource="@xml/compact_widget_info" />
        </receiver>

        <!-- Third, colourful hero widget design (v3.2, FIX 15): no
             configure activity either, so it also places immediately
             with the default district. -->
        <receiver
            android:name=".widget.ColorfulPrayerWidgetProvider"
            android:exported="false"
            android:label="@string/widget_name_colorful">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data
                android:name="android.appwidget.provider"
                android:resource="@xml/colorful_widget_info" />
        </receiver>
        <!-- Fourth, black-and-gold "Onyx" widget design (v5.1): no
             configure activity either, so it also places immediately
             with the default district. -->
        <receiver
            android:name=".widget.OnyxPrayerWidgetProvider"
            android:exported="false"
            android:label="@string/widget_name_onyx">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data
                android:name="android.appwidget.provider"
                android:resource="@xml/onyx_widget_info" />
        </receiver>
        <!-- Fifth, dynamic-sky "Twilight" timeline widget design
             (v5.1): no configure activity either, so it also places
             immediately with the default district. -->
        <receiver
            android:name=".widget.TwilightWidgetProvider"
            android:exported="false"
            android:label="@string/widget_name_twilight">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data
                android:name="android.appwidget.provider"
                android:resource="@xml/twilight_widget_info" />
        </receiver>
"""

anchor = "</application>"
if anchor not in xml:
    sys.exit("ERROR: '</application>' not found in " + path)

xml = xml.replace(anchor, snippet + "    " + anchor, 1)
with open(path, "w", encoding="utf-8") as f:
    f.write(xml)
print("AndroidManifest.xml patched.")
PYEOF

grep -q "PrayerWidgetProvider" "$MANIFEST"
grep -q "CompactPrayerWidgetProvider" "$MANIFEST"
grep -q "ColorfulPrayerWidgetProvider" "$MANIFEST"
grep -q "OnyxPrayerWidgetProvider" "$MANIFEST"
grep -q "TwilightWidgetProvider" "$MANIFEST"

echo "Ensuring INTERNET permission (the widgets fetch the rain forecast)..."
python3 - "$MANIFEST" <<'PYEOF'
import sys

path = sys.argv[1]
with open(path, encoding="utf-8") as f:
    xml = f.read()

if "android.permission.INTERNET" in xml:
    print("INTERNET permission already present.")
    sys.exit(0)

anchor = "<application"
if anchor not in xml:
    sys.exit("ERROR: '<application' not found in " + path)

xml = xml.replace(anchor,
                  '<uses-permission android:name="android.permission.INTERNET" />\n\n    '
                  + anchor, 1)
with open(path, "w", encoding="utf-8") as f:
    f.write(xml)
print("INTERNET permission added.")
PYEOF

grep -q "android.permission.INTERNET" "$MANIFEST"

echo "Ensuring location permissions (v4.4: GPS prayer times need them declared)..."
python3 - "$MANIFEST" <<'PYEOF'
import sys

path = sys.argv[1]
with open(path, encoding="utf-8") as f:
    xml = f.read()

missing = [p for p in ("android.permission.ACCESS_FINE_LOCATION",
                       "android.permission.ACCESS_COARSE_LOCATION")
           if p not in xml]

if not missing:
    print("Location permissions already present.")
    sys.exit(0)

anchor = "<application"
if anchor not in xml:
    sys.exit("ERROR: '<application' not found in " + path)

lines = "".join('<uses-permission android:name="%s" />\n' % p for p in missing)
xml = xml.replace(anchor, lines + "\n    " + anchor, 1)
with open(path, "w", encoding="utf-8") as f:
    f.write(xml)
print("Location permissions added: " + ", ".join(missing))
PYEOF

grep -q "android.permission.ACCESS_FINE_LOCATION" "$MANIFEST"
grep -q "android.permission.ACCESS_COARSE_LOCATION" "$MANIFEST"
echo "Widget installation complete."

# --- App launcher icon ---------------------------------------------------
# The Capacitor template ships a default launcher icon. Replace it with the
# Daily Islam icon stored (base64, split at 80,000 chars where needed) under
# icon/res/ in this repo: legacy + round icons and the adaptive foreground
# for every density, plus the adaptive background colour (#FFFFFF, the
# icon's own white).
echo "Installing Daily Islam launcher icon..."
ICON_RES="$ROOT/icon/res"
if [ -d "$ICON_RES" ]; then
  for density_dir in "$ICON_RES"/mipmap-*; do
    density="$(basename "$density_dir")"
    mkdir -p "$APP_MAIN/res/$density"
    for b64 in "$density_dir"/*.png.b64; do
      [ -e "$b64" ] || continue
      out="$APP_MAIN/res/$density/$(basename "${b64%.b64}")"
      base64 --decode "$b64" > "$out"
      echo "  $density/$(basename "$out")"
    done
    for first in "$density_dir"/*.png.b64.part-0; do
      [ -e "$first" ] || continue
      target="$(basename "$first" .part-0)"
      out="$APP_MAIN/res/$density/${target%.b64}"
      cat "$density_dir/$target".part-* | base64 --decode > "$out"
      echo "  $density/$(basename "$out")"
    done
  done
  if [ -f "$ICON_RES/values/ic_launcher_background.xml" ]; then
    mkdir -p "$APP_MAIN/res/values"
    cp "$ICON_RES/values/ic_launcher_background.xml" "$APP_MAIN/res/values/"
    echo "  values/ic_launcher_background.xml"
  fi
  echo "Launcher icon installation complete."
else
  echo "WARNING: $ICON_RES not found; default Capacitor icon kept." >&2
fi

# --- App version -------------------------------------------------------------
# The Capacitor template defaults to versionCode 1 / versionName "1.0", which
# is what Settings > App info showed for every release so far. Set the real
# release version here (this script runs after `cap sync`, before the build).
echo "Setting app version (versionName 5.0, versionCode 70)..."
python3 - "$ROOT/android/app/build.gradle" <<'PYEOF'
import sys, re
path = sys.argv[1]
s = open(path).read()
s, n1 = re.subn(r'versionCode\s+\d+', 'versionCode 70', s, count=1)
s, n2 = re.subn(r'versionName\s+"[^"]*"', 'versionName "5.1"', s, count=1)
if n1 != 1 or n2 != 1:
    sys.exit('ERROR: versionCode/versionName not found in ' + path)
open(path, 'w').write(s)
print('app/build.gradle: versionCode 70, versionName "5.1"')
PYEOF

# --- Kitab covers (v3.8) -----------------------------------------------------
# The 169 per-book Kitab covers ship as assets/kitab-cover-<i>.jpg.b64.
# The workflow's web-asset step only decodes *.png.b64 (and its cleanup
# deletes the other top-level .b64 files from www/), which is why the
# first v3.8 build (run #464) shipped ZERO covers. Decode them here,
# straight into the synced web assets, so the APK carries real
# assets/public/assets/kitab-cover-<i>.jpg files for kitabRowHtml.
echo "Decoding bundled Kitab covers into the app assets..."
COVER_OUT="$APP_MAIN/assets/public/assets"
mkdir -p "$COVER_OUT"
cover_n=0
for f in "$ROOT"/assets/kitab-cover-*.jpg.b64; do
  [ -e "$f" ] || continue
  base64 --decode "$f" > "$COVER_OUT/$(basename "${f%.b64}")"
  cover_n=$((cover_n + 1))
done
echo "  $cover_n Kitab covers decoded."
if [ "$cover_n" -ne 169 ]; then
  echo "ERROR: expected 169 Kitab covers, decoded $cover_n" >&2
  exit 1
fi

# --- Firebase / Google Sign-In -------------------------------------------
bash "$ROOT/firebase/install-firebase.sh"

# --- Daily ayah & hadith notifications (v2.9) ------------------------------
bash "$ROOT/notify/install-notify.sh"
