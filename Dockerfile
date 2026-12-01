# ============================================
# KODME PWA - Podman Dockerfile для сборки APK
# ============================================

# Имя образа — только полное (docker.io/library/...): иначе Podman падает
# в неинтерактивной среде с ошибкой «short-name resolution enforced»
FROM docker.io/library/eclipse-temurin:21-jdk

ENV ANDROID_SDK_HOME /opt/android-sdk
ENV ANDROID_BUILD_TOOLS 37.0.0
ENV ANDROID_API_LEVEL 37.2
ENV GRADLE_VERSION 9.8.0

# 1. Устанавливаем системные зависимости
RUN apt-get update && apt-get install -y \
    wget \
    unzip \
    rsync \
    xz-utils \
    ca-certificates \
    && rm -rf /var/lib/apt/lists/*

# 2. Скачиваем и устанавливаем полноценный Gradle в систему
RUN wget --no-check-certificate -q \
        "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" \
        -O /tmp/gradle.zip \
    && unzip -q /tmp/gradle.zip -d /opt \
    && rm /tmp/gradle.zip

ENV PATH="/opt/gradle-${GRADLE_VERSION}/bin:${PATH}"

# 3. Создаем структуру директорий для Android SDK
RUN mkdir -p ${ANDROID_SDK_HOME}/cmdline-tools

# Скачиваем стабильную версию commandlinetools
RUN wget --no-check-certificate -q \
        "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" \
        -O /tmp/cmdline-tools.zip \
    && unzip -q /tmp/cmdline-tools.zip -d ${ANDROID_SDK_HOME}/cmdline-tools/tmp \
    && rm /tmp/cmdline-tools.zip \
    && mv ${ANDROID_SDK_HOME}/cmdline-tools/tmp/cmdline-tools ${ANDROID_SDK_HOME}/cmdline-tools/latest

# ВАЖНО: Добавляем корректный путь latest/bin в PATH
ENV PATH="${ANDROID_SDK_HOME}/cmdline-tools/latest/bin:${PATH}"
ENV ANDROID_HOME=${ANDROID_SDK_HOME}

# Принимаем лицензии SDK и устанавливаем платформы
RUN yes | sdkmanager --sdk_root=${ANDROID_SDK_HOME} --install "platform-tools" \
    && yes | sdkmanager --sdk_root=${ANDROID_SDK_HOME} --install "build-tools;37.0.0" \
    && yes | sdkmanager --sdk_root=${ANDROID_SDK_HOME} --install "platforms;android-37.2"

# 4. Создаем рабочую директорию и копируем код проекта
WORKDIR /build
COPY . .

# 5. Сборка перенесена на этап запуска контейнера (CMD),
# так как только тогда папки монтируются и ключ подписи 'release.keystore' доступен на диске.

# При запуске контейнера (через podman run) собираем/проверяем актуальность 
# и копируем готовый подписанный файл в смонтированную папку /output
CMD ["sh", "-c", "gradle assembleRelease && cp app/build/outputs/apk/release/app-release*.apk /output/kodme-pwa.apk"]