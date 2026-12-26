import { defineConfig } from 'astro/config';
import starlight from '@astrojs/starlight';
import { readFileSync } from 'node:fs';

function normalizeBase(value) {
  let base = String(value || '/').trim();
  if (!base.startsWith('/')) base = `/${base}`;
  if (!base.endsWith('/')) base = `${base}/`;
  return base;
}

const base = normalizeBase(process.env.SITE_BASE || '/');
const withBase = (p) => (p === '/' ? base : base + p.replace(/^\//, ''));
const site = process.env.SITE_URL || 'http://localhost:4321';
const ogImage = new URL(withBase('og-banner.png'), site).href;
const sidebar = JSON.parse(readFileSync(new URL('./src/generated/sidebar.json', import.meta.url), 'utf8'));

export default defineConfig({
  site,
  base,
  integrations: [
    starlight({
      title: 'AEM Job Manager',
      description:
        'Operations console for Apache Sling jobs on AEM as a Cloud Service: inspect, stop, retry, requeue and audit without SSH, JMX or the Felix console.',
      logo: { src: './src/assets/icon.svg', alt: 'AEM Job Manager' },
      favicon: '/favicon.svg',
      customCss: ['./src/styles/global.css', './src/styles/docs.css'],
      social: [{ icon: 'github', label: 'GitHub', href: 'https://github.com/RohithV16/aem-job-manager' }],
      tableOfContents: { minHeadingLevel: 2, maxHeadingLevel: 3 },
      pagination: true,
      credits: false,
      sidebar,
      components: {
        Header: './src/components/Header.astro',
        SiteTitle: './src/components/SiteTitle.astro',
        PageTitle: './src/components/PageTitle.astro',
        TableOfContents: './src/components/TableOfContents.astro',
      },
      head: [
        { tag: 'script', attrs: { src: withBase('scripts/copy-text.js'), defer: true } },
        { tag: 'script', attrs: { src: withBase('scripts/config-lookup.js'), defer: true } },
        { tag: 'script', attrs: { src: withBase('scripts/page-actions.js'), defer: true } },
        { tag: 'script', attrs: { src: withBase('scripts/api-filter.js'), defer: true } },
        { tag: 'script', attrs: { src: withBase('scripts/404-recovery.js'), defer: true } },
        { tag: 'meta', attrs: { property: 'og:image', content: ogImage } },
        { tag: 'meta', attrs: { property: 'og:image:type', content: 'image/png' } },
        { tag: 'meta', attrs: { property: 'og:image:width', content: '2560' } },
        { tag: 'meta', attrs: { property: 'og:image:height', content: '1280' } },
        { tag: 'meta', attrs: { property: 'og:image:alt', content: 'AEM Job Manager — Operations console for Apache Sling jobs on AEMaaCS' } },
        { tag: 'meta', attrs: { name: 'twitter:image', content: ogImage } },
        { tag: 'meta', attrs: { name: 'twitter:image:alt', content: 'AEM Job Manager — Operations console for Apache Sling jobs on AEMaaCS' } },
      ],
    }),
  ],
});
