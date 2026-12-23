FROM nginx:stable-alpine
LABEL org.opencontainers.image.source="https://github.com/sjj124390/-"
COPY frontend/ /usr/share/nginx/html/
COPY docker/default.conf /etc/nginx/conf.d/default.conf
