#!/usr/bin/env bash
# Usage: bash build.sh receiver|remote   (needs aapt dx zipalign apksigner + android-all jar, see README)
set -euo pipefail
APP=$1; cd "$(dirname "$0")/$APP"
FW=${FW:-$HOME/sdk/framework-res.jar}; CP=${CP:-$HOME/dl/aa.jar}
BT=/usr/lib/android-sdk/build-tools/debian
rm -rf build && mkdir -p build/gen build/obj
aapt package -f -m -M src/AndroidManifest.xml -S src/res -I "$FW" -J build/gen -F build/app.unsigned.apk
javac -nowarn -Xlint:-options --release 8 -encoding UTF-8 -classpath "$CP" -d build/obj $(find src/java build/gen -name '*.java')
$BT/dx --dex --min-sdk-version=26 --output=build/classes.dex build/obj
(cd build && aapt add app.unsigned.apk classes.dex >/dev/null)
zipalign -f 4 build/app.unsigned.apk build/app.aligned.apk
KS=../signing/fliptv.p12
[ -f $KS ] || { mkdir -p ../signing; keytool -genkeypair -storetype PKCS12 -keystore $KS -storepass fliptvkey -keypass fliptvkey -alias fliptv -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=FlipTV" >/dev/null 2>&1; }
apksigner sign --ks $KS --ks-pass pass:fliptvkey --key-pass pass:fliptvkey --out ../out/fliptv-$APP.apk build/app.aligned.apk 2>/dev/null || { mkdir -p ../out; apksigner sign --ks $KS --ks-pass pass:fliptvkey --key-pass pass:fliptvkey --out ../out/fliptv-$APP.apk build/app.aligned.apk; }
apksigner verify ../out/fliptv-$APP.apk && echo "OK: out/fliptv-$APP.apk"
