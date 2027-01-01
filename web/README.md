# NafaPass web app

React and TypeScript app for buyers, organisers, gate staff, and platform admins.
See `../frontend_spec.md` for the design rules, routes, and quality bar.

## Run locally

```bash
npm install
npm run generate:api
npm run dev
```

The dev server runs on `http://localhost:5173` and proxies `/api` to the gateway at
`http://localhost:8080` by default. Copy `.env.example` to `.env.local` to change the
proxy target, enable mock data, or enable local HTTPS.

Checks:

```bash
npm run lint
npm run typecheck
npm test
npm run build
```

## Container image

Build the standalone web image from `web/`:

```bash
docker build -t nafapass-web .
```

The final image serves only the built static files through nginx (non-root) on port
`8080`, with SPA fallback and an `/api/` proxy. `API_UPSTREAM` defaults to the compose
service name `http://gateway:80`; override it for other deployments:

```bash
docker run --rm -p 8080:8080 \
  -e API_UPSTREAM=http://host.docker.internal:8080 \
  --add-host=host.docker.internal:host-gateway \
  nafapass-web
```

`VITE_API_BASE` defaults to an empty value, so the browser uses relative `/api` paths
through the image's nginx proxy. Pass `--build-arg VITE_API_BASE=https://api.example.com`
to bake a different API base at build time.

## Local HTTPS for phone camera testing

The camera in `/gate/:eventId` needs a secure context: HTTPS or localhost. Use a local
certificate authority that the phone trusts before testing gate scanning on the LAN.

1. Install [mkcert](https://github.com/FiloSottile/mkcert) on the development machine.
2. Create a certificate for this machine's LAN IP and localhost (replace the IP):

   ```bash
   mkcert -install
   mkcert -cert-file .cert/cert.pem -key-file .cert/key.pem 192.168.1.50 localhost 127.0.0.1
   ```

3. Trust the mkcert root CA on the phone. On Android, install it as a trusted CA
   certificate; on iOS, install the profile and enable full trust in Certificate Trust
   Settings. Alternatively, put a reverse proxy with a trusted certificate in front of
   the dev server.
4. Create `web/.env.local`:

   ```dotenv
   VITE_HTTPS_CERT_FILE=.cert/cert.pem
   VITE_HTTPS_KEY_FILE=.cert/key.pem
   VITE_API_PROXY_TARGET=http://localhost:8080
   ```

5. Start the app so it listens on the LAN:

   ```bash
   npm run dev -- --host 0.0.0.0
   ```

6. On the phone, open `https://<LAN-IP>:5173/gate` and confirm the browser prompts
   for camera permission on `/gate/:eventId`. The Vite proxy forwards `/api` to the
   gateway over HTTP as configured; the browser only needs HTTPS for the app origin.

`.cert/` and `.env.local` are git-ignored. Do not commit private keys or certificates.
