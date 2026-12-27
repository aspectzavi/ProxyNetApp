#!/system/bin/sh
# Build script for HelloWorldApp using aapt2 + javac + d8 + apksigner

# Paths
SDK_ROOT="/data/local/tmp/androidharness/com.androidharness.app/linux/home/android-sdk"
ANDROID_JAR="$SDK_ROOT/platforms/android-35/android.jar"
AAPT2="/data/local/tmp/androidharness/com.androidharness.app/linux/bin/aapt2"
D8="/data/local/tmp/androidharness/com.androidharness.app/linux/bin/d8"
APKSIGNER="/data/local/tmp/androidharness/com.androidharness.app/linux/bin/apksigner"
JAVAC="/data/local/tmp/androidharness/com.androidharness.app/linux/lib/jvm/java-21-openjdk/bin/javac"
KEYTOOL="/data/local/tmp/androidharness/com.androidharness.app/linux/lib/jvm/java-21-openjdk/bin/keytool"

APP_DIR="app"
SRC_DIR="$APP_DIR/src/main"
RES_DIR="$SRC_DIR/res"
MANIFEST="$SRC_DIR/AndroidManifest.xml"
JAVA_SRC="$SRC_DIR/java/com/example/proxynet/MainActivity.java"

OUT_DIR="build"
RES_COMPILED="$OUT_DIR/res_compiled"
GEN_DIR="$OUT_DIR/gen"
CLASSES_DIR="$OUT_DIR/classes"
DEX_DIR="$OUT_DIR/dex"
APK_UNSIGNED="$OUT_DIR/app-unsigned.apk"
APK_SIGNED="$OUT_DIR/app.apk"

KEYSTORE="$OUT_DIR/debug.keystore"
KEY_ALIAS="androiddebugkey"
KEY_PASSWORD="android"
STORE_PASSWORD="android"

echo "=== ProxyNetApp Build ==="
echo ""

# Clean (preserve keystore so app signature stays the same across builds)
KEYSTORE_BACKUP="/tmp/proxynet_debug_keystore.bak"
if [ -f "$KEYSTORE" ]; then
    cp "$KEYSTORE" "$KEYSTORE_BACKUP"
fi
rm -rf "$OUT_DIR"
mkdir -p "$RES_COMPILED" "$GEN_DIR" "$CLASSES_DIR" "$DEX_DIR"
if [ -f "$KEYSTORE_BACKUP" ]; then
    cp "$KEYSTORE_BACKUP" "$KEYSTORE"
fi

# Step 1: Compile resources with aapt2
echo "[1/6] Compiling resources..."
FLAT_FILES=""
find "$RES_DIR" -type f \( -name "*.xml" -o -name "*.png" -o -name "*.jpg" \) | while read f; do
    "$AAPT2" compile -o "$RES_COMPILED" "$f" 2>/dev/null || true
done
# Collect all .flat files
for f in "$RES_COMPILED"/*.flat; do
    [ -f "$f" ] && FLAT_FILES="$FLAT_FILES $f"
done
echo "  Found $(echo $FLAT_FILES | wc -w) compiled resource files"

# Step 2: Link resources and generate R.java
echo "[2/6] Linking resources and generating R.java..."
"$AAPT2" link \
    -o "$APK_UNSIGNED" \
    -I "$ANDROID_JAR" \
    --manifest "$MANIFEST" \
    -R $FLAT_FILES \
    --java "$GEN_DIR" \
    --auto-add-overlay \
    --no-version-vectors

# Step 3: Compile Java sources
echo "[3/6] Compiling Java sources..."
R_FILE=$(find "$GEN_DIR" -name "R.java")
echo "  R.java: $R_FILE"
JAVA_FILES=""
for f in $(find "$SRC_DIR/java" -name "*.java"); do
    JAVA_FILES="$JAVA_FILES $f"
done
"$JAVAC" \
    --release 8 \
    -sourcepath "$SRC_DIR/java" \
    -cp "$ANDROID_JAR:$GEN_DIR" \
    -d "$CLASSES_DIR" \
    $JAVA_FILES \
    "$R_FILE"

# Step 4: Convert class files to DEX with d8
echo "[4/6] Converting to DEX..."
find "$CLASSES_DIR" -name "*.class" | while read f; do
    echo "  $f"
done
CLASS_FILES=""
for f in "$CLASSES_DIR/com/example/proxynet/"*.class; do
    [ -f "$f" ] && CLASS_FILES="$CLASS_FILES $f"
done
"$D8" \
    --lib "$ANDROID_JAR" \
    --output "$DEX_DIR" \
    $CLASS_FILES

# Step 5: Add classes.dex to the APK
echo "[5/6] Adding classes.dex to APK..."
if [ -f "$DEX_DIR/classes.dex" ]; then
    python3 -c "
import zipfile, shutil
shutil.copy('$APK_UNSIGNED', '$APK_UNSIGNED.tmp')
with zipfile.ZipFile('$APK_UNSIGNED.tmp', 'a') as z:
    z.write('$DEX_DIR/classes.dex', 'classes.dex')
shutil.move('$APK_UNSIGNED.tmp', '$APK_UNSIGNED')
print('  classes.dex added to APK')
"
else
    echo "WARNING: classes.dex not found, APK will not contain code"
fi

# Step 6: Sign the APK
echo "[6/6] Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
    "$KEYTOOL" -genkeypair \
        -alias "$KEY_ALIAS" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -keystore "$KEYSTORE" \
        -storepass "$STORE_PASSWORD" \
        -keypass "$KEY_PASSWORD" \
        -dname "CN=Android Debug,O=Android,C=US"
fi

"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$STORE_PASSWORD" \
    --key-pass "pass:$KEY_PASSWORD" \
    --out "$APK_SIGNED" \
    "$APK_UNSIGNED"

echo ""
echo "=== Build complete ==="
echo "Signed APK:   $APK_SIGNED"
ls -la "$APK_SIGNED"
