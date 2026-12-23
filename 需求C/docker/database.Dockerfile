FROM mysql:8.0.46
LABEL org.opencontainers.image.source="https://github.com/sjj124390/-"
COPY database/base.sql /docker-entrypoint-initdb.d/01-base.sql
COPY database/integration-c.sql /docker-entrypoint-initdb.d/02-integration.sql
