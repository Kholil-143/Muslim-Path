#!/usr/bin/env bash
# Daily Islam — daily ayah & hadith notification installer (v2.9).
# Copies the DailyNotify Capacitor plugin + receivers into the generated
# android/ project, registers the plugin in MainActivity and adds the
# receivers + permissions to AndroidManifest.xml.
# Run by widget/install-widget.sh AFTER cap sync (and after the widget
# installer has patched the manifest).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_MAIN="$ROOT/android/app/src/main"
MANIFEST="$APP_MAIN/AndroidManifest.xml"
MAINACT="$APP_MAIN/java/com/kholil/muslimpath/MainActivity.java"

if [ ! -f "$MANIFEST" ] || [ ! -f "$MAINACT" ]; then
  echo "ERROR: generated android project not found. Run 'npx cap add android' first." >&2
  exit 1
fi

echo "Copying DailyNotify Java sources..."
mkdir -p "$APP_MAIN/java/com/kholil/muslimpath/notify"
cp "$ROOT"/notify/java/com/kholil/muslimpath/notify/*.java \
   "$APP_MAIN/java/com/kholil/muslimpath/notify/"

echo "Installing jamaat announcement audio (v2.9)..."
# The five spoken waqt announcements ship as base64 chunks (the repo
# stores binaries split, like the azan files); decode them into the
# app assets so JamaatReminderActivity can play them fully offline.
# Replacing a chunk set later swaps the announcement — no code change.
mkdir -p "$APP_MAIN/assets/announce"
for chunk in "$ROOT"/notify/assets/announce/*.mp3.b64.part-000; do
  [ -e "$chunk" ] || continue
  name="$(basename "$chunk" .b64.part-000)"
  cat "$ROOT/notify/assets/announce/$name".b64.part-* | base64 --decode \
      > "$APP_MAIN/assets/announce/$name"
  echo "  assets/announce/$name"
done

echo "Installing jamaat announcement parts (1.0.0)..."
# Dynamic announcement audio for the custom lead time: the parts
# ship as ONE zip split into base64 chunks named
# announce-parts.zip.b64.part-* (next to the announce chunks in
# notify/assets/announce/, or directly in notify/assets/). The zip
# holds intro-<waqt>.mp3 / num-<minutes>.mp3 / outro.mp3 (at the
# zip root or in a subfolder — files are flattened by basename).
# They land in assets/announce/parts/, where
# JamaatReminder.announceSequenceFor looks for them. If the
# archive is absent the build must NOT break: the app falls back
# to the old single announce/<waqt>.mp3 (correct at the default
# 5-minute lead). If the archive IS present, its contents are
# verified with test -s and a broken archive fails the build.
ANNOUNCE_PARTS_PREFIX=""
for cand in "$ROOT/notify/assets/announce/announce-parts.zip" \
            "$ROOT/notify/assets/announce-parts.zip"; do
  if [ -e "$cand.b64.part-000" ]; then
    ANNOUNCE_PARTS_PREFIX="$cand"
    break
  fi
done
if [ -n "$ANNOUNCE_PARTS_PREFIX" ]; then
  mkdir -p "$APP_MAIN/assets/announce/parts"
  parts_tmp="$(mktemp -d)"
  cat "$ANNOUNCE_PARTS_PREFIX".b64.part-* | base64 --decode \
      > "$parts_tmp/announce-parts.zip"
  test -s "$parts_tmp/announce-parts.zip"
  if command -v unzip >/dev/null 2>&1; then
    unzip -o -q "$parts_tmp/announce-parts.zip" -d "$parts_tmp/unzipped"
  else
    python3 -m zipfile -e "$parts_tmp/announce-parts.zip" \
        "$parts_tmp/unzipped"
  fi
  # Flatten: copy every mp3 in the archive into parts/ by basename.
  find "$parts_tmp/unzipped" -type f -name '*.mp3' \
      -exec cp {} "$APP_MAIN/assets/announce/parts/" \;
  rm -rf "$parts_tmp"
  # Verify what landed: outro + at least one intro and one num,
  # and every installed part non-empty.
  test -s "$APP_MAIN/assets/announce/parts/outro.mp3"
  intro_found=0
  num_found=0
  for part in "$APP_MAIN/assets/announce/parts"/*.mp3; do
    [ -e "$part" ] || continue
    test -s "$part"
    case "$(basename "$part")" in
      intro-*.mp3) intro_found=1 ;;
      num-*.mp3) num_found=1 ;;
    esac
    echo "  assets/announce/parts/$(basename "$part")"
  done
  if [ "$intro_found" -ne 1 ] || [ "$num_found" -ne 1 ]; then
    echo "ERROR: announce-parts archive is missing intro-*.mp3 or num-*.mp3" >&2
    exit 1
  fi
else
  echo "  (no announce-parts.zip.b64.part-* found; skipping —" \
       "old announce/<waqt>.mp3 fallback will be used)"
fi

echo "Installing azan audio for native alarms (v3.8)..."
# The five bundled azans ship in the repo root as base64 chunks for
# the web layer (assets/azan/<kind>.b64.part-*); decode the same
# chunks into the app assets so AzanPlayService can play the chosen
# azan natively, fully offline, with the app closed.
mkdir -p "$APP_MAIN/assets/azan"
for kind in makkah madinah alafasy alafasyfajr fakhry; do
  cat "$ROOT/assets/azan/$kind".b64.part-* | base64 --decode \
      > "$APP_MAIN/assets/azan/$kind.mp3"
  echo "  assets/azan/$kind.mp3"
done

echo "Installing FileProvider paths (v2.9)..."
mkdir -p "$APP_MAIN/res/xml"
cp "$ROOT/notify/res/mp_file_paths.xml" "$APP_MAIN/res/xml/mp_file_paths.xml"

echo "Patching AndroidManifest.xml (permissions + receivers)..."
python3 - "$MANIFEST" <<'PYEOF'
import sys
path = sys.argv[1]
xml = open(path, encoding='utf-8').read()
# 1.0.0: REQUEST_IGNORE_BATTERY_OPTIMIZATIONS backs
# DailyNotify.requestBatteryOptimization(). It is part of the
# permission block below, but a manifest patched by an older
# installer (DailyNotifyReceiver already present) would skip
# that block — add the permission on its own in that case.
perm_added = False
if ('android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS' not in xml
        and 'DailyNotifyReceiver' in xml):
    if '<application' not in xml:
        sys.exit('ERROR: <application not found in ' + path)
    xml = xml.replace(
        '<application',
        '    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />\n'
        '    <application', 1)
    perm_added = True
if 'DailyNotifyReceiver' not in xml:
    perms = ('    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />\n'
             '    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />\n'
             '    <uses-permission android:name="android.permission.USE_EXACT_ALARM" />\n'
             '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />\n'
             '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />\n'
             '    <uses-permission android:name="android.permission.ACCESS_NOTIFICATION_POLICY" />\n'
             '    <uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" />\n'
             '    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />\n'
             '    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />\n'
             '    <uses-permission android:name="android.permission.WAKE_LOCK" />\n'
             '    <uses-permission android:name="android.permission.VIBRATE" />\n'
             '    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />\n')
    anchor = '<application'
    if anchor not in xml:
        sys.exit('ERROR: <application not found in ' + path)
    xml = xml.replace(anchor, perms + '    ' + anchor, 1)
    snippet = """
        <!-- Daily ayah & hadith notifications (v2.9) -->
        <receiver
            android:name=".notify.DailyNotifyReceiver"
            android:exported="false" />

        <receiver
            android:name=".notify.DailyNotifyBootReceiver"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
                <action android:name="android.intent.action.TIME_SET" />
                <action android:name="android.intent.action.TIMEZONE_CHANGED" />
            </intent-filter>
        </receiver>

        <!-- Jamaat reminder alarms (v2.3; receiver renamed in the v3.5 repair) -->
        <receiver
            android:name=".notify.JamaatReminderReceiver"
            android:exported="false" />

        <!-- Daily 21:30 Amal Tracker reminder (v2.9) -->
        <receiver
            android:name=".notify.AmalReminderReceiver"
            android:exported="false" />

        <!-- Jamaat reminder full-screen page (v2.3) -->
        <activity
            android:name=".notify.JamaatReminderActivity"
            android:exported="false"
            android:excludeFromRecents="true"
            android:launchMode="singleTop"
            android:showOnLockScreen="true"
            android:turnScreenOn="true"
            android:theme="@android:style/Theme.Material.NoActionBar" />

        <!-- In-app PDF reader for downloaded Kitab books (v3.1) -->
        <activity
            android:name=".notify.KitabPdfActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Material.NoActionBar" />

        <!-- Spoken jamaat announcement at window start (v3.1) -->
        <service
            android:name=".notify.JamaatAnnounceService"
            android:exported="false"
            android:foregroundServiceType="mediaPlayback" />

        <!-- Native waqt azan alarms (v3.8) -->
        <receiver
            android:name=".notify.AzanAlarmReceiver"
            android:exported="false" />

        <service
            android:name=".notify.AzanPlayService"
            android:exported="false"
            android:foregroundServiceType="mediaPlayback" />

        <!-- In-app update installer file sharing (v2.9) -->
        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="com.kholil.muslimpath.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/mp_file_paths" />
        </provider>
"""
    if '</application>' not in xml:
        sys.exit('ERROR: </application> not found in ' + path)
    xml = xml.replace('</application>', snippet + '    </application>', 1)
    open(path, 'w', encoding='utf-8').write(xml)
    print('AndroidManifest.xml patched for DailyNotify.')
elif perm_added:
    open(path, 'w', encoding='utf-8').write(xml)
    print('REQUEST_IGNORE_BATTERY_OPTIMIZATIONS added to manifest.')
else:
    print('DailyNotify already in manifest; unchanged.')
PYEOF

# NOTE (1.0.0 backup import): no WebView file-chooser patch is
# needed in MainActivity. Capacitor's own BridgeWebChromeClient
# already implements onShowFileChooser/showFilePicker (verified
# in the shipped APK's Capacitor dex), so the backup file input
# (<input type="file">) opens the system picker as-is. Do NOT
# setWebChromeClient here — that would replace Capacitor's
# client and break its permission/geolocation handling.
echo "Registering DailyNotify plugin in MainActivity..."
python3 - "$MAINACT" <<'PYEOF'
import sys, re
path = sys.argv[1]
s = open(path, encoding='utf-8').read()
if 'DailyNotifyPlugin' in s:
    print('MainActivity already registers DailyNotifyPlugin.')
    sys.exit(0)
if 'import com.getcapacitor.BridgeActivity;' not in s:
    sys.exit('ERROR: BridgeActivity import not found in ' + path)
s = s.replace('import com.getcapacitor.BridgeActivity;',
              'import android.os.Bundle;\n'
              'import com.getcapacitor.BridgeActivity;\n'
              'import com.kholil.muslimpath.notify.AppUpdatePlugin;\n'
              'import com.kholil.muslimpath.notify.DailyNotifyPlugin;\n'
              'import com.kholil.muslimpath.notify.SharePlugin;', 1)
new_body = ('public class MainActivity extends BridgeActivity {\n'
            '    @Override\n'
            '    public void onCreate(Bundle savedInstanceState) {\n'
            '        registerPlugin(DailyNotifyPlugin.class);\n'
            '        registerPlugin(AppUpdatePlugin.class);\n'
            '        registerPlugin(SharePlugin.class);\n'
            '        super.onCreate(savedInstanceState);\n'
            '        /* v3.5: rebuild the jamaat reminder schedule natively on\n'
            '           every launch, independent of the WebView/JS. */\n'
            '        try {\n'
            '            com.kholil.muslimpath.notify.JamaatReminderScheduler.regenerate(this);\n'
            '        } catch (Exception ignored) {}\n'
            '        /* v2.9: keep the daily 21:30 Amal Tracker reminder armed. */\n'
            '        try {\n'
            '            com.kholil.muslimpath.notify.AmalReminderScheduler.ensure(this);\n'
            '        } catch (Exception ignored) {}\n'
            '        /* 1.0.0: seasonal Ramadan widget gate — check on every\n'
            '           launch (covers a fresh install during Ramadan and\n'
            '           a force-stop) and arm the daily Maghrib check. */\n'
            '        try {\n'
            '            com.kholil.muslimpath.widget.RamadanWidgetGate.syncAndSchedule(this);\n'
            '        } catch (Exception ignored) {}\n'
            '        /* v3.8: opening the app silences a native azan that\n'
            '           is playing (it was started by an exact alarm\n'
            '           while the app was closed). */\n'
            '        try {\n'
            '            com.kholil.muslimpath.notify.AzanPlayService.stop(this);\n'
            '        } catch (Exception ignored) {}\n'
            '        stashOpenView(getIntent());\n'
            '    }\n'
            '    @Override\n'
            '    protected void onNewIntent(android.content.Intent intent) {\n'
            '        super.onNewIntent(intent);\n'
            '        setIntent(intent);\n'
            '        stashOpenView(intent);\n'
            '        /* v3.8: bringing the app forward (e.g. tapping the\n'
            '           azan notification) silences a playing azan. */\n'
            '        try {\n'
            '            com.kholil.muslimpath.notify.AzanPlayService.stop(this);\n'
            '        } catch (Exception ignored) {}\n'
            '        try {\n'
            '            if (getBridge() != null && getBridge().getWebView() != null) {\n'
            '                getBridge().getWebView().evaluateJavascript(\n'
            '                    "window.__mpOpenView&&window.__mpOpenView()", null);\n'
            '            }\n'
            '        } catch (Exception ignored) {}\n'
            '    }\n'
            '    private void stashOpenView(android.content.Intent intent) {\n'
            '        try {\n'
            '            if (intent != null && intent.hasExtra("mp_open_view")) {\n'
            '                getSharedPreferences("mp_nav", MODE_PRIVATE).edit()\n'
            '                    .putString("pending_view", intent.getStringExtra("mp_open_view"))\n'
            '                    .apply();\n'
            '            }\n'
            '        } catch (Exception ignored) {}\n'
            '    }\n'
            '}')
s2, n = re.subn(r'public class MainActivity extends BridgeActivity \{\s*\}', new_body, s, count=1)
if n != 1:
    sys.exit('ERROR: default MainActivity class body not found in ' + path)
open(path, 'w', encoding='utf-8').write(s2)
print('MainActivity patched.')
PYEOF

grep -q "DailyNotifyReceiver" "$MANIFEST"
grep -q "DailyNotifyPlugin" "$MAINACT"
grep -q "SharePlugin" "$MAINACT"
grep -q "JamaatReminderReceiver" "$MANIFEST"
! grep -q "JamaatSilent" "$MANIFEST"
! grep -q "JamaatSilent" "$MAINACT"
grep -q "JamaatReminderActivity" "$MANIFEST"
grep -q "USE_FULL_SCREEN_INTENT" "$MANIFEST"
grep -q "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" "$MANIFEST"
grep -q "MY_PACKAGE_REPLACED" "$MANIFEST"
grep -q "JamaatReminderScheduler.regenerate" "$MAINACT"
grep -q "WAKE_LOCK" "$MANIFEST"
grep -q "AmalReminderReceiver" "$MANIFEST"
grep -q "AmalReminderScheduler.ensure" "$MAINACT"
grep -q "RamadanWidgetGate.syncAndSchedule" "$MAINACT"
grep -q "REQUEST_INSTALL_PACKAGES" "$MANIFEST"
grep -q "com.kholil.muslimpath.fileprovider" "$MANIFEST"
grep -q "AppUpdatePlugin" "$MAINACT"
grep -q "KitabPdfActivity" "$MANIFEST"
grep -q "USE_EXACT_ALARM" "$MANIFEST"
grep -q "JamaatAnnounceService" "$MANIFEST"
grep -q "FOREGROUND_SERVICE_MEDIA_PLAYBACK" "$MANIFEST"
grep -q "AzanAlarmReceiver" "$MANIFEST"
grep -q "AzanPlayService" "$MANIFEST"
grep -q "AzanPlayService.stop" "$MAINACT"
grep -q "VIBRATE" "$MANIFEST"
# 1.0.0 battery/settings wiring must be in the copied plugin.
grep -q "checkBatteryOptimization" "$APP_MAIN/java/com/kholil/muslimpath/notify/DailyNotifyPlugin.java"
grep -q "requestBatteryOptimization" "$APP_MAIN/java/com/kholil/muslimpath/notify/DailyNotifyPlugin.java"
grep -q "openBatterySettings" "$APP_MAIN/java/com/kholil/muslimpath/notify/DailyNotifyPlugin.java"
grep -q "openAppSettings" "$APP_MAIN/java/com/kholil/muslimpath/notify/DailyNotifyPlugin.java"
grep -q "openNotificationSettings" "$APP_MAIN/java/com/kholil/muslimpath/notify/DailyNotifyPlugin.java"
test -s "$APP_MAIN/assets/azan/makkah.mp3"
test -s "$APP_MAIN/assets/azan/madinah.mp3"
test -s "$APP_MAIN/assets/azan/alafasy.mp3"
test -s "$APP_MAIN/assets/azan/alafasyfajr.mp3"
test -s "$APP_MAIN/assets/azan/fakhry.mp3"
test -s "$APP_MAIN/res/xml/mp_file_paths.xml"
test -s "$APP_MAIN/assets/announce/fajr.mp3"
test -s "$APP_MAIN/assets/announce/dhuhr.mp3"
test -s "$APP_MAIN/assets/announce/asr.mp3"
test -s "$APP_MAIN/assets/announce/maghrib.mp3"
test -s "$APP_MAIN/assets/announce/isha.mp3"
# 1.0.0: parts are optional (see above) — verify only when the
# archive was present.
if [ -n "${ANNOUNCE_PARTS_PREFIX:-}" ]; then
  test -s "$APP_MAIN/assets/announce/parts/outro.mp3"
fi
echo "DailyNotify installation complete."
