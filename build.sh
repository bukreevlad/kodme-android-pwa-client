#!/bin/bash
# ============================================
# KODME PWA - Android APK Build Script
# ============================================
# This script builds an APK that wraps https://app.kodme.ru
# as a Progressive Web App (PWA) using GeckoView (Firefox engine).
#
# Usage: ./build.sh [debug|release] [native|podman]
#   native  - build using local Gradle installation
#   podman  - build using Podman container
# ============================================

set -e

# Parse arguments with dash support (--debug, --podman)
BUILD_TYPE="release"
BUILD_METHOD="native"

for arg in "$@"; do
    case "$arg" in
        --debug|debug) BUILD_TYPE="debug" ;;
        --release|release) BUILD_TYPE="release" ;;
        --podman|podman) BUILD_METHOD="podman" ;;
        --native|native) BUILD_METHOD="native" ;;
        *) echo "[WARN] Unknown argument: $arg" ;;
    esac
done

echo "========================================"
echo " KODME PWA - APK Builder"
echo "========================================"
echo "Build type: ${BUILD_TYPE}"
echo "Build method: ${BUILD_METHOD}"
echo ""

# Load configuration from pwa-config.json
CONFIG_FILE="pwa-config.json"
if [ ! -f "$CONFIG_FILE" ] && [ -f "../pwa-config.json" ]; then
    CONFIG_FILE="../pwa-config.json"
fi

if [ -f "$CONFIG_FILE" ]; then
    APP_NAME=$(grep '"appName"' "$CONFIG_FILE" | head -1 | awk -F'"' '{print $4}')
    APP_URL=$(grep '"url"' "$CONFIG_FILE" | head -1 | awk -F'"' '{print $4}')
    echo "App: ${APP_NAME}"
    echo "Target URL: ${APP_URL}"
fi

# Determine build command based on method
if [ "${BUILD_METHOD}" = "podman" ]; then
    echo "[INFO] Building using Podman..."
    
    # Check if podman is available
    if ! command -v podman &> /dev/null; then
        echo "[ERROR] Podman not found. Install podman or use 'native' build method."
        exit 1
    fi
    
    # === ДОБАВЛЕНО: Автоматическая генерация Keystore на хосте перед сборкой ===
    if [ ! -f "app/release.keystore" ]; then
        echo "[INFO] Keystore not found. Generating a new release.keystore automatically..."
        
        # Используем стандартный JDK-образ для генерации ключа напрямую в вашу директорию проекта
        podman run --rm -v "$(pwd)":/apps:z eclipse-temurin:21-jdk \
            keytool -genkey -v \
            -keystore /apps/app/release.keystore \
            -alias kodme-alias \
            -keyalg RSA \
            -keysize 2048 \
            -validity 10000 \
            -storepass 123456 \
            -keypass 123456 \
            -dname "CN=Kodme, O=PWA, C=RU"
            
        echo "[SUCCESS] New keystore generated at app/release.keystore"
    fi
    # ==================================================================

    # Build the Docker image
    echo "Building Podman image..."
    podman build -t kodme-pwa-builder .

    # Create output directory
    mkdir -p output
    
    # Run the container to build APK and copy it to output
    # Добавлены права монтирования :z,U и проброс папки проекта для доступа к release.keystore
    podman run --rm \
        -v "$(pwd)"/output:/output:z,U \
        -v "$(pwd)":/build:z,U \
        kodme-pwa-builder
    
    # Copy APK to project root for easy access
    cp output/kodme-pwa.apk "../kodme-pwa.apk" 2>/dev/null || true
    echo "APK location: ../kodme-pwa.apk"
    
elif [ "${BUILD_METHOD}" = "native" ]; then
    # Check if gradle wrapper exists
    if [ ! -f "./gradlew" ]; then
        echo "[INFO] Gradle wrapper not found. Creating it..."
        ./gradle/wrapper/gradle-wrapper.jar 2>/dev/null || true
    fi
    
    # Determine build command based on build type
    if [ "${BUILD_TYPE}" = "release" ]; then
        echo "Building RELEASE APK..."
        ./gradlew assembleRelease
    elif [ "${BUILD_TYPE}" = "debug" ]; then
        echo "Building DEBUG APK..."
        ./gradlew assembleDebug
    else
        echo "[ERROR] Unknown build type: ${BUILD_TYPE}"
        echo "Usage: ./build.sh [debug|release] [native|podman]"
        exit 1
    fi
    
    # Determine APK path based on build type
    if [ "${BUILD_TYPE}" = "release" ]; then
        APK_PATH="app/build/outputs/apk/release/app-release.apk"
    else
        APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
    fi
    
    echo ""
    echo "========================================"
    echo " Build Complete!"
    echo "========================================"
    echo "APK location: ${APK_PATH}"
    echo ""
    
    # Copy to project root for easy access
    cp "${APK_PATH}" "../kodme-pwa.apk" 2>/dev/null || true
    echo "Copied to: ../kodme-pwa.apk"
else
    echo "[ERROR] Unknown build method: ${BUILD_METHOD}"
    echo "Usage: ./build.sh [debug|release] [native|podman]"
    echo "       ./build.sh --debug --podman"
    echo "       ./build.sh --release --native"
    exit 1
fi

echo ""
echo "========================================"
echo " Build Complete!"
echo "========================================"
