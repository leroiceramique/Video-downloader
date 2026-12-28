// ═══════════════════════════════════════════════════════════════
// مجموعة أيقونات SVG — بديل احترافي عن الإيموجي
// أسلوب خطّي موحّد (stroke 2px) + شارات المنصات بألوانها الرسمية
// ═══════════════════════════════════════════════════════════════

import type { ReactNode } from "react";

interface IconProps {
  size?: number;
  className?: string;
}

function IconBase({
  size = 18,
  className,
  children,
  filled = false,
}: IconProps & { children: ReactNode; filled?: boolean }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill={filled ? "currentColor" : "none"}
      stroke={filled ? "none" : "currentColor"}
      strokeWidth={2}
      strokeLinecap="round"
      strokeLinejoin="round"
      className={className}
      aria-hidden="true"
    >
      {children}
    </svg>
  );
}

export function IconDownload(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M12 3v13" />
      <path d="m7 11 5 5 5-5" />
      <path d="M5 21h14" />
    </IconBase>
  );
}

export function IconLink(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71" />
      <path d="M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71" />
    </IconBase>
  );
}

export function IconSearch(p: IconProps) {
  return (
    <IconBase {...p}>
      <circle cx="11" cy="11" r="8" />
      <path d="m21 21-4.3-4.3" />
    </IconBase>
  );
}

export function IconBolt(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M13 2 3 14h9l-1 8 10-12h-9l1-8z" />
    </IconBase>
  );
}

export function IconClock(p: IconProps) {
  return (
    <IconBase {...p}>
      <circle cx="12" cy="12" r="9" />
      <path d="M12 7v5l3.5 2" />
    </IconBase>
  );
}

export function IconUser(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2" />
      <circle cx="12" cy="7" r="4" />
    </IconBase>
  );
}

export function IconVideo(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="m22 8-6 4 6 4V8Z" />
      <rect x="2" y="6" width="14" height="12" rx="2" />
    </IconBase>
  );
}

export function IconMusic(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M9 18V5l12-2v13" />
      <circle cx="6" cy="18" r="3" />
      <circle cx="18" cy="16" r="3" />
    </IconBase>
  );
}

export function IconHistory(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M3 12a9 9 0 1 0 3-6.7L3 8" />
      <path d="M3 3v5h5" />
      <path d="M12 7v5l4 2" />
    </IconBase>
  );
}

export function IconRefresh(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M21 12a9 9 0 1 1-2.64-6.36" />
      <path d="M21 3v6h-6" />
    </IconBase>
  );
}

export function IconGift(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M20 12v9H4v-9" />
      <rect x="2" y="7" width="20" height="5" rx="1" />
      <path d="M12 21V7" />
      <path d="M12 7H7.5a2.5 2.5 0 0 1 0-5C11 2 12 7 12 7z" />
      <path d="M12 7h4.5a2.5 2.5 0 0 0 0-5C13 2 12 7 12 7z" />
    </IconBase>
  );
}

export function IconAlert(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3Z" />
      <path d="M12 9v4" />
      <path d="M12 17h.01" />
    </IconBase>
  );
}

export function IconCheck(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M20 6 9 17l-5-5" />
    </IconBase>
  );
}

export function IconCheckCircle(p: IconProps) {
  return (
    <IconBase {...p}>
      <circle cx="12" cy="12" r="9" />
      <path d="m8.5 12 2.5 2.5 4.5-5" />
    </IconBase>
  );
}

export function IconSun(p: IconProps) {
  return (
    <IconBase {...p}>
      <circle cx="12" cy="12" r="4" />
      <path d="M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4" />
    </IconBase>
  );
}

export function IconMoon(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z" />
    </IconBase>
  );
}

export function IconXClose(p: IconProps) {
  return (
    <IconBase {...p}>
      <path d="M18 6 6 18" />
      <path d="m6 6 12 12" />
    </IconBase>
  );
}

export function IconPlay(p: IconProps) {
  return (
    <IconBase {...p} filled>
      <path d="m6 3 14 9-14 9V3z" />
    </IconBase>
  );
}

export function IconInfo(p: IconProps) {
  return (
    <IconBase {...p}>
      <circle cx="12" cy="12" r="9" />
      <path d="M12 8h.01" />
      <path d="M12 11v5" />
    </IconBase>
  );
}

// ═══════════════════ شارات المنصات بألوانها ═══════════════════

function Mark({
  size = 18,
  bg,
  children,
}: IconProps & { bg: string; children: ReactNode }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" aria-hidden="true">
      <rect x="2" y="2" width="20" height="20" rx="6" fill={bg} />
      {children}
    </svg>
  );
}

function LetterMark({
  name,
  size = 18,
  bg,
  color = "#fff",
}: IconProps & { name: string; bg: string; color?: string }) {
  const letter = name.charAt(0).toUpperCase();
  return (
    <Mark size={size} bg={bg}>
      <text
        x="12"
        y="16.5"
        textAnchor="middle"
        fontSize="11.5"
        fontWeight="800"
        fill={color}
        fontFamily="Cairo, sans-serif"
      >
        {letter}
      </text>
    </Mark>
  );
}

/** شارة المنصة: ألوان رسمية للمنصات الكبرى، حرف للبقية */
export function PlatformMark({ name, size = 18 }: IconProps & { name: string }) {
  switch (name) {
    case "YouTube":
      return (
        <Mark size={size} bg="#FF0000">
          <path fill="#fff" d="m10 8.5 5.5 3.5-5.5 3.5v-7z" />
        </Mark>
      );
    case "Instagram":
      return (
        <Mark size={size} bg="url(#ig-grad)">
          <defs>
            <linearGradient id="ig-grad" x1="0" y1="1" x2="1" y2="0">
              <stop offset="0" stopColor="#FEDA75" />
              <stop offset="0.35" stopColor="#FA7E1E" />
              <stop offset="0.65" stopColor="#D62976" />
              <stop offset="1" stopColor="#962FBF" />
            </linearGradient>
          </defs>
          <rect x="6" y="6" width="12" height="12" rx="4" fill="none" stroke="#fff" strokeWidth="1.7" />
          <circle cx="12" cy="12" r="3" fill="none" stroke="#fff" strokeWidth="1.7" />
          <circle cx="15.8" cy="8.2" r="0.9" fill="#fff" />
        </Mark>
      );
    case "TikTok":
      return (
        <Mark size={size} bg="#010101">
          <path
            fill="#fff"
            d="M13.2 5h2.2c.25 1.7 1.35 2.85 3.1 3.05v2.2c-1.25-.02-2.35-.42-3.3-1.1v4.6c0 2.7-1.9 4.55-4.5 4.55-2.5 0-4.4-1.8-4.4-4.2 0-2.5 2.1-4.35 4.85-4.15v2.3c-1.5-.3-2.6.55-2.6 1.85 0 1.15.85 1.95 2.1 1.95 1.45 0 2.55-1.05 2.55-2.75V5z"
          />
        </Mark>
      );
    case "Twitter/X":
    case "X":
      return (
        <Mark size={size} bg="#0a0a0a">
          <path
            fill="#fff"
            transform="translate(4.6 4.6) scale(0.616)"
            d="M18.244 2.25h3.308l-7.227 8.26 8.502 11.24H16.17l-5.214-6.817L4.99 21.75H1.68l7.73-8.835L1.254 2.25H8.08l4.713 6.231 5.451-6.231zm-1.161 17.52h1.833L7.084 4.126H5.117l11.966 15.644z"
          />
        </Mark>
      );
    case "Facebook":
      return (
        <Mark size={size} bg="#1877F2">
          <path
            fill="#fff"
            d="M15.6 12.7h-2.35V19h-2.85v-6.3H8.6V10.2h1.8V8.5c0-1.9 1.15-3.1 3.2-3.1.85 0 1.7.08 1.7.08v2h-1c-.95 0-1.2.5-1.2 1.2v1.52h2.2l-.4 2.5z"
          />
        </Mark>
      );
    case "SoundCloud":
      return (
        <Mark size={size} bg="#FF5500">
          <g fill="#fff">
            <rect x="6" y="12" width="1.6" height="4" rx="0.8" />
            <rect x="8.8" y="10.5" width="1.6" height="5.5" rx="0.8" />
            <rect x="11.6" y="9" width="1.6" height="7" rx="0.8" />
            <rect x="14.4" y="7.5" width="1.6" height="8.5" rx="0.8" />
          </g>
        </Mark>
      );
    case "Twitch":
      return (
        <Mark size={size} bg="#9146FF">
          <path
            fill="#fff"
            d="M6.5 5h11v8.5l-3 3h-2.5l-2 2h-1.5v-2h-2V5zm2 2v6h1.5V7h-1.5zm4 0v6h1.5V7h-1.5z"
          />
        </Mark>
      );
    case "Reddit":
      return <LetterMark name="Reddit" size={size} bg="#FF4500" />;
    case "Pinterest":
      return <LetterMark name="Pinterest" size={size} bg="#E60023" />;
    case "Snapchat":
      return <LetterMark name="Snapchat" size={size} bg="#F7CE00" color="#1a1a1a" />;
    case "Dailymotion":
      return <LetterMark name="Dailymotion" size={size} bg="#00AAFF" />;
    case "Vimeo":
      return <LetterMark name="Vimeo" size={size} bg="#1AB7EA" />;
    default:
      return (
        <Mark size={size} bg="#475569">
          <circle cx="12" cy="12" r="4.6" fill="none" stroke="#fff" strokeWidth="1.6" />
          <path d="M7.5 12h9M12 7.6c1.4 1.3 2.1 2.8 2.1 4.4s-.7 3.1-2.1 4.4c-1.4-1.3-2.1-2.8-2.1-4.4s.7-3.1 2.1-4.4z" fill="none" stroke="#fff" strokeWidth="1.3" />
        </Mark>
      );
  }
}
