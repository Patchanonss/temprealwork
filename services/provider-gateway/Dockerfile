FROM golang:1.25-alpine AS build
WORKDIR /src
COPY go.mod .
COPY cmd cmd
COPY internal internal
RUN CGO_ENABLED=0 go build -trimpath -o /gateway ./cmd/gateway

FROM alpine:3.22
WORKDIR /app
COPY --from=build /gateway /usr/local/bin/gateway
ENV PROVIDER_BIND=0.0.0.0:8081
EXPOSE 8081
ENTRYPOINT ["/usr/local/bin/gateway"]
