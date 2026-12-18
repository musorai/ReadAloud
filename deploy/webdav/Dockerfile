FROM httpd:2.4
RUN sed -i '/^#LoadModule dav_module /s/^#//; /^#LoadModule dav_fs_module /s/^#//' conf/httpd.conf \
    && printf '\nUser daemon\nGroup daemon\n' >> conf/httpd.conf \
    && mkdir -p /var/readaloud-webdav/files /var/readaloud-webdav/locks \
    && chown -R daemon:daemon /var/readaloud-webdav \
    && printf '\nInclude conf/extra/readaloud-webdav.conf\n' >> conf/httpd.conf
COPY readaloud-webdav.conf conf/extra/readaloud-webdav.conf
