FROM node:24-alpine
WORKDIR /app
COPY package.json server.js ./
ENV PORT=8080 \
    DATA_DIR=/data
RUN mkdir -p /data && chown node:node /data
VOLUME ["/data"]
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/health || exit 1
USER node
CMD ["node", "server.js"]
