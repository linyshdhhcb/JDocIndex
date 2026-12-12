ARG BASE=eclipse-temurin:25-jre-noble
FROM ${BASE}
WORKDIR /opt/docindex
COPY lib/ ./lib/
COPY --chmod=755 bin/docindex ./bin/docindex
COPY licenses/ ./licenses/
COPY dependencies.tsv ./
RUN mkdir -p /var/lib/docindex && chown 10001:10001 /var/lib/docindex
USER 10001:10001
WORKDIR /var/lib/docindex
ENV DOCINDEX_DATA_DIR=/var/lib/docindex/data
ENTRYPOINT ["/opt/docindex/bin/docindex"]
CMD ["doctor"]
