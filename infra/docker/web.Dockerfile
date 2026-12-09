# Web app (Next.js standalone server). Build context: the repository root.
#   docker build -f infra/docker/web.Dockerfile -t rw-web .
FROM node:22-alpine AS build
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY contracts /src/contracts
COPY frontend ./
ENV NEXT_TELEMETRY_DISABLED=1 NEXT_OUTPUT=standalone
# public/ may be empty, and Git keeps no empty folders: make sure it exists for the COPY below.
RUN mkdir -p public && npm run build

FROM node:22-alpine
ENV NODE_ENV=production NEXT_TELEMETRY_DISABLED=1 PORT=3000 HOSTNAME=0.0.0.0
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app
COPY --from=build --chown=app:app /src/frontend/.next/standalone ./
COPY --from=build --chown=app:app /src/frontend/.next/static ./.next/static
COPY --from=build --chown=app:app /src/frontend/public ./public
USER app
EXPOSE 3000
HEALTHCHECK --interval=15s --timeout=3s --start-period=20s CMD wget -q -O /dev/null http://127.0.0.1:3000/login || exit 1
CMD ["node", "server.js"]
