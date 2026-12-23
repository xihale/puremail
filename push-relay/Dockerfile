# syntax=docker/dockerfile:1

FROM golang:1.27-alpine@sha256:8a75a689dd0c842764e6df05ff6d8a06fd2c2824f3668352f747bef28e6b39fa AS builder
ENV GOTOOLCHAIN=local
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd ./cmd
COPY internal ./internal
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/puremail-pushd ./cmd/puremail-pushd
RUN mkdir -p /data && chmod 0700 /data && chown 65532:65532 /data

FROM scratch
COPY --from=builder /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/
COPY --from=builder /out/puremail-pushd /puremail-pushd
COPY --from=builder --chown=65532:65532 /data /data
USER 65532:65532
ENV LISTEN_ADDR="127.0.0.1:8080"
EXPOSE 8080
VOLUME ["/data"]
ENTRYPOINT ["/puremail-pushd"]
