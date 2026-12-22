FROM golang:1.25-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd cmd
COPY internal internal
RUN CGO_ENABLED=0 go build -trimpath -o /reporting-worker ./cmd/reporting

FROM alpine:3.22
COPY --from=build /reporting-worker /usr/local/bin/reporting-worker
ENV REPORTING_BIND=0.0.0.0:8082
EXPOSE 8082
ENTRYPOINT ["/usr/local/bin/reporting-worker"]
