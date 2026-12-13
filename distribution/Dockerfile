ARG BASE=eclipse-temurin:25-jre-noble
FROM python:3.12-slim AS native
COPY prepare-onnx.py /prepare-onnx.py
RUN python /prepare-onnx.py /onnx

FROM ${BASE}
COPY --from=native /onnx/ /opt/onnx/
ENV LD_LIBRARY_PATH=/opt/onnx
WORKDIR /opt/docindex
COPY lib/ ./lib/
COPY --chmod=755 bin/docindex ./bin/docindex
COPY licenses/ ./licenses/
COPY LICENSE dependencies.tsv ./
RUN mkdir -p /var/lib/docindex && chown 10001:10001 /var/lib/docindex
USER 10001:10001
WORKDIR /var/lib/docindex
ENV DOCINDEX_DATA_DIR=/var/lib/docindex/data
ENTRYPOINT ["/opt/docindex/bin/docindex"]
CMD ["doctor"]
