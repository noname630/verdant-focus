export type BlockTargetType = 'app' | 'website';
export type BlockMode = 'mindful_pause' | 'hard_block' | 'daily_limit';
export type FocusMode = 'pomodoro' | 'deep_work' | 'custom';
export type ReminderKind = 'break' | 'posture' | 'hydration' | 'doomscroll' | 'custom';
export type Weekday = 'Mon' | 'Tue' | 'Wed' | 'Thu' | 'Fri' | 'Sat' | 'Sun';

export const ALL_DAYS: Weekday[] = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

export interface VaultProfile {
  displayName: string;
  dailyGoalMinutes: number;
  strictModeDefault: boolean;
  pauseSeconds: number;
  hideShortFormReminder: boolean;
  doomscrollAlertMinutes: number;
  updatedAt: string;
}

export interface BlockedItem {
  id: string;
  targetType: BlockTargetType;
  identifier: string; // Android packageName (e.g. com.google.android.youtube) or domain
  label: string;
  mode: BlockMode;
  dailyLimitMinutes: number;
  strictLocked: boolean;
  enabled: boolean;
  createdAt: string;
}

export interface FocusBlock {
  id: string;
  title: string;
  startTime: string; // HH:MM
  endTime: string;   // HH:MM
  days: Weekday[];
  strictMode: boolean;
  enabled: boolean;
  createdAt: string;
}

export interface FocusSession {
  id: string;
  title: string;
  mode: FocusMode;
  plannedMinutes: number;
  completedMinutes: number;
  strictMode: boolean;
  status: 'completed' | 'abandoned';
  distractionsBlocked: number;
  dateKey: string; // YYYY-MM-DD
  completedAt: string;
}

export interface SmartReminder {
  id: string;
  title: string;
  kind: ReminderKind;
  intervalMinutes: number;
  message: string;
  soundEnabled: boolean;
  enabled: boolean;
  createdAt: string;
}

export interface VerdantVault {
  schemaVersion: 1;
  updatedAt: string;
  profile: VaultProfile;
  blockedItems: BlockedItem[];
  focusBlocks: FocusBlock[];
  focusSessions: FocusSession[];
  reminders: SmartReminder[];
}

export interface InstalledAppInfo {
  packageName: string;
  label: string;
}

export interface NativePermissionsStatus {
  isAndroid: boolean;
  usageAccessGranted: boolean;
  overlayGranted: boolean;
  notificationsGranted: boolean;
  batteryUnrestricted: boolean;
  guardServiceRunning: boolean;
}

export interface PersistedTimerState {
  timerRunning: boolean;
  timerTitle: string;
  focusMode: FocusMode;
  plannedMinutes: number;
  strictMode: boolean;
  resistedUrges: number;
  timerEndsAtMs: number | null;
}

export interface DriveSyncStatus {
  safLinked: boolean;
  safFileName: string;
  safLastSyncedAt: string;
  oauthConnected: boolean;
  oauthEmail: string;
  oauthClientId: string;
  oauthLastSyncedAt: string;
  oauthFileId: string;
}

export function getTodayDateKey(date = new Date()): string {
  const y = date.getFullYear();
  const m = String(date.getMonth() + 1).padStart(2, '0');
  const d = String(date.getDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

export function getLast7DateKeys(): { dateKey: string; shortLabel: string }[] {
  const out: { dateKey: string; shortLabel: string }[] = [];
  const today = new Date();
  for (let i = 6; i >= 0; i -= 1) {
    const dt = new Date(today);
    dt.setDate(today.getDate() - i);
    out.push({
      dateKey: getTodayDateKey(dt),
      shortLabel: dt.toLocaleDateString(undefined, { weekday: 'short' }),
    });
  }
  return out;
}

export function makeId(prefix: string): string {
  return `${prefix}_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 7)}`;
}

export function createStarterVault(): VerdantVault {
  const now = new Date().toISOString();
  return {
    schemaVersion: 1,
    updatedAt: now,
    profile: {
      displayName: 'Local Vault',
      dailyGoalMinutes: 120,
      strictModeDefault: false,
      pauseSeconds: 12,
      hideShortFormReminder: true,
      doomscrollAlertMinutes: 15,
      updatedAt: now,
    },
    blockedItems: [
      {
        id: 'starter_yt',
        targetType: 'app',
        identifier: 'com.google.android.youtube',
        label: 'YouTube',
        mode: 'mindful_pause',
        dailyLimitMinutes: 30,
        strictLocked: false,
        enabled: true,
        createdAt: now,
      },
      {
        id: 'starter_ig',
        targetType: 'app',
        identifier: 'com.instagram.android',
        label: 'Instagram',
        mode: 'mindful_pause',
        dailyLimitMinutes: 20,
        strictLocked: true,
        enabled: true,
        createdAt: now,
      },
      {
        id: 'starter_x',
        targetType: 'app',
        identifier: 'com.twitter.android',
        label: 'X / Twitter',
        mode: 'hard_block',
        dailyLimitMinutes: 15,
        strictLocked: true,
        enabled: true,
        createdAt: now,
      },
      {
        id: 'starter_reddit',
        targetType: 'app',
        identifier: 'com.reddit.frontpage',
        label: 'Reddit',
        mode: 'daily_limit',
        dailyLimitMinutes: 25,
        strictLocked: false,
        enabled: true,
        createdAt: now,
      },
    ],
    focusBlocks: [
      {
        id: 'starter_morning',
        title: 'Morning Deep Work',
        startTime: '09:00',
        endTime: '12:00',
        days: ['Mon', 'Tue', 'Wed', 'Thu', 'Fri'],
        strictMode: true,
        enabled: true,
        createdAt: now,
      },
      {
        id: 'starter_winddown',
        title: 'Night Wind-Down Shield',
        startTime: '22:00',
        endTime: '23:59',
        days: ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'],
        strictMode: false,
        enabled: true,
        createdAt: now,
      },
    ],
    focusSessions: [],
    reminders: [
      {
        id: 'starter_eye',
        title: '20-20-20 Eye Rest',
        kind: 'break',
        intervalMinutes: 20,
        message: 'Look 20 feet away for 20 seconds and soften your shoulders.',
        soundEnabled: true,
        enabled: true,
        createdAt: now,
      },
      {
        id: 'starter_posture',
        title: 'Posture & Breath Check',
        kind: 'posture',
        intervalMinutes: 45,
        message: 'Unclench your jaw, lengthen your spine, and take one steady exhale.',
        soundEnabled: true,
        enabled: true,
        createdAt: now,
      },
      {
        id: 'starter_water',
        title: 'Hydration Nudge',
        kind: 'hydration',
        intervalMinutes: 60,
        message: 'Take a slow sip of water before your next focus block.',
        soundEnabled: false,
        enabled: true,
        createdAt: now,
      },
    ],
  };
}
