# Personal WebDAV for ReadAloud

The container serves encrypted backup files and listens on loopback. Put it behind an HTTPS reverse proxy on the network where your devices can reach it. Keep WebDAV authentication enabled.

1. Create a password file outside the repository with `htpasswd -cB /your/private/path/readaloud-users listener`. The command prompts for a password.
2. Set `READALOUD_WEBDAV_USERS` to that file’s absolute path and run `docker compose up --build -d` from this directory.
3. Forward `/private-sync/` through your HTTPS proxy to `http://127.0.0.1:8686`. Preserve `ETag`, `If-Match` and `If-None-Match` headers.
4. In **Settings → Backup and sync → My WebDAV server**, use the full HTTPS URL ending in `/private-sync/library.backup` on both devices. Enter your server credentials and the same backup passphrase on each.

A sync shows the planned restore and any conflicts before it writes. The server receives an encrypted snapshot. Keep a separate encrypted backup file if you need to recover from server loss.

[Apache WebDAV configuration](https://httpd.apache.org/docs/2.4/mod/mod_dav.html) · [HTTP conditional requests](https://www.rfc-editor.org/rfc/rfc9110.html#name-preconditions)
