set -eu
cd /work/apk
BT=/sdk/build-tools/36.1.0; JAR=/sdk/platforms/android-36/android.jar; export JAVA_HOME=/jdk PATH=/jdk/bin:$PATH
rm -rf out; mkdir -p out/classes out/dex out/stage/lib/armeabi-v7a
$BT/aapt2 link -o out/base.apk --manifest AndroidManifest.xml -I $JAR -A assets -0 gz
javac -source 17 -target 17 -classpath $JAR -d out/classes src/Main.java 2>&1 | grep -v warning || true
$BT/d8 --min-api 28 --lib $JAR --output out/dex out/classes/dev/selkie/armv7spike/*.class
cp lib/*.so out/stage/lib/armeabi-v7a/
cp out/dex/classes.dex out/stage/
cp out/base.apk out/unaligned.apk
(cd out/stage && zip -qr ../unaligned.apk classes.dex lib)
$BT/zipalign -f 4 out/unaligned.apk out/aligned.apk
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias d -keyalg RSA -validity 30 -dname CN=spike >/dev/null 2>&1
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android --out out/spike.apk out/aligned.apk
ls -l out/spike.apk
