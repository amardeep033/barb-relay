FROM node:24.11.1-alpine AS build
WORKDIR /app
COPY barb-relay-ui/package*.json ./
RUN npm ci
COPY barb-relay-ui/ ./
# Local receiver testing is opt-in; published images retain strict URL validation.
ARG VITE_WEBHOOK_ALLOW_LOOPBACK=false
RUN VITE_WEBHOOK_ALLOW_LOOPBACK="$VITE_WEBHOOK_ALLOW_LOOPBACK" npm run build

FROM nginx:1.30-alpine
# Apply distribution security fixes published after the base image was assembled.
RUN apk upgrade --no-cache
COPY --from=build /app/dist/ /usr/share/nginx/html/
# The public edge owns HTTPS and /api; this server owns static files and SPA fallback.
RUN printf '%s\n' 'server {' '  listen 80;' '  server_name _;' \
    '  root /usr/share/nginx/html;' \
    '  location / { try_files $uri $uri/ /index.html; }' \
    '}' > /etc/nginx/conf.d/default.conf
EXPOSE 80
