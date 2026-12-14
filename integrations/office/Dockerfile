FROM debian:bookworm-slim
RUN apt-get -o Acquire::Retries=2 update && apt-get -o Acquire::Retries=2 install -y --no-install-recommends libreoffice-writer libreoffice-calc libreoffice-impress fonts-noto-cjk fonts-liberation && apt-get clean
USER 65534
ENV HOME=/tmp
ENTRYPOINT ["libreoffice","-env:UserInstallation=file:///tmp/profile","--headless","--norestore","--convert-to"]
