/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_USE_MOCKS?: string;
  readonly VITE_API_BASE?: string;
  readonly VITE_API_PROXY_TARGET?: string;
  readonly VITE_HTTPS_CERT_FILE?: string;
  readonly VITE_HTTPS_KEY_FILE?: string;
  readonly VITE_ENABLE_FAKE_PAYMENT?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
