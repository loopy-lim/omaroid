export type Locale = 'ko' | 'en';

export const GITHUB_URL = 'https://github.com/loopy-lim/omaroid';
export const INSTALL_DOC_URL =
  'https://github.com/loopy-lim/omaroid/blob/main/docs/termux-omarchy-installation.md';
export const USAGE_DOC_URL =
  'https://github.com/loopy-lim/omaroid/blob/main/docs/termux-omarchy-current.md';

export interface Feature {
  id: string;
  title: string;
  description: string;
}

export interface CommandRow {
  id: string;
  command: string;
  description: string;
}

export interface Step {
  id: string;
  title: string;
  description: string;
}

export interface SiteCopy {
  metaDescription: string;
  nav: {
    why: string;
    features: string;
    install: string;
    start: string;
    docs: string;
    github: string;
  };
  hero: {
    kicker: string;
    brand: string;
    headline: string;
    subcopy: string;
    ctaPrimary: string;
    ctaSecondary: string;
  };
  why: {
    title: string;
    lead: string;
    goals: Feature[];
    audienceTitle: string;
    audience: string;
  };
  features: {
    title: string;
    lead: string;
    items: Feature[];
  };
  about: {
    title: string;
    lead: string;
    stack: Feature[];
  };
  install: {
    title: string;
    lead: string;
    steps: Step[];
    note: string;
    docsCta: string;
  };
  start: {
    title: string;
    lead: string;
    commands: CommandRow[];
    note: string;
  };
  footer: {
    tagline: string;
    domain: string;
    install: string;
  };
  a11y: {
    themeToLight: string;
    themeToDark: string;
    localeToKo: string;
    localeToEn: string;
  };
}

export const COPY: Record<Locale, SiteCopy> = {
  ko: {
    metaDescription:
      'Omaroid는 Termux 안에서 원본 Omarchy·Hyprland를 돌리는 Android 위 Linux Wayland 데스크톱입니다. 목표, 설치, 일상 사용 명령을 안내합니다.',
    nav: {
      why: '목표',
      features: '기능',
      install: '설치',
      start: '시작',
      docs: '문서',
      github: 'GitHub',
    },
    hero: {
      kicker: 'Termux · Arch ARM64 · Omarchy',
      brand: 'Omaroid',
      headline: 'Android 위의 Linux Wayland 데스크톱',
      subcopy:
        '태블릿에서 원본 Omarchy를 그대로 쓰는 것이 목표입니다. Termux:X11 안에 native Weston → Hyprland → Omarchy를 올리고 Chromium·VS Code·SSH까지 같은 세션에서 돌립니다.',
      ctaPrimary: 'GitHub에서 보기',
      ctaSecondary: '설치 방법',
    },
    why: {
      title: '무엇을 바라고 있나',
      lead:
        'Android 위에 “비슷한 셸”이 아니라, 실제 Arch ARM64와 원본 Omarchy 데스크톱을 올리는 것입니다. Y900 같은 태블릿에서도 Wayland·GPU·물리 키보드/마우스로 Linux 앱을 쓰게 만드는 쪽이 목표입니다.',
      goals: [
        {
          id: 'stock',
          title: '원본 Omarchy 유지',
          description:
            '테마만 흉내 낸 Sway 대체물이 아니라, Hyprland·Quickshell·원본 Omarchy 셸·앱·설정을 실제 세션으로 연결합니다.',
        },
        {
          id: 'tablet',
          title: '태블릿 실사용',
          description:
            '화면 출력·입력·클립보드·파일·Android 앱 연결은 호스트가 맡고, Linux 쪽은 일반 데스크톱처럼 유지합니다.',
        },
        {
          id: 'honest',
          title: '증거 있는 범위만',
          description:
            '무지연·무손실·전체 앱 수락을 광고하지 않습니다. 설치·검증 문서는 통과한 범위와 남은 작업을 구분합니다.',
        },
      ],
      audienceTitle: '누구를 위한가',
      audience:
        'Android 태블릿(현재 검증 중심은 Lenovo Y900)에서 Termux로 실제 Linux 데스크톱을 돌리고 싶은 사람. root·커스텀 ROM 없이, 기존 Termux HOME과 설정을 보존한 채 쓰는 경로입니다.',
    },
    features: {
      title: '무엇이 다른가',
      lead: '에뮬레이터 안의 가짜 셸이 아니라, Android 화면·입력 위에 실제 Linux Wayland 세션을 올립니다.',
      items: [
        {
          id: 'omarchy',
          title: '원본 Omarchy 세션',
          description:
            'Arch ARM64와 Hyprland·Quickshell 위에서 원본 Omarchy 셸을 그대로 돌립니다.',
        },
        {
          id: 'wayland',
          title: 'Wayland · 물리 입력',
          description:
            '물리 키보드와 마우스·트랙패드를 Linux 세션에 연결하고, Android IME와도 함께 씁니다.',
        },
        {
          id: 'bridge',
          title: 'Android 브리지',
          description:
            '화면 출력, 클립보드, 파일, Android 앱 연결을 호스트가 맡기고 Linux 앱은 세션 안에서 유지합니다.',
        },
        {
          id: 'remote',
          title: '원격 작업',
          description:
            'OpenSSH와 Remmina·Waypipe 경로로 다른 기계의 셸·데스크톱에 접속할 수 있습니다.',
        },
      ],
    },
    about: {
      title: '어떻게 동작하나',
      lead:
        '게스트 Linux 앱은 Wayland를 쓰고, Android 화면은 Termux:X11 Activity가 표시합니다. 경로는 고정되어 있습니다.',
      stack: [
        {
          id: 'container',
          title: '격리 컨테이너',
          description:
            '기존 Termux 안에 새 `omaroid` 컨테이너를 두고 Arch ARM64 rootfs를 설치합니다. 다른 Termux HOME·프로필은 건드리지 않습니다.',
        },
        {
          id: 'compositor',
          title: 'Weston → Hyprland',
          description:
            'private Weston 14가 Termux:X11로 화면을 넘기고, 그 위에 patched Hyprland와 Quickshell이 Omarchy 세션을 띄웁니다.',
        },
        {
          id: 'apps',
          title: '일상 앱',
          description:
            'Chromium(현재 Xwayland), VS Code(native Wayland), Foot, 파일/편집 도구를 같은 세션에서 엽니다. Tailscale Remote-SSH도 확인했습니다.',
        },
      ],
    },
    install: {
      title: '설치 방법',
      lead:
        '한 줄 설치 스크립트가 아닙니다. Termux·Termux:X11를 준비한 뒤, 고정 SHA가 있는 setup 묶음과 Omarchy bundle로 재현합니다. 세부 해시·영수증은 설치 문서를 보세요.',
      steps: [
        {
          id: 'prep',
          title: '1. Termux 준비',
          description:
            '기존 `com.termux` / `com.termux.x11`를 유지합니다. Python, proot-distro, Termux:X11, PulseAudio/AAudio 등 native 의존성을 먼저 확인합니다.',
        },
        {
          id: 'bundle',
          title: '2. Bundle 준비',
          description:
            '고정 Omarchy Android aarch64 bundle을 소유 staging 경로에 둡니다. installer는 outer hash·manifest·package closure를 확인한 뒤에만 새 컨테이너를 만듭니다.',
        },
        {
          id: 'setup',
          title: '3. Setup 묶음 실행',
          description:
            'native setup archive를 풀어 `omarchy_setup.py --bundle <bundle.tar>`를 실행합니다. private Weston, guest 연동, workflow, 개발 도구까지 같은 명령이 순서대로 검증·설치합니다.',
        },
        {
          id: 'permissions',
          title: '4. OEM·권한',
          description:
            'Y900에서는 Lenovo Security 동의와 Termux:X11 자동 시작 허용 등이 필요할 수 있습니다. 런처가 약관을 대신 수락하지 않습니다.',
        },
        {
          id: 'first',
          title: '5. 첫 실행',
          description:
            '기본 Termux 셸에서 `omaroid`(또는 `python "$HOME/.local/share/omaroid/omarchy.py"`)로 데스크톱을 엽니다.',
        },
      ],
      note: '새 기기 전체 설치·재부팅·물리 입력·지속 성능은 문서에 남은 검증으로 남아 있을 수 있습니다. 광고 문구보다 receipt·검증 문서를 우선하세요.',
      docsCta: '설치 문서 자세히 보기',
    },
    start: {
      title: '다음부터 열기',
      lead: '설치 뒤에는 Android에서 Termux를 연 다음, 기본 터미널에서 명령을 실행합니다. Linux 안 Foot가 아니라 Termux 쪽에서 실행하세요.',
      commands: [
        { id: 'open', command: 'omaroid', description: '열기 · 기존 세션 복귀' },
        { id: 'status', command: 'omaroid status', description: '상태 확인' },
        { id: 'doctor', command: 'omaroid doctor', description: '진단' },
        { id: 'stop', command: 'omaroid stop', description: '완전히 종료' },
      ],
      note: '시작이 `previous-cleanup-unconfirmed` 등으로 실패하면 같은 부팅 강제 복구는 하지 않습니다. 태블릿을 재부팅한 뒤 Termux를 앞에 두고 다시 `omaroid`하세요.',
    },
    footer: {
      tagline: 'Android 위의 Linux Wayland 데스크톱',
      domain: 'omaroid.ll3.dev',
      install: '설치',
    },
    a11y: {
      themeToLight: '라이트 모드로 전환',
      themeToDark: '다크 모드로 전환',
      localeToKo: '한국어로 전환',
      localeToEn: 'Switch to English',
    },
  },
  en: {
    metaDescription:
      'Omaroid runs a stock Omarchy Linux Wayland desktop on Android via Termux. Learn the goal, how it works, and how to install it.',
    nav: {
      why: 'Goal',
      features: 'Features',
      install: 'Install',
      start: 'Start',
      docs: 'Docs',
      github: 'GitHub',
    },
    hero: {
      kicker: 'Termux · Arch ARM64 · Omarchy',
      brand: 'Omaroid',
      headline: 'A Linux Wayland desktop on Android',
      subcopy:
        'The aim is stock Omarchy on a tablet — not a lookalike shell. Inside Termux:X11 it runs native Weston → Hyprland → Omarchy, with Chromium, VS Code, and SSH in the same session.',
      ctaPrimary: 'View on GitHub',
      ctaSecondary: 'How to install',
    },
    why: {
      title: 'What this is aiming for',
      lead:
        'Not a “Linux-like” shell on Android — a real Arch ARM64 runtime with stock Omarchy. On tablets such as the Y900, the goal is Wayland, GPU paths, and physical keyboard/mouse for real Linux apps.',
      goals: [
        {
          id: 'stock',
          title: 'Keep stock Omarchy',
          description:
            'Not a Sway theme clone. Connect Hyprland, Quickshell, and the original Omarchy shell, apps, and settings as a real session.',
        },
        {
          id: 'tablet',
          title: 'Daily tablet use',
          description:
            'Android owns display, input, clipboard, files, and app handoff. Linux stays a normal desktop session.',
        },
        {
          id: 'honest',
          title: 'Claim only what is evidenced',
          description:
            'No zero-latency or lossless marketing. Install and validation docs separate what passed from what remains.',
        },
      ],
      audienceTitle: 'Who it is for',
      audience:
        'People who want a real Linux desktop on an Android tablet (validation centered on Lenovo Y900) through Termux — without root or a custom ROM, while preserving existing Termux HOME and settings.',
    },
    features: {
      title: 'What you get',
      lead: 'Not a fake shell in an emulator — a real Linux Wayland session on Android display and input.',
      items: [
        {
          id: 'omarchy',
          title: 'Stock Omarchy session',
          description:
            'Run the original Omarchy shell on Arch ARM64 with Hyprland and Quickshell.',
        },
        {
          id: 'wayland',
          title: 'Wayland · physical input',
          description:
            'Wire physical keyboards, mice, and trackpads into the Linux session, alongside Android IME.',
        },
        {
          id: 'bridge',
          title: 'Android bridge',
          description:
            'Android owns display, clipboard, files, and app handoff while Linux apps stay in-session.',
        },
        {
          id: 'remote',
          title: 'Remote work',
          description:
            'Reach other machines with OpenSSH and Remmina/Waypipe paths for shells and desktops.',
        },
      ],
    },
    about: {
      title: 'How it works',
      lead:
        'Guest Linux apps speak Wayland; Android shows the frame through the Termux:X11 Activity. The path is fixed.',
      stack: [
        {
          id: 'container',
          title: 'Isolated container',
          description:
            'A new `omaroid` container holds the Arch ARM64 rootfs inside existing Termux. Other Termux HOME and profiles stay untouched.',
        },
        {
          id: 'compositor',
          title: 'Weston → Hyprland',
          description:
            'Private Weston 14 hands pixels to Termux:X11; patched Hyprland and Quickshell run the Omarchy session on top.',
        },
        {
          id: 'apps',
          title: 'Daily apps',
          description:
            'Chromium (currently Xwayland), VS Code (native Wayland), Foot, and file/editor tools share the session. Tailscale Remote-SSH has been verified.',
        },
      ],
    },
    install: {
      title: 'How to install',
      lead:
        'There is no one-liner installer. Prepare Termux and Termux:X11, then reproduce with a pinned setup archive and Omarchy bundle. Exact hashes and receipts live in the install doc.',
      steps: [
        {
          id: 'prep',
          title: '1. Prepare Termux',
          description:
            'Keep existing `com.termux` / `com.termux.x11`. Confirm Python, proot-distro, Termux:X11, PulseAudio/AAudio, and other native dependencies first.',
        },
        {
          id: 'bundle',
          title: '2. Stage the bundle',
          description:
            'Place the pinned Omarchy Android aarch64 bundle in an owned staging path. The installer only creates a new container after outer hash, manifest, and package closure checks.',
        },
        {
          id: 'setup',
          title: '3. Run the setup archive',
          description:
            'Unpack the native setup archive and run `omarchy_setup.py --bundle <bundle.tar>`. The same command validates and installs private Weston, guest hooks, workflow, and developer tools in order.',
        },
        {
          id: 'permissions',
          title: '4. OEM permissions',
          description:
            'On Y900 you may need Lenovo Security consent and Termux:X11 autostart. The launcher never accepts policies for you.',
        },
        {
          id: 'first',
          title: '5. First launch',
          description:
            'From the default Termux shell, open the desktop with `omaroid` (or `python "$HOME/.local/share/omaroid/omarchy.py"`).',
        },
      ],
      note: 'Full fresh-device install, reboot, physical input, and sustained performance may still be open validation items. Prefer receipts and docs over slogans.',
      docsCta: 'Read the full install doc',
    },
    start: {
      title: 'Open next time',
      lead: 'After install, open the Termux app on Android, then run commands from the default terminal — not from Foot inside Linux.',
      commands: [
        { id: 'open', command: 'omaroid', description: 'Open or resume the session' },
        { id: 'status', command: 'omaroid status', description: 'Check status' },
        { id: 'doctor', command: 'omaroid doctor', description: 'Run diagnostics' },
        { id: 'stop', command: 'omaroid stop', description: 'Fully stop the session' },
      ],
      note: 'If start fails with `previous-cleanup-unconfirmed`, do not force same-boot recovery. Reboot the tablet, bring Termux to the foreground, then run `omaroid` again.',
    },
    footer: {
      tagline: 'A Linux Wayland desktop on Android',
      domain: 'omaroid.ll3.dev',
      install: 'Install',
    },
    a11y: {
      themeToLight: 'Switch to light mode',
      themeToDark: 'Switch to dark mode',
      localeToKo: '한국어로 전환',
      localeToEn: 'Switch to English',
    },
  },
};
