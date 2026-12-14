FROM mcr.microsoft.com/playwright:v1.66.0-noble AS build
WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends python3 make g++ \
    && rm -rf /var/lib/apt/lists/*
COPY package.json package-lock.json ./
RUN npm ci
COPY tsconfig.json ./
COPY src ./src
RUN npm run build && npm prune --omit=dev

FROM mcr.microsoft.com/playwright:v1.66.0-noble
ENV NODE_ENV=production
WORKDIR /app
RUN install -d -m 0700 -o pwuser -g pwuser /app/data
COPY --from=build /app/package.json ./
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
USER pwuser
CMD ["node", "dist/index.js"]
