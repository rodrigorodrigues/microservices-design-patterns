# Build stage: the Go toolchain (~1 GB) is only needed here.
FROM golang:1.23.3-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY . .
# Static binary (no cgo): runs on a plain alpine; -s -w drops debug symbols.
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/main ./posts-api

# Runtime stage: the binary, CA certificates (HTTPS to the JWKS endpoint) and the .env defaults that util.loadEnv
# reads from the working directory (it panics without them; real values come from the environment).
FROM alpine:3.20
RUN apk add --no-cache ca-certificates tzdata && adduser -D -H -u 10001 app
WORKDIR /app
COPY --from=build /out/main /app/main
COPY .env* /app/
ARG PORT
ARG ENV
ENV ENVIRONMENT=$ENV
EXPOSE $PORT
USER 10001
CMD ["/app/main"]
