FROM node:22-alpine AS portals
WORKDIR /src
COPY package.json package-lock.json tsconfig.json ./
RUN npm ci --no-audit --no-fund
COPY apps apps
RUN npm run build

FROM golang:1.25-alpine AS gateway
WORKDIR /src
COPY services/merchant-gateway/go.mod services/merchant-gateway/go.sum ./
RUN go mod download
COPY services/merchant-gateway/cmd cmd
COPY services/merchant-gateway/internal internal
RUN CGO_ENABLED=0 go build -trimpath -o /merchant-gateway ./cmd/gateway

FROM alpine:3.22
COPY --from=gateway /merchant-gateway /usr/local/bin/merchant-gateway
COPY --from=portals /src/apps/merchant-portal/dist /portal/merchant
COPY --from=portals /src/apps/operations-portal/dist /portal/operations
ENV GATEWAY_BIND=0.0.0.0:8083 MERCHANT_PORTAL_DIR=/portal/merchant OPERATIONS_PORTAL_DIR=/portal/operations
EXPOSE 8083
ENTRYPOINT ["/usr/local/bin/merchant-gateway"]
