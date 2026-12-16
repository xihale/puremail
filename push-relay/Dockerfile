# syntax=docker/dockerfile:1

FROM golang:1.23-alpine AS builder
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd ./cmd
COPY internal ./internal
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/puremail-pushd ./cmd/puremail-pushd

FROM scratch
COPY --from=builder /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/
COPY --from=builder /out/puremail-pushd /puremail-pushd
USER 65532:65532
ENV LISTEN_ADDR=":8080"
EXPOSE 8080
VOLUME ["/data"]
ENTRYPOINT ["/puremail-pushd"]
