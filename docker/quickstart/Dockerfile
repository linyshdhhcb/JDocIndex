# syntax=docker/dockerfile:1
ARG RUNTIME=eclipse-temurin:25-jre-noble
FROM maven:3.9.6-eclipse-temurin-21 AS maven
FROM eclipse-temurin:25-jdk-noble AS build
COPY --from=maven /usr/share/maven /usr/share/maven
RUN apt-get update && apt-get install -y --no-install-recommends python3 && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 \
    /usr/share/maven/bin/mvn -B -ntp -Poffice,pdf-evidence -Dmaven.test.skip=true package \
      org.apache.maven.plugins:maven-dependency-plugin:3.11.0:list \
      -DincludeScope=runtime -DoutputFile=target/runtime.list -DoutputAbsoluteArtifactFilename=true && \
    python3 scripts/release/package-release.py && \
    python3 -m zipfile -e .build/release/JDocIndex-*.zip /tmp && mv /tmp/JDocIndex-* /release

FROM python:3.12-slim AS native
COPY distribution/prepare-onnx.py /prepare-onnx.py
RUN python /prepare-onnx.py /onnx

FROM ${RUNTIME}
COPY --from=native /onnx/ /opt/onnx/
ENV LD_LIBRARY_PATH=/opt/onnx
WORKDIR /opt/docindex
ADD --checksum=sha256:a5fcb6f0db1e1d6d8522f39db4e848f05984669172e584e8d76b6b3141e1f730 --chmod=644 https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/chi_sim.traineddata /opt/docindex/tessdata/chi_sim.traineddata
ADD --checksum=sha256:7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2 --chmod=644 https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/eng.traineddata /opt/docindex/tessdata/eng.traineddata
COPY --from=build /release/lib/ ./lib/
COPY --from=build /release/licenses/ ./licenses/
COPY --from=build /release/LICENSE /release/dependencies.tsv ./
COPY --from=build --chmod=755 /release/bin/docindex ./bin/docindex
COPY --chmod=755 docker/quickstart/start.sh docker/quickstart/health.sh ./bin/
RUN chmod 755 /opt/docindex/tessdata && mkdir -p /var/lib/docindex && chown 10001:10001 /var/lib/docindex
ENV PATH="/opt/docindex/bin:${PATH}"
WORKDIR /var/lib/docindex
USER 10001:10001
RUN test -s /opt/docindex/tessdata/chi_sim.traineddata && test -s /opt/docindex/tessdata/eng.traineddata
RUN mkdir probe && cd probe && printf 'Pump pressure is 001.50 bar.\n' > sample.txt && \
    docindex process sample.txt --out preview && grep -rF '001.50 bar' preview --include=document.md && cd .. && rm -rf probe
ENV DOCINDEX_DATA_DIR=/var/lib/docindex/data
ENTRYPOINT ["/opt/docindex/bin/start.sh"]
