import type { NextConfig } from 'next';

const api = process.env.SENTINEL_API_ORIGIN ?? 'http://localhost:8080';

const config: NextConfig = {
  async rewrites() {
    return [
      { source: '/api/v1/repositories', destination: `${api}/api/v1/repositories` },
      {
        source: '/api/v1/orgs/:orgId/repos/:repoId/findings',
        destination: `${api}/api/v1/orgs/:orgId/repos/:repoId/findings`,
      },
      {
        source: '/api/v1/orgs/:orgId/repos/:repoId/runs',
        destination: `${api}/api/v1/orgs/:orgId/repos/:repoId/runs`,
      },
      { source: '/api/v1/github/onboarding', destination: `${api}/api/v1/github/onboarding` },
    ];
  },
};

export default config;
