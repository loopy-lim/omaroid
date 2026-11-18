import { useEffect } from 'react';
import { ArrowUpRight } from 'lucide-react';
import { buttonVariants, cn } from '@unikit-bridge/ui';

import { ThemeToggle } from './components/site-theme';
import { LocaleToggle } from './components/LocaleToggle';
import {
  GITHUB_URL,
  INSTALL_DOC_URL,
  USAGE_DOC_URL,
} from './content/site';
import { useLocale } from './i18n';

const SHELL = 'mx-auto w-full max-w-7xl px-4 sm:px-6 lg:px-8';

function SiteNav() {
  const { copy } = useLocale();
  return (
    <header className="border-b border-border/80">
      <div className={`${SHELL} flex h-16 items-center justify-between gap-4`}>
        <a href="#top" className="site-focusable flex items-center gap-2.5">
          <img src="/favicon.svg" alt="" className="size-7 rounded-md" aria-hidden />
          <span className="site-display text-lg font-bold tracking-tight">Omaroid</span>
        </a>
        <nav className="flex items-center gap-2 text-sm sm:gap-3">
          <a
            href="#why"
            className="site-focusable hidden min-h-6 items-center text-muted-foreground transition-colors hover:text-foreground md:inline-flex"
          >
            {copy.nav.why}
          </a>
          <a
            href="#features"
            className="site-focusable inline-flex min-h-6 items-center text-muted-foreground transition-colors hover:text-foreground"
          >
            {copy.nav.features}
          </a>
          <a
            href="#install"
            className="site-focusable inline-flex min-h-6 items-center text-muted-foreground transition-colors hover:text-foreground"
          >
            {copy.nav.install}
          </a>
          <a
            href="#start"
            className="site-focusable hidden min-h-6 items-center text-muted-foreground transition-colors hover:text-foreground sm:inline-flex"
          >
            {copy.nav.start}
          </a>
          <a
            href={USAGE_DOC_URL}
            target="_blank"
            rel="noreferrer"
            className="site-focusable hidden min-h-6 items-center text-muted-foreground transition-colors hover:text-foreground lg:inline-flex"
          >
            {copy.nav.docs}
          </a>
          <a
            href={GITHUB_URL}
            target="_blank"
            rel="noreferrer"
            className="site-focusable hidden min-h-6 items-center text-muted-foreground transition-colors hover:text-foreground lg:inline-flex"
          >
            {copy.nav.github}
          </a>
          <LocaleToggle />
          <ThemeToggle />
        </nav>
      </div>
    </header>
  );
}

function Hero() {
  const { copy } = useLocale();
  return (
    <section id="top" className="site-canvas border-b border-border/60">
      <div className={`${SHELL} py-16 sm:py-20 lg:py-24`}>
        <p className="site-mono text-xs font-medium tracking-wide text-muted-foreground">
          {copy.hero.kicker}
        </p>
        <h1 className="site-display mt-5 text-5xl font-extrabold tracking-tight sm:text-6xl md:text-7xl">
          {copy.hero.brand}
        </h1>
        <p className="mt-4 max-w-2xl text-xl font-medium leading-snug tracking-tight sm:text-2xl">
          {copy.hero.headline}
        </p>
        <p className="mt-5 max-w-2xl text-base leading-relaxed text-muted-foreground sm:text-lg">
          {copy.hero.subcopy}
        </p>
        <div className="mt-8 flex flex-wrap items-center gap-3">
          <a
            href={GITHUB_URL}
            target="_blank"
            rel="noreferrer"
            className={cn('site-focusable', buttonVariants())}
          >
            {copy.hero.ctaPrimary}
            <ArrowUpRight className="size-3.5" aria-hidden />
          </a>
          <a href="#install" className={cn('site-focusable', buttonVariants({ variant: 'outline' }))}>
            {copy.hero.ctaSecondary}
          </a>
        </div>
      </div>
    </section>
  );
}

function WhySection() {
  const { copy } = useLocale();
  return (
    <section id="why" className="scroll-mt-20 border-b border-border/60 py-14 sm:py-16 lg:py-20">
      <div className={SHELL}>
        <h2 className="site-display text-2xl font-bold tracking-tight sm:text-3xl">
          {copy.why.title}
        </h2>
        <p className="mt-4 max-w-3xl text-base leading-relaxed text-muted-foreground">
          {copy.why.lead}
        </p>
        <ul className="mt-8 divide-y divide-border/70 border-y border-border/70">
          {copy.why.goals.map((item) => (
            <li
              key={item.id}
              className="grid gap-2 py-5 sm:grid-cols-[minmax(0,14rem)_minmax(0,1fr)] sm:gap-8"
            >
              <h3 className="text-base font-semibold tracking-tight">{item.title}</h3>
              <p className="text-base leading-relaxed text-muted-foreground">{item.description}</p>
            </li>
          ))}
        </ul>
        <h3 className="mt-10 text-base font-semibold tracking-tight">{copy.why.audienceTitle}</h3>
        <p className="mt-3 max-w-3xl text-base leading-relaxed text-muted-foreground">
          {copy.why.audience}
        </p>
      </div>
    </section>
  );
}

function FeatureList({
  id,
  title,
  lead,
  items,
}: {
  id: string;
  title: string;
  lead: string;
  items: { id: string; title: string; description: string }[];
}) {
  return (
    <section id={id} className="scroll-mt-20 border-b border-border/60 py-14 sm:py-16 lg:py-20">
      <div className={SHELL}>
        <h2 className="site-display text-2xl font-bold tracking-tight sm:text-3xl">{title}</h2>
        <p className="mt-4 max-w-3xl text-base leading-relaxed text-muted-foreground">{lead}</p>
        <ul className="mt-8 divide-y divide-border/70 border-y border-border/70">
          {items.map((item) => (
            <li
              key={item.id}
              className="grid gap-2 py-5 sm:grid-cols-[minmax(0,14rem)_minmax(0,1fr)] sm:gap-8"
            >
              <h3 className="text-base font-semibold tracking-tight">{item.title}</h3>
              <p className="text-base leading-relaxed text-muted-foreground">{item.description}</p>
            </li>
          ))}
        </ul>
      </div>
    </section>
  );
}

function InstallSection() {
  const { copy } = useLocale();
  return (
    <section id="install" className="scroll-mt-20 border-b border-border/60 py-14 sm:py-16 lg:py-20">
      <div className={SHELL}>
        <h2 className="site-display text-2xl font-bold tracking-tight sm:text-3xl">
          {copy.install.title}
        </h2>
        <p className="mt-4 max-w-3xl text-base leading-relaxed text-muted-foreground">
          {copy.install.lead}
        </p>
        <ol className="mt-8 divide-y divide-border/70 border-y border-border/70">
          {copy.install.steps.map((step) => (
            <li key={step.id} className="grid gap-2 py-5 sm:grid-cols-[minmax(0,14rem)_minmax(0,1fr)] sm:gap-8">
              <h3 className="text-base font-semibold tracking-tight">{step.title}</h3>
              <p className="text-base leading-relaxed text-muted-foreground">{step.description}</p>
            </li>
          ))}
        </ol>
        <p className="mt-6 max-w-3xl text-sm leading-relaxed text-muted-foreground">
          {copy.install.note}
        </p>
        <div className="mt-6">
          <a
            href={INSTALL_DOC_URL}
            target="_blank"
            rel="noreferrer"
            className={cn('site-focusable', buttonVariants({ variant: 'outline' }))}
          >
            {copy.install.docsCta}
            <ArrowUpRight className="size-3.5" aria-hidden />
          </a>
        </div>
      </div>
    </section>
  );
}

function StartSection() {
  const { copy } = useLocale();
  return (
    <section id="start" className="scroll-mt-20 py-14 sm:py-16 lg:py-20">
      <div className={SHELL}>
        <h2 className="site-display text-2xl font-bold tracking-tight sm:text-3xl">
          {copy.start.title}
        </h2>
        <p className="mt-4 max-w-3xl text-base leading-relaxed text-muted-foreground">
          {copy.start.lead}
        </p>
        <ul className="mt-8 flex flex-col gap-2">
          {copy.start.commands.map((row) => (
            <li
              key={row.id}
              className="flex flex-col gap-1 rounded-md border border-border/70 px-4 py-3 sm:flex-row sm:items-baseline sm:gap-4"
            >
              <code className="site-mono shrink-0 text-sm">{row.command}</code>
              <span className="text-sm text-muted-foreground">{row.description}</span>
            </li>
          ))}
        </ul>
        <p className="mt-6 max-w-3xl text-sm leading-relaxed text-muted-foreground">
          {copy.start.note}
        </p>
      </div>
    </section>
  );
}

function Footer() {
  const { copy } = useLocale();
  return (
    <footer className="border-t border-border/80 py-10">
      <div className={`${SHELL} flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between`}>
        <div>
          <p className="site-display text-sm font-bold">Omaroid</p>
          <p className="mt-1 text-sm text-muted-foreground">{copy.footer.tagline}</p>
        </div>
        <nav className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm text-muted-foreground">
          <a href="#install" className="site-focusable transition-colors hover:text-foreground">
            {copy.footer.install}
          </a>
          <a
            href={GITHUB_URL}
            target="_blank"
            rel="noreferrer"
            className="site-focusable transition-colors hover:text-foreground"
          >
            GitHub
          </a>
          <span className="site-mono text-xs">{copy.footer.domain}</span>
        </nav>
      </div>
    </footer>
  );
}

export default function App() {
  const { copy, locale } = useLocale();

  useEffect(() => {
    document.title =
      locale === 'ko'
        ? 'Omaroid — Android 위의 Linux Wayland 데스크톱'
        : 'Omaroid — Linux Wayland desktop on Android';
    const meta = document.querySelector('meta[name="description"]');
    if (meta) meta.setAttribute('content', copy.metaDescription);
  }, [copy.metaDescription, locale]);

  return (
    <div className="min-h-dvh">
      <SiteNav />
      <main>
        <Hero />
        <WhySection />
        <FeatureList
          id="features"
          title={copy.features.title}
          lead={copy.features.lead}
          items={copy.features.items}
        />
        <FeatureList
          id="about"
          title={copy.about.title}
          lead={copy.about.lead}
          items={copy.about.stack}
        />
        <InstallSection />
        <StartSection />
      </main>
      <Footer />
    </div>
  );
}
