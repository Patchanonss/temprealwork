FROM golang:1.25-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd cmd
COPY internal internal
RUN CGO_ENABLED=0 go build -trimpath -o /notification-service ./cmd/notification

FROM alpine:3.22
COPY --from=build /notification-service /usr/local/bin/notification-service
ENV NOTIFICATION_BIND=0.0.0.0:8084
EXPOSE 8084
ENTRYPOINT ["/usr/local/bin/notification-service"]
