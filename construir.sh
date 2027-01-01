#!/usr/bin/env bash
# Construye Camplus solo con las herramientas del SDK de Android (sin Gradle).
# Uso: ANDROID_HOME=... ./construir.sh [salida.apk]     Deja además obra/alineado.apk, sin firmar.
set -euo pipefail
cd "$(dirname "$0")"
SALIDA=${1:-"$PWD/obra/prueba.apk"}
SDK=${ANDROID_HOME:?}
BT=$SDK/build-tools/35.0.0
JAR=$SDK/platforms/android-35/android.jar
O=$PWD/obra
M=app/src/main
. <(sed -n 's/^\(codigo\|version\)=\(.*\)$/\1="\2"/p' version.properties)
rm -rf "$O/gen" "$O/clases" "$O/dex"
mkdir -p "$O/gen" "$O/clases" "$O/dex" "$(dirname "$SALIDA")"
"$BT/aapt2" compile --dir $M/res -o "$O/res.zip"
"$BT/aapt2" link -o "$O/sin.apk" -I "$JAR" --manifest $M/AndroidManifest.xml \
  --java "$O/gen" --min-sdk-version 31 --target-sdk-version 35 \
  --version-code "$codigo" --version-name "$version" "$O/res.zip"
find $M/java "$O/gen" -name '*.java' > "$O/fuentes.txt"
javac -encoding UTF-8 -source 17 -target 17 -classpath "$JAR" -d "$O/clases" -Xlint:-options -nowarn @"$O/fuentes.txt"
"$BT/d8" --release --lib "$JAR" --min-api 31 --output "$O/dex" $(find "$O/clases" -name '*.class')
NDK=${NDK:-$SDK/ndk/27.2.12479018}/toolchains/llvm/prebuilt/linux-x86_64/bin
rm -rf "$O/lib"
for abi in ${ABIS:-arm64-v8a}; do
  case $abi in arm64-v8a) t=aarch64 ;; x86_64) t=x86_64 ;; esac
  mkdir -p "$O/lib/$abi"
  "$NDK/$t-linux-android31-clang++" -std=c++17 -O3 -ffast-math -fvisibility=hidden -Wall -Werror -shared -fPIC -static-libstdc++ -s \
    -Wl,-z,max-page-size=16384 -o "$O/lib/$abi/libcamplus.so" $M/cpp/*.cpp
done
(cd "$O/dex" && zip -q "$O/sin.apk" classes.dex && cd .. && zip -qr "$O/sin.apk" lib)
"$BT/zipalign" -f 4 "$O/sin.apk" "$O/alineado.apk"
KS=$O/prueba.p12
[ -f "$KS" ] || keytool -genkeypair -storetype PKCS12 -keystore "$KS" -storepass prueba123 -alias prueba \
  -keyalg RSA -keysize 2048 -validity 10000 -dname CN=Prueba 2>/dev/null
"$BT/apksigner" sign --ks "$KS" --ks-type PKCS12 --ks-pass pass:prueba123 \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --out "$SALIDA" "$O/alineado.apk"
rm -f "$SALIDA.idsig"
echo "Listo: $SALIDA ($(stat -c%s "$SALIDA") bytes), versión $version ($codigo)"
