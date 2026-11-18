import { useLocale } from '../i18n';

export function LocaleToggle() {
  const { locale, toggleLocale, copy } = useLocale();
  const nextLabel = locale === 'ko' ? 'EN' : 'KO';
  const aria = locale === 'ko' ? copy.a11y.localeToEn : copy.a11y.localeToKo;
  return (
    <button
      type="button"
      onClick={toggleLocale}
      aria-label={aria}
      className="site-focusable site-mono inline-flex h-9 min-w-9 items-center justify-center rounded-md border border-border bg-background px-2 text-xs font-medium text-muted-foreground transition-colors hover:bg-accent hover:text-foreground"
    >
      {nextLabel}
    </button>
  );
}
