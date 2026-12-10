import { useCallback, useEffect, useRef, useState } from 'react';
import { AlertTriangle, LogIn, ShieldAlert } from 'lucide-react';
import { ApiError } from './api/client';
import type { Meta } from './api/types';
import { useMeta } from './hooks';
import { readFilters, readTab, writeFilters, writeTab, type Filters } from './lib/urlState';
import { Header } from './components/Header';
import { JobsPage } from './components/JobsPage';
import { AuditView } from './components/AuditView';
import { VendorsView } from './components/VendorsView';
import { AboutView } from './components/AboutView';
import { ToastViewport, type ToastMessage, type ToastTone } from './components/Toast';

const THEME_KEY = 'aem.jobmanager.theme';
const REFRESH_KEY = 'aem.jobmanager.refresh';

export default function App() {
  const metaQuery = useMeta();
  const [tab, setTab] = useState(readTab());
  const [filters, setFilters] = useState<Filters>(readFilters());
  const [theme, setTheme] = useState<'light' | 'dark'>(() => {
    const stored = window.localStorage.getItem(THEME_KEY);
    if (stored === 'light' || stored === 'dark') return stored;
    return window.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
  });
  const [autoRefresh, setAutoRefresh] = useState(() => {
    const stored = Number(window.localStorage.getItem(REFRESH_KEY));
    return [0, 5, 10, 30, 60].includes(stored) ? stored : 30;
  });
  const [refreshSignal, setRefreshSignal] = useState(0);
  const [status, setStatus] = useState<{ lastUpdated?: string; busy: number; refreshing: boolean }>({
    busy: 0,
    refreshing: false,
  });
  const [toasts, setToasts] = useState<ToastMessage[]>([]);
  const toastId = useRef(0);

  useEffect(() => {
    const onHash = () => setTab(readTab());
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, []);

  useEffect(() => {
    writeFilters(filters);
  }, [filters]);

  useEffect(() => {
    window.localStorage.setItem(THEME_KEY, theme);
  }, [theme]);

  useEffect(() => {
    window.localStorage.setItem(REFRESH_KEY, String(autoRefresh));
  }, [autoRefresh]);

  const notify = useCallback((tone: ToastTone, title: string, detail?: string) => {
    toastId.current += 1;
    setToasts((current) => [...current.slice(-3), { id: toastId.current, tone, title, detail }]);
  }, []);

  const dismiss = useCallback((id: number) => {
    setToasts((current) => current.filter((toast) => toast.id !== id));
  }, []);

  const onStatus = useCallback((next: { lastUpdated?: string; busy: number; refreshing: boolean }) => {
    setStatus((current) =>
      current.lastUpdated === next.lastUpdated && current.busy === next.busy && current.refreshing === next.refreshing
        ? current
        : next,
    );
  }, []);

  const changeTab = (next: string) => {
    setTab(next);
    writeTab(next);
  };

  if (metaQuery.isLoading) {
    return <LoadingScreen />;
  }

  if (metaQuery.error) {
    return <AccessScreen error={metaQuery.error} />;
  }

  const meta = metaQuery.data as Meta;

  return (
    <div className={`ajm-shell ${theme === 'dark' ? 'ajm-shell--dark' : ''}`} data-theme={theme}>
      <Header
        meta={meta}
        tab={tab}
        onTab={changeTab}
        onRefresh={() => setRefreshSignal((value) => value + 1)}
        refreshing={status.refreshing}
        autoRefresh={autoRefresh}
        onAutoRefresh={setAutoRefresh}
        theme={theme}
        onTheme={() => setTheme((value) => (value === 'dark' ? 'light' : 'dark'))}
        lastUpdated={status.lastUpdated}
        busy={status.busy}
      />

      {tab === 'audit' ? <AuditView meta={meta} notify={notify} /> : null}
      {tab === 'vendors' ? <VendorsView meta={meta} /> : null}
      {tab === 'about' ? <AboutView meta={meta} /> : null}
      {tab === 'jobs' || !['audit', 'vendors', 'about'].includes(tab) ? (
        <JobsPage
          meta={meta}
          filters={filters}
          onFilters={setFilters}
          autoRefresh={autoRefresh}
          refreshSignal={refreshSignal}
          onStatus={onStatus}
          notify={notify}
        />
      ) : null}

      <footer className="ajm-footer">
        <span>AEM Job Manager {meta.version}</span>
        <span>
          Author-tier operations console · <a href="/system/console/bundles" target="_blank" rel="noreferrer">OSGi</a>
        </span>
      </footer>

      <ToastViewport toasts={toasts} onDismiss={dismiss} />
    </div>
  );
}

function LoadingScreen() {
  return (
    <div className="ajm-shell ajm-shell--loading">
      <div className="ajm-loading-card">
        <div className="ajm-brand__mark">JM</div>
        <div>
          <h1>Jobs</h1>
          <p>Connecting to the AEM job manager…</p>
        </div>
      </div>
      <div className="ajm-skeleton">
        {Array.from({ length: 5 }).map((_, index) => <span key={index} />)}
      </div>
    </div>
  );
}

function AccessScreen({ error }: { error: Error }) {
  const apiError = error instanceof ApiError ? error : undefined;
  const unauthorized = apiError?.status === 401;
  return (
    <div className="ajm-shell ajm-shell--centered">
      <div className="ajm-access-card">
        <div className="ajm-access-card__icon">
          {unauthorized ? <LogIn size={26} /> : <ShieldAlert size={26} />}
        </div>
        <h1>{unauthorized ? 'Sign in to AEM' : 'Jobs console access required'}</h1>
        <p>
          {unauthorized
            ? 'Your session is not authenticated. Sign in to the author instance and reload this page.'
            : 'Your user is not a member of a Jobs console group. Ask an AEM administrator to add you to one of these groups:'}
        </p>
        {!unauthorized ? (
          <ul className="ajm-access-groups">
            <li><code>aem-job-manager-viewers</code><span>read jobs and details</span></li>
            <li><code>aem-job-manager-operators</code><span>stop, retry and requeue</span></li>
            <li><code>aem-job-manager-admins</code><span>remove history and audit</span></li>
          </ul>
        ) : null}
        {apiError && apiError.status >= 500 ? (
          <p className="ajm-inline-error"><AlertTriangle size={14} /> {apiError.message}</p>
        ) : null}
        <div className="ajm-access-actions">
          <a className="ajm-button ajm-button--primary" href={`/libs/granite/core/content/login.html?resource=${encodeURIComponent(window.location.pathname)}`}>
            {unauthorized ? 'Sign in' : 'Open AEM login'}
          </a>
          <button type="button" className="ajm-button ajm-button--ghost" onClick={() => window.location.reload()}>
            Reload
          </button>
        </div>
      </div>
    </div>
  );
}
