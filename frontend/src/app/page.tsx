'use client';

import { useEffect, useState } from 'react';

type Repository = { id: string; organizationId: string; fullName: string };
type DependencyFinding = {
  githubWorkflowId: number;
  branch: string;
  packageName: string;
  version: string;
  advisoryId: string;
  lastSeenRunId: number;
  lastSeenAttempt: number;
  status: 'open' | 'resolved';
};
type Job = {
  githubJobId: number;
  name: string;
  status: string;
  conclusion: string | null;
  durationMs: number | null;
};
type Attempt = {
  id: string;
  githubRunId: number;
  attempt: number;
  event: string;
  status: string;
  conclusion: string | null;
  startedAt: string | null;
  jobs: Job[];
  workflowAudit?: {
    status: string;
    findings: { rule: string; location: string; guidance: string }[];
  };
  dependencyScan?: {
    status: string;
    reason: string | null;
    findings: { packageName: string; version: string; advisoryId: string; fixedVersions: string[] }[];
  };
  compliance?: {
    status: 'pass' | 'fail' | 'incomplete' | string;
    violations: { source: string; rule: string; location: string }[];
    incompleteEvidence: string[];
  } | null;
  recommendation: {
    kind: 'profile_critical_path_job';
    jobId: string;
    jobName: string;
    observedJobDurationMs: number;
    modeledCriticalPathMs: number;
  } | null;
  criticalPath: {
    status: string;
    reason: string | null;
    durationMs: number | null;
    jobs: { id: string; name: string; durationMs: number }[];
  };
};
type ComplianceSummary = { total: number; passed: number; failed: number; incomplete: number };
type RepositoryCompliance = ComplianceSummary & { repositoryId: string; fullName: string };
type ComplianceTrend = { day: string; passed: number; failed: number; incomplete: number };
type ComplianceAlert = { id: string; repository: string; status: string; createdAt: string };
type Result<T> = { data: T } | { error: number };

function useApi<T>(path: string, revision = 0) {
  const [response, setResponse] = useState<{ revision: number; result: Result<T> }>();

  useEffect(() => {
    const controller = new AbortController();
    async function load() {
      try {
        const reply = await fetch(path, { signal: controller.signal, cache: 'no-store' });
        const result: Result<T> = reply.ok ? { data: await reply.json() } : { error: reply.status };
        if (!controller.signal.aborted) setResponse({ revision, result });
      } catch {
        if (!controller.signal.aborted) setResponse({ revision, result: { error: 0 } });
      }
    }
    void load();
    return () => controller.abort();
  }, [path, revision]);

  return response?.revision === revision ? response.result : undefined;
}

const dateFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });
const seconds = new Intl.NumberFormat(undefined, { maximumFractionDigits: 3 });
const criticalPathReasons: Record<string, string> = {
  not_collected: 'Workflow dependencies were not collected for this attempt.',
  unverified_workflow_revision: 'Sentinel could not verify the workflow revision.',
  workflow_definition_unavailable: 'The workflow file could not be read at the run commit.',
  unsupported_workflow: 'This workflow uses a job configuration Sentinel cannot model yet.',
  incomplete_job_timings: 'Job timings were missing or ambiguous.',
  unmatched_jobs: 'The declared jobs could not be matched to this attempt.',
  invalid_graph: 'The workflow dependencies could not be resolved.',
};

function duration(value: number | null) {
  return value === null ? 'Unavailable' : `${seconds.format(value / 1000)} s`;
}

function Status({ value }: { value: string }) {
  return <span className="status" data-value={value}>{value.replaceAll('_', ' ')}</span>;
}

function Connect() {
  return (
    <section className="panel empty">
      <h2>Connect a GitHub installation</h2>
      <p>Use the numeric ID from your GitHub App installation settings.</p>
      <form action="/api/v1/github/onboarding">
        <label htmlFor="installation">Installation ID</label>
        <div className="form-row">
          <input id="installation" name="installationId" inputMode="numeric" pattern="[0-9]+" required />
          <button type="submit">Authorize on GitHub</button>
        </div>
      </form>
      <p>After approval, return to this dashboard in the same browser.</p>
    </section>
  );
}

function History({ repository }: { repository: Repository }) {
  const [revision, refresh] = useState(0);
  const result = useApi<Attempt[]>(
    `/api/v1/orgs/${repository.organizationId}/repos/${repository.id}/runs`, revision,
  );
  const findings = useApi<DependencyFinding[]>(
    `/api/v1/orgs/${repository.organizationId}/repos/${repository.id}/findings`, revision,
  );
  const compliance = useApi<ComplianceSummary>(
    `/api/v1/orgs/${repository.organizationId}/repos/${repository.id}/compliance`, revision,
  );
  const organizationCompliance = useApi<RepositoryCompliance[]>(
    `/api/v1/orgs/${repository.organizationId}/compliance`, revision,
  );
  const trend = useApi<ComplianceTrend[]>(
    `/api/v1/orgs/${repository.organizationId}/repos/${repository.id}/compliance/trend`, revision,
  );
  const alerts = useApi<ComplianceAlert[]>(`/api/v1/orgs/${repository.organizationId}/compliance/alerts`, revision);

  return (
    <>
    {alerts && 'data' in alerts && alerts.data.length > 0 && <section className="panel" aria-labelledby="alerts-title">
      <h2 id="alerts-title">Compliance alerts</h2>
      <ul>{alerts.data.map((alert) => <li key={alert.id}><Status value={alert.status} /> {alert.repository}
        {' · '}{dateFormat.format(new Date(alert.createdAt))}</li>)}</ul>
    </section>}
    {organizationCompliance && 'data' in organizationCompliance && <section className="panel" aria-labelledby="org-compliance-title">
      <div className="section-header"><div><h2 id="org-compliance-title">Organization compliance</h2>
        <p>Repositories ranked by failed and incomplete attempts</p></div></div>
      <table><caption>Compliance by repository</caption><thead><tr><th>Repository</th><th>Passed</th><th>Failed</th><th>Incomplete</th></tr></thead>
        <tbody>{organizationCompliance.data.map((item) => <tr key={item.repositoryId}><td>{item.fullName}</td>
          <td>{item.passed}</td><td>{item.failed}</td><td>{item.incomplete}</td></tr>)}</tbody></table>
    </section>}
    <section className="panel history" aria-labelledby="runs-title">
      <div className="section-header">
        <div><h2 id="runs-title">Recent runs</h2><p>{repository.fullName} · Latest 20 attempts</p></div>
        <button type="button" onClick={() => refresh((value) => value + 1)}>Refresh</button>
      </div>
      {compliance && 'data' in compliance && <div className="critical-path">
        <strong>Compliance summary</strong>
        <p>{compliance.data.passed} passed · {compliance.data.failed} failed · {compliance.data.incomplete} incomplete
          {' · '}{compliance.data.total} total attempts</p>
      </div>}
      {trend && 'data' in trend && <div className="critical-path"><strong>Compliance trend</strong>
        {trend.data.length ? <table><caption>Daily compliance results</caption><thead><tr><th>Date</th><th>Passed</th><th>Failed</th><th>Incomplete</th></tr></thead>
          <tbody>{trend.data.map((day) => <tr key={day.day}><td>{day.day}</td><td>{day.passed}</td><td>{day.failed}</td><td>{day.incomplete}</td></tr>)}</tbody></table>
          : <p>No compliance history is available yet.</p>}
      </div>}
      {!result && <p role="status" className="message">Loading workflow runs…</p>}
      {result && 'error' in result && (
        <p role="alert" className="message">{result.error === 401
          ? 'Your session expired. Reload the dashboard to reconnect.'
          : 'Workflow history could not be loaded. Refresh to try again.'}</p>
      )}
      {result && 'data' in result && (result.data.length ? (
        <div className="attempt-list">
          <div className="attempt-row headings" aria-hidden="true">
            <span>Run / attempt</span><span>Event</span><span>Started</span><span>Jobs</span><span>Result</span>
          </div>
          {result.data.map((attempt) => (
            <details key={attempt.id}>
              <summary className="attempt-row">
                <span className="run-label"><span className="caret" aria-hidden="true">›</span>
                  <span><strong>#{attempt.githubRunId}</strong><small>Attempt {attempt.attempt}</small></span>
                </span>
                <span className="event">{attempt.event.replaceAll('_', ' ')}</span>
                <span>{attempt.startedAt ? dateFormat.format(new Date(attempt.startedAt)) : 'Unavailable'}</span>
                <span>{attempt.jobs.length} <span className="mobile-only">jobs</span></span>
                <span><Status value={attempt.conclusion ?? attempt.status} /></span>
              </summary>
              <div className="jobs">
                <div className="critical-path">
                  <strong>Critical path</strong>
                  {attempt.criticalPath?.status === 'available' ? (
                    <p>{attempt.criticalPath.jobs.map((job) => job.name).join(' → ')}
                      {' · '}{duration(attempt.criticalPath.durationMs)} modeled minimum</p>
                  ) : <p>{criticalPathReasons[attempt.criticalPath?.reason ?? 'not_collected']
                    ?? 'Unavailable for this attempt.'}</p>}
                </div>
                {attempt.recommendation?.kind === 'profile_critical_path_job' && (
                  <div className="critical-path">
                    <strong>Recommendation: Profile {attempt.recommendation.jobName}</strong>
                    <p>This job took {duration(attempt.recommendation.observedJobDurationMs)} on a{' '}
                      {duration(attempt.recommendation.modeledCriticalPathMs)} modeled critical path.
                      Compare its step timings across similar successful runs before changing it.
                      Preserve its checks and dependencies.</p>
                  </div>
                )}
                <div className="critical-path">
                  <strong>Policy compliance</strong>
                  {!attempt.compliance ? <p>Compliance was not evaluated for this attempt.</p> : <>
                    <p><Status value={attempt.compliance.status} /></p>
                    {!!attempt.compliance.violations.length && <ul>{attempt.compliance.violations.map((violation) => (
                      <li key={`${violation.source}:${violation.rule}:${violation.location}`}>
                        <code>{violation.source}</code> Â· {violation.rule} Â· {violation.location}
                      </li>
                    ))}</ul>}
                    {!!attempt.compliance.incompleteEvidence.length && <p>Missing evidence: {attempt.compliance.incompleteEvidence.join(', ')}</p>}
                  </>}
                </div>
                <div className="critical-path">
                  <strong>Workflow security checks</strong>
                  {attempt.workflowAudit?.status !== 'scanned' ? <p>Audit unavailable for this attempt.</p>
                    : attempt.workflowAudit.findings.length === 0 ? <p>No findings from the checks run.</p>
                    : <ul>{attempt.workflowAudit.findings.map((finding) => (
                      <li key={`${finding.rule}:${finding.location}`}>
                        <code>{finding.location}</code> · {finding.guidance}
                      </li>
                    ))}</ul>}
                </div>
                <div className="critical-path">
                  <strong>Dependency scan</strong>
                  {attempt.dependencyScan?.status === 'scanned' && !attempt.dependencyScan.findings.length &&
                    <p>No known vulnerabilities found in the scanned npm lockfile.</p>}
                  {attempt.dependencyScan?.status !== 'scanned' && (
                    <p>{attempt.dependencyScan?.status === 'partial' ? 'Partial results' : 'Scan unavailable'}
                      {attempt.dependencyScan?.reason ? ` · ${attempt.dependencyScan.reason.replaceAll('_', ' ')}` : ''}</p>
                  )}
                  {!!attempt.dependencyScan?.findings.length && <ul>{attempt.dependencyScan.findings.map((finding) => (
                    <li key={JSON.stringify(finding)}>
                      <code>{finding.packageName}@{finding.version}</code> · {finding.advisoryId}
                      {!!finding.fixedVersions.length && ` · Advisory fix versions: ${finding.fixedVersions.join(', ')}`}
                    </li>
                  ))}</ul>}
                </div>
                {attempt.jobs.length ? (
                  <table>
                    <caption>Jobs for run {attempt.githubRunId}, attempt {attempt.attempt}</caption>
                    <thead><tr><th scope="col">Job</th><th scope="col">Result</th><th scope="col">Duration</th></tr></thead>
                    <tbody>{attempt.jobs.map((job) => (
                      <tr key={job.githubJobId}>
                        <td>{job.name}</td><td><Status value={job.conclusion ?? job.status} /></td>
                        <td>{duration(job.durationMs)}</td>
                      </tr>
                    ))}</tbody>
                  </table>
                ) : <p>No jobs were imported for this attempt.</p>}
              </div>
            </details>
          ))}
        </div>
      ) : <p className="message">No workflow runs imported yet. Run a workflow on GitHub, then refresh.</p>)}
    </section>
    <section className="panel findings-panel" aria-labelledby="findings-title">
      <div className="section-header">
        <div><h2 id="findings-title">Tracked dependency findings</h2><p>Default-branch npm scans · Up to 100 findings</p></div>
        <button type="button" onClick={() => refresh((value) => value + 1)}>Refresh findings</button>
      </div>
      {!findings && <p role="status" className="message">Loading findings…</p>}
      {findings && 'error' in findings && <p role="alert" className="message">Findings could not be loaded.</p>}
      {findings && 'data' in findings && (findings.data.length ? (
        <div className="jobs">
          <table aria-labelledby="findings-title">
            <thead><tr><th scope="col">Package</th><th scope="col">Advisory</th>
              <th scope="col">Workflow</th><th scope="col">Last seen</th><th scope="col">Status</th></tr></thead>
            <tbody>{findings.data.map((finding) => (
              <tr key={JSON.stringify([finding.githubWorkflowId, finding.branch, finding.packageName,
                finding.version, finding.advisoryId])}>
                <td><code>{finding.packageName}@{finding.version}</code></td>
                <td>{finding.advisoryId}</td>
                <td>#{finding.githubWorkflowId} · {finding.branch}</td>
                <td>#{finding.lastSeenRunId} · Attempt {finding.lastSeenAttempt}</td>
                <td><Status value={finding.status} /></td>
              </tr>
            ))}</tbody>
          </table>
        </div>
      ) : <p className="message">No tracked findings. Check individual runs for scan coverage.</p>)}
    </section>
    </>
  );
}

export default function Home() {
  const repositories = useApi<Repository[]>('/api/v1/repositories');
  const [selectedId, setSelectedId] = useState('');
  const available = repositories && 'data' in repositories ? repositories.data : [];
  const selected = available.find((repo) => repo.id === selectedId) ?? available[0];

  return (
    <>
      <header><span className="brand-mark" aria-hidden="true" />Sentinel CI</header>
      <main>
        <div className="page-heading">
          <div><h1>Workflow history</h1><p>GitHub Actions runs and job timings</p></div>
          {selected && (
            <label className="repo-picker">Repository
              <select value={selected.id} onChange={(event) => setSelectedId(event.target.value)}>
                {available.map((repo) => <option key={repo.id} value={repo.id}>{repo.fullName}</option>)}
              </select>
            </label>
          )}
        </div>
        {!repositories && <p role="status">Loading repositories…</p>}
        {repositories && 'error' in repositories && repositories.error !== 401 &&
          <p role="alert">Could not load repositories. Check that the Sentinel API is running, then reload.</p>}
        {repositories && (('error' in repositories && repositories.error === 401) ||
          ('data' in repositories && !selected)) && <Connect />}
        {selected && <History key={selected.id} repository={selected} />}
      </main>
    </>
  );
}
