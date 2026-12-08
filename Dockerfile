# ==============================================================================
# Unified Media CMS · 单容器生产镜像（前端静态资源 + Spring Boot 后端 + 插件 + 工具链）
# 支持按需开关重量级工具链：
#   docker build --build-arg INSTALL_CALIBRE=false --build-arg INSTALL_PDF_OCR=false -t unified-media-cms .
# ==============================================================================

# --- Stage 1: 构建前端 SPA ---
FROM node:22-bookworm-slim AS frontend-builder
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

# --- Stage 2: 构建全模块 Maven Reactor（pipeline-core / plugins / backend）---
FROM maven:3.9-eclipse-temurin-21 AS backend-builder
WORKDIR /build
COPY pom.xml ./
COPY pipeline-core ./pipeline-core
COPY epub-document ./epub-document
COPY pdf-document ./pdf-document
COPY book-source-support ./book-source-support
COPY plugins ./plugins
COPY backend ./backend
RUN mvn -B -DskipTests clean package && \
    mkdir -p /build/plugins-dist && \
    modules="$(sed -nE 's/^[[:space:]]*<module>([A-Za-z0-9_-]+)<\/module>[[:space:]]*$/\1/p' /build/plugins/pom.xml)" && \
    for mod in $modules; do \
      find "/build/plugins/${mod}/target" -maxdepth 1 -type f -name '*.jar' \
        ! -name 'original-*' ! -name '*-sources.jar' ! -name '*-tests.jar' \
        -exec cp -t /build/plugins-dist/ {} + || exit 1; \
    done && \
    cp "$(find /build/backend/target -maxdepth 1 -type f -name 'unified-media-cms-*.jar' ! -name '*.original' | head -n 1)" /build/app.jar

# --- Stage 3: 运行时镜像（JRE 21 + ffmpeg + 中文字体 + 可选 Calibre & PDF OCR）---
FROM eclipse-temurin:21-jre-jammy AS runtime

ARG INSTALL_CALIBRE=true
ARG INSTALL_PDF_OCR=true

ENV DEBIAN_FRONTEND=noninteractive \
    TZ=Asia/Shanghai \
    LANG=C.UTF-8

RUN apt-get update && apt-get install -y --no-install-recommends \
      ca-certificates \
      curl \
      ffmpeg \
      fonts-noto-cjk \
      tzdata \
    && if [ "$INSTALL_CALIBRE" = "true" ]; then \
         apt-get install -y --no-install-recommends calibre; \
       fi \
    && if [ "$INSTALL_PDF_OCR" = "true" ]; then \
         apt-get install -y --no-install-recommends python3 python3-venv python3-pip libgl1 libglib2.0-0 libgomp1 && \
         python3 -m venv /opt/pdf-venv && \
         /opt/pdf-venv/bin/pip install --no-cache-dir --upgrade pip && \
         /opt/pdf-venv/bin/pip install --no-cache-dir \
           pikepdf pypdf pypdfium2 rapidocr onnxruntime fpdf2; \
       fi \
    && rm -rf /var/lib/apt/lists/*

# 固定中文字体路径，供封面渲染与 PDF 文本层使用
RUN mkdir -p /opt/fonts && \
    FONT_SRC="$(find /usr/share/fonts -type f \( -name '*NotoSansCJK*Regular*' -o -name '*NotoSansCJK*.ttc' -o -name '*NotoSansSC*' \) | head -n 1)" && \
    if [ -n "$FONT_SRC" ]; then ln -sf "$FONT_SRC" /opt/fonts/NotoSansSC.ttc; fi

WORKDIR /app
COPY --from=backend-builder /build/app.jar /app/app.jar
COPY --from=backend-builder /build/plugins-dist /app/plugins
COPY --from=frontend-builder /build/frontend/dist /app/frontend-dist

RUN mkdir -p /data && \
    groupadd --gid 10001 cms && useradd --uid 10001 --gid cms --home-dir /app --shell /usr/sbin/nologin cms && \
    chown -R cms:cms /app /data

USER cms

ENV SERVER_ADDRESS=0.0.0.0 \
    SERVER_PORT=8090 \
    SERVER_FORWARD_HEADERS_STRATEGY=framework \
    CMS_AUTH_ENABLED=true \
    CMS_AUTH_COOKIE_SECURE=auto \
    CMS_DATA_ROOT=/data \
    CMS_PLUGIN_DIR=/app/plugins \
    CMS_FRONTEND_DIR=/app/frontend-dist \
    CMS_EBOOK_CONVERT=/usr/bin/ebook-convert \
    CMS_PDF_PYTHON=/opt/pdf-venv/bin/python \
    CMS_PDF_FONT=/opt/fonts/NotoSansSC.ttc \
    JAVA_OPTS="-XX:MaxRAMPercentage=70.0 -XX:+UseG1GC"

EXPOSE 8090
VOLUME ["/data"]

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8090/api/auth/status >/dev/null || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
