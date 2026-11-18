import { Moon, Sun } from 'lucide-react';
import { useUnikitTheme } from '@unikit-bridge/ui';

import { useLocale } from '../i18n';

export function ThemeToggle() {
  const { colorScheme, toggleColorScheme } = useUnikitTheme();
  const { copy } = useLocale();
  const isDark = colorScheme === 'dark';
  return (
    <button
      type="button"
      onClick={toggleColorScheme}
      aria-label={isDark ? copy.a11y.themeToLight : copy.a11y.themeToDark}
      aria-pressed={isDark}
      className="site-focusable inline-flex size-9 items-center justify-center rounded-md border border-border bg-background text-muted-foreground transition-colors hover:bg-accent hover:text-foreground"
    >
      {isDark ? <Sun className="size-4" aria-hidden /> : <Moon className="size-4" aria-hidden />}
    </button>
  );
}
