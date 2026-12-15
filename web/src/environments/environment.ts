export const environment = {
  production: false,
  authBypass: true,
  // Restyle 1d: default look, and whether ?theme=v1|v2 may switch it (never in production).
  theme: 'v1',
  themeSwitch: true,
  apiBaseUrl: 'http://localhost:8080/api/v1',
  cardServiceUrl: 'http://localhost:8081',
  keycloak: {
    url: 'http://localhost:8180',
    realm: 'cba',
    clientId: 'cba-web',
  },
};
