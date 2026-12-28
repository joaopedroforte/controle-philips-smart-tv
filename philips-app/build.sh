#!/usr/bin/env bash
# Compila e assina o APK (Git Bash). Ferramentas, chave e saídas ficam em C:\AndroidBuild
# (ou na pasta da variável ANDROID_BUILD): jdk17, build-tools e platform.
set -euo pipefail
cd "$(dirname "$0")"
W=${ANDROID_BUILD:-C:/AndroidBuild}; BT=$W/build-tools; O=$W/out; export JAVA_HOME=$W/jdk17; export PATH="$(cygpath -u "$W")/jdk17/bin:$PATH"
rm -rf $O; mkdir -p $O/gen $O/cls $O/dex
$BT/aapt2 compile --dir res -o $O/res.zip
$BT/aapt2 link -o $O/base.apk -I $W/platform/android.jar --manifest AndroidManifest.xml --java $O/gen $O/res.zip
javac -encoding UTF-8 -source 8 -target 8 -Xlint:all,-options,-serial -bootclasspath "$W/platform/android.jar;$BT/core-lambda-stubs.jar" \
    -d $O/cls src/br/tvphilips/*.java $O/gen/br/tvphilips/R.java
java -cp $BT/lib/d8.jar com.android.tools.r8.D8 --release --min-api 16 --lib $W/platform/android.jar --output $O/dex $(find $O/cls -name '*.class')
(cd $O/dex && jar uf ../base.apk classes.dex)
$BT/zipalign -f 4 $O/base.apk $O/aligned.apk
# A mesma chave é necessária para instalar atualizações por cima: guarde chave.p12 e chave.senha, e nunca os publique
[ -f $W/chave.p12 ] || { openssl rand -hex 24 > $W/chave.senha; keytool -genkeypair -keystore $W/chave.p12 -storetype PKCS12 -storepass:file $W/chave.senha -alias tv \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Controle Philips"; }
java -jar $BT/lib/apksigner.jar sign --ks $W/chave.p12 --ks-pass file:$W/chave.senha --out $O/ControlePhilips.apk $O/aligned.apk
java -jar $BT/lib/apksigner.jar verify --min-sdk-version 16 --verbose $O/ControlePhilips.apk | head -5
cp $O/ControlePhilips.apk .
ls -l ControlePhilips.apk
