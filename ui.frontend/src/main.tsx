import React from 'react';
import { createRoot } from 'react-dom/client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import App from './App';
import { ErrorBoundary } from './components/ErrorBoundary';
import iconUrl from './assets/icon.svg';
import './styles.css';

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 2_000,
      refetchOnWindowFocus: false,
      retry: 1,
    },
  },
});

/**
 * The console is served inside AEM's Coral shell, whose page head always ships Granite's generic
 * favicon.ico. Replace it with the product mark as soon as the bundle runs, so the tab identifies
 * the console in a strip full of other AEM consoles. The icon is a bundled asset, not a path:
 * it resolves the same in `vite dev` and under /etc.clientlibs in AEM.
 */
function applyFavicon() {
  document.querySelectorAll('link[rel~="icon"]').forEach((link) => link.remove());
  const link = document.createElement('link');
  link.rel = 'icon';
  link.type = 'image/svg+xml';
  link.href = iconUrl;
  document.head.append(link);
}

function mount() {
  applyFavicon();
  const rootElement = document.getElementById('aem-job-manager-root');
  if (!rootElement) {
    return;
  }
  createRoot(rootElement).render(
    <React.StrictMode>
      <ErrorBoundary>
        <QueryClientProvider client={queryClient}>
          <App />
        </QueryClientProvider>
      </ErrorBoundary>
    </React.StrictMode>,
  );
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', mount, { once: true });
} else {
  mount();
}
